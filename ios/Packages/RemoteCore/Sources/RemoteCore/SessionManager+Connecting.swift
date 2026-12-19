import Foundation

// Connection runs: one task per sequence of attempts, superseded by the next run, with every
// phase change guarded by the session id and run id so a stale run can never touch the state.
//
// Drops: the controller's own state stream says when a connection ends. An update that is not
// `.connected` while the session is connected is checked against the controller's current state,
// because the stream can still deliver updates from before the connection was confirmed.
extension SessionManager {
    /// Starts a connection run for the session, after stopping the run in progress, and returns
    /// its task. Nil when the session is gone or another run took over meanwhile.
    func startRun(_ kind: Run, session id: Int) async -> Task<Void, any Error>? {
        guard var current = session, current.id == id else { return nil }
        // The previous run stays recorded until the new one exists, so a run started meanwhile
        // waits for it too.
        let previous = current.run
        current.runID += 1
        let runID = current.runID
        current.runKind = kind
        if let phase = kind.initialPhase {
            current.phase = phase
        }
        session = current
        publish()
        if let previous {
            previous.cancel()
            await current.controller.disconnect()
            _ = await previous.result
        }
        // A connection being closed must be closed before this run connects again.
        if let teardown = session?.teardown {
            await teardown.value
        }
        guard session?.id == id, session?.runID == runID else { return nil }
        let task = Task { [weak self] in
            guard let self else { throw TVError.cancelled }
            do {
                try await self.runConnection(kind, session: id, run: runID)
            } catch {
                await self.runEnded(session: id, run: runID)
                throw error
            }
            await self.runEnded(session: id, run: runID)
        }
        session?.run = task
        return task
    }

    /// Waits for a run, forwarding cancellation of the caller to it.
    func value(of run: Task<Void, any Error>) async throws(TVError) {
        do {
            try await withTaskCancellationHandler {
                try await run.value
            } onCancel: {
                run.cancel()
            }
        } catch {
            throw TVError(error)
        }
    }

    /// Waits for a run like `value(of:)`, but the run goes on when the caller stops waiting.
    func outcome(of run: Task<Void, any Error>) async throws(TVError) {
        let (results, continuation) = AsyncStream.makeStream(of: Result<Void, any Error>.self)
        Task {
            continuation.yield(await run.result)
            continuation.finish()
        }
        for await result in results {
            do {
                try result.get()
            } catch {
                throw TVError(error)
            }
            return
        }
        throw .cancelled
    }

    /// Closes the connection and parks the session in `phase` (suspended, failed...), stopping any
    /// run in progress.
    func stopConnection(of id: Int, phase: Phase) async {
        guard var current = session, current.id == id else { return }
        // The cancelled run stays recorded, so the next run waits until it has finished.
        current.run?.cancel()
        current.runID += 1
        current.phase = phase
        session = current
        publish()
        await tearDown(id)
    }

    /// Stops a `.probe` run: no attempts in the background, where iOS may suspend sockets. The
    /// phase stays, so the foreground tries again at once.
    func stopKeepingTrying() {
        guard let current = session, current.run != nil, case .probe? = current.runKind else { return }
        // The cancelled run stays recorded, so the next run waits until it has finished.
        current.run?.cancel()
        session?.runID += 1
        // A prompt the TV showed for the stopped attempt is over.
        publish()
    }

    /// Releases held keys and closes the controller of a parked session. The next run waits for
    /// it, so a late close never cuts the new connection.
    private func tearDown(_ id: Int) async {
        guard var current = session, current.id == id else { return }
        let controller = current.controller
        let engine = current.engine
        let previous = current.teardown
        let teardown = Task {
            _ = await previous?.value
            await engine.cancelHolds()
            await controller.disconnect()
        }
        current.teardown = teardown
        session = current
        await teardown.value
    }

    /// Follows the controller's own state: keeps the snapshot fresh and notices drops.
    func observe(_ controller: any TVController, session id: Int) -> Task<Void, Never> {
        Task { [weak self] in
            let updates = await controller.stateUpdates()
            for await state in updates {
                guard let self else { return }
                await self.controllerDidChange(state, session: id)
            }
        }
    }

    // MARK: - Runs

    private func runConnection(_ kind: Run, session id: Int, run runID: Int) async throws(TVError) {
        defer {
            // The next run starts after this one has ended, so a question here is this run's.
            if session?.id == id {
                stopAskingForPresence()
            }
        }
        let device = try current(id, runID).device
        if await killSwitches.isDisabled(device.tvProtocol) {
            try setPhase(.failed(.disabledRemotely), id, runID)
            if case .adopt = kind {
                // The adopted controller arrived connected.
                await tearDown(id)
            }
            throw .disabledRemotely
        }
        try ensureCurrent(id, runID)
        if case .probe = kind {
            try await keepTrying(id, runID)
            return
        }
        // Every other run gives a TV that starts up the whole `startupWindow` again.
        session?.startup = nil
        if case .wake = kind {
            try await wakeAndRetry(id, runID)
            return
        }
        if case .adopt = kind, try await takeOverConnection(id, runID) {
            return
        }
        do {
            try await connectWithRetries(kind, id, runID)
        } catch {
            let failure = TVError(error)
            guard failure == .unreachable, shouldWakeAutomatically(kind, id) else { throw failure }
            try await wakeAndRetry(id, runID)
        }
    }

    private func connectWithRetries(_ kind: Run, _ id: Int, _ runID: Int) async throws(TVError) {
        let clock = self.clock
        let start = Stopwatch(clock: clock)
        session?.announcements.forget()
        let pairing = kind.pairing
        let attempts = pairing == nil ? max(1, configuration.maximumReconnectAttempts) : 1
        var delay = kind.delay(beforeAttempt: 1, backoff: configuration.backoff)
        for attempt in 1... {
            if let delay {
                try await pause(delay, id, runID)
            }
            try setPhase(kind.phase(forAttempt: attempt), id, runID)
            let isLast = attempt >= attempts
            let isOff = try current(id, runID).announcements.isOff
            // One failed attempt may be a hiccup. The last one does not ask about a TV that was
            // silent so far: waiting for the answer would only hold up what the screen says.
            if attempt > 1, !isLast || !isOff {
                askForPresence(id)
            }
            guard let failure = try await tryToConnect(id, runID, pairing: attempt == 1 ? pairing : nil) else {
                return
            }
            let backoff = isLast ? nil : kind.delay(beforeAttempt: attempt + 1, backoff: configuration.backoff)
            delay = try await delayBeforeRetry(after: failure, backoff: backoff, since: start, id, runID)
        }
    }

    /// The pause before the next attempt of a run, after one failed with `failure`. `backoff` is the
    /// planned pause, nil when the attempts ran out: then the run gives up, which sets the phase and
    /// throws.
    ///
    /// A TV that starts up or announces itself is on. It is tried again soon, also after the last
    /// attempt: for `startupWindow` when it starts up, otherwise until `unreachableDelay` after the
    /// start. Then the run gives up and calls the TV unreachable when it only announces itself.
    private func delayBeforeRetry(
        after failure: TVError,
        backoff: Duration?,
        since start: Stopwatch,
        _ id: Int,
        _ runID: Int
    ) async throws(TVError) -> Duration {
        let clock = self.clock
        let wait = Stopwatch(clock: clock)
        let soon = configuration.awakeRetryInterval
        let startup = startupInProgress(id)
        if let startup, !startup.isQuiet {
            return min(backoff ?? soon, soon)
        }
        var next = backoff
        let isShort = next.map { $0 <= soon } ?? false
        // Early on, a short pause does not wait for the answer, which would change nothing yet.
        if !isShort || start.elapsed >= configuration.unreachableDelay {
            let announcements = try await hearPresence(id, runID)
            if announcements == .steady, startup == nil, start.elapsed >= configuration.unreachableDelay {
                try setPhase(.failed(.unreachable), id, runID)
                throw .unreachable
            }
            if announcements.isOn {
                next = min(next ?? soon, soon)
            }
        }
        guard let delay = next else {
            let phase = try settle(after: failure, id, runID)
            throw phase.commandError
        }
        // The wait for the answer is part of the pause.
        return delay - wait.elapsed
    }

    /// Shows what a TV that failed with `failure` looks like while no attempt follows soon, and
    /// returns that phase: asleep when it does not answer, otherwise the failure.
    private func settle(after failure: TVError, _ id: Int, _ runID: Int) throws(TVError) -> Phase {
        // A TV that was just switched off refuses connections because it goes off.
        let isGoingOff = failure == .connectionRefused && session?.announcements == .fading
        let phase = failure.isNoAnswer || isGoingOff ? Phase.asleep : .failed(failure)
        try setPhase(phase, id, runID)
        if phase == .asleep {
            // When it refuses connections after this, it starts up.
            session?.startup = nil
        }
        return phase
    }

    private func wakeAndRetry(_ id: Int, _ runID: Int) async throws(TVError) {
        let device = try current(id, runID).device
        guard let waker, device.macAddress != nil else {
            try setPhase(.asleep, id, runID)
            throw .unsupported
        }
        try setPhase(.reconnecting(attempt: 1), id, runID)
        // The user wants the TV on: what it announces or refuses counts again, also after a power off.
        session?.announcements = .unknown
        await sendWake(waker, device)
        let clock = self.clock
        let stopwatch = Stopwatch(clock: clock)
        var attempt = 1
        while stopwatch.elapsed < configuration.wakeRetryWindow {
            try await pause(configuration.wakeRetryInterval, id, runID)
            attempt += 1
            try setPhase(.reconnecting(attempt: attempt), id, runID)
            askForPresence(id)
            guard try await tryToConnect(id, runID) != nil else { return }
            // The TV may have missed the packet while its network was asleep.
            await sendWake(waker, device)
        }
        if startupInProgress(id) != nil {
            // It woke up, but starting up takes it longer.
            try await connectWithRetries(.reconnect, id, runID)
            return
        }
        // Only now: a TV that starts up may announce itself before it accepts connections.
        let announcements = try await hearPresence(id, runID)
        try setPhase(announcements.isOn ? .failed(.unreachable) : .asleep, id, runID)
        throw .unreachable
    }

    /// Keeps trying a TV that does not answer, after the run that gave up: the delay grows from
    /// where that run stopped to the backoff's maximum, or stays at `awakeRetryInterval` while the
    /// TV announces itself. The phase (asleep, unreachable, or a failure that may pass) stays during
    /// each attempt. The run ends when the TV refuses the stored pairing, or when it starts up:
    /// then a reconnect follows (see `keepTryingIfUnanswered`).
    private func keepTrying(_ id: Int, _ runID: Int) async throws(TVError) {
        let clock = self.clock
        var attempt = max(1, configuration.maximumReconnectAttempts)
        var waited = Duration.zero
        while true {
            let before = try current(id, runID)
            var delay = configuration.awakeRetryInterval
            if !before.announcements.isOn {
                attempt += 1
                delay = configuration.backoff.delay(forAttempt: attempt)
            }
            // The wait for the answer after the last attempt was part of the pause.
            try await pause(delay - waited, id, runID)
            askForPresence(id)
            guard let failure = try await tryToConnect(id, runID) else { return }
            guard startupInProgress(id) == nil else { throw failure }
            let wait = Stopwatch(clock: clock)
            let announcements = try await hearPresence(id, runID)
            waited = wait.elapsed
            if announcements == .steady {
                try setPhase(.failed(.unreachable), id, runID)
            } else if try settle(after: failure, id, runID) == .asleep, before.phase != .asleep {
                // It was on until now. The user may be restarting it, so the backoff starts over.
                attempt = 0
            }
        }
    }

    /// One attempt of a run that takes several. Returns nil once connected, and otherwise why it
    /// failed when another attempt may work; throws when the run is over (see
    /// `stopUnlessTransient`).
    private func tryToConnect(
        _ id: Int,
        _ runID: Int,
        pairing: (any PairingInteraction)? = nil
    ) async throws(TVError) -> TVError? {
        do {
            try await attemptConnect(id, runID, pairing: pairing)
            return nil
        } catch {
            let failure = TVError(error)
            try stopUnlessTransient(failure, id, runID)
            learn(from: failure)
            return failure
        }
    }

    private func attemptConnect(_ id: Int, _ runID: Int, pairing: (any PairingInteraction)?) async throws(TVError) {
        let controller = try current(id, runID).controller
        session?.attemptingRun = runID
        session?.attemptPrompt = nil
        do {
            try await controller.connect(pairing: pairing)
        } catch {
            attemptEnded(id, runID)
            throw TVError(error)
        }
        guard isSameRun(id, runID) else {
            // The session moved on while this attempt was connecting: undo it.
            await controller.disconnect()
            throw .cancelled
        }
        // Still attempting until connected, so the UI goes from the TV's prompt to connected.
        let isConnected = try await takeOverConnection(id, runID)
        attemptEnded(id, runID)
        guard isConnected else { throw .unreachable }
    }

    /// The connect attempt is over: a prompt the TV showed for it is not what the UI sees any more.
    private func attemptEnded(_ id: Int, _ runID: Int) {
        guard isSameRun(id, runID) else { return }
        session?.attemptingRun = nil
        session?.attemptPrompt = nil
        publish()
    }

    /// Marks the session connected when its controller is connected, and returns whether it is.
    private func takeOverConnection(_ id: Int, _ runID: Int) async throws(TVError) -> Bool {
        let before = try current(id, runID)
        let first = await before.controller.state
        guard isSameRun(id, runID) else { throw .cancelled }
        guard first.connection == .connected else { return false }
        // From here on the observer checks every update that is not `.connected`; the second read
        // catches a drop it passed over while the session was still connecting.
        session?.phase = .connected
        let snapshot = await before.controller.state
        guard isSameRun(id, runID) else { throw .cancelled }
        guard snapshot.connection == .connected, var current = session else {
            session?.phase = before.phase
            publish()
            return false
        }
        current.latest = snapshot
        current.lastConnected = snapshot
        current.poweredOffAt = nil
        current.announcements = .unknown
        current.startup = nil
        session = current
        current.engine.setHoldableKeys(snapshot.holdableKeys)
        publish()
        await recordReport(of: before.controller, keys: snapshot.supportedKeys, id, runID)
        return true
    }

    /// After a failed attempt: parks the session and rethrows a permanent error so the run stops;
    /// returns for an error worth another attempt.
    private func stopUnlessTransient(_ failure: TVError, _ id: Int, _ runID: Int) throws(TVError) {
        try ensureCurrent(id, runID)
        guard !failure.isTransient else { return }
        // The user closing the pairing screen only disconnects.
        try setPhase(failure == .cancelled ? .suspended : .failed(failure), id, runID)
        throw failure
    }

    private func runEnded(session id: Int, run runID: Int) async {
        guard var current = session, current.id == id, current.runID == runID else { return }
        current.run = nil
        let isUnsettled = current.phase.isConnecting
        if isUnsettled {
            // Cancelled by the caller (the pairing screen closed): stop trying.
            current.phase = .suspended
        }
        session = current
        if isUnsettled {
            publish()
            await tearDown(id)
        } else if current.runKind?.pairing == nil {
            // A run with a pairing screen ends with it: the TV may not be paired at all.
            await keepTryingIfUnanswered(id)
        }
    }

    /// Starts the `.probe` run for a TV that does not answer (asleep, or failed for a reason that
    /// may pass), in the foreground and when the configuration keeps trying. A TV that starts up
    /// gets a `.reconnect` run: the screen says that it is coming back.
    private func keepTryingIfUnanswered(_ id: Int) async {
        guard configuration.keepsTrying, !isInBackground, let current = session, current.id == id,
            current.phase.isWorthRetrying
        else { return }
        _ = await startRun(startupInProgress(id) == nil ? .probe : .reconnect, session: id)
    }
}

// MARK: - Drops and helpers

extension SessionManager {
    private func controllerDidChange(_ state: ControllerState, session id: Int) async {
        guard var current = session, current.id == id else { return }
        guard current.phase == .connected else {
            current.latest = state
            if current.attemptingRun == current.runID, case .pairing(let prompt) = state.connection {
                current.attemptPrompt = prompt
            }
            session = current
            publish()
            return
        }
        guard state.connection == .connected else {
            await confirmDrop(session: id, run: current.runID)
            return
        }
        current.latest = state
        current.lastConnected = state
        session = current
        current.engine.setHoldableKeys(state.holdableKeys)
        publish()
    }

    /// An update that is not `.connected` while the session is connected: a drop, or an update
    /// from before the connection was confirmed that arrives late. The controller knows which.
    private func confirmDrop(session id: Int, run runID: Int) async {
        guard let controller = session?.controller else { return }
        let now = await controller.state
        guard now.connection != .connected, isSameRun(id, runID), session?.phase == .connected else { return }
        session?.latest = now
        await connectionDropped(session: id, error: now.connection.failure)
    }

    /// Saves what the TV reported while connecting: its description of itself
    /// (`refreshedDevice()`) and the keys it supports (`keys`; an empty set keeps the saved ones).
    /// They go into the session's device at once, so Wake TV can use a MAC address the TV
    /// reported, and into the repository in the background, so the connection never waits for a
    /// file write. A description of another TV is ignored.
    private func recordReport(
        of controller: any TVController,
        keys: Set<RemoteKey>,
        _ id: Int,
        _ runID: Int
    ) async {
        let described = await controller.refreshedDevice()
        guard isSameRun(id, runID), var current = session, current.phase == .connected else { return }
        let deviceID = current.device.id
        var report = described?.id == deviceID ? described : nil
        var refreshed = current.device
        if !keys.isEmpty {
            report?.supportedKeys = keys
            refreshed.supportedKeys = keys
        }
        if let report {
            refreshed = DeviceMatching.refreshed(refreshed, with: report)
        }
        if refreshed != current.device {
            current.device = refreshed
            session = current
            publish()
        }
        guard let devices, report != nil || !keys.isEmpty else { return }
        Task { [report] in
            if let report {
                _ = try? await devices.refresh(report)
            } else {
                _ = try? await devices.saveSupportedKeys(keys, for: deviceID)
            }
        }
    }

    private func connectionDropped(session id: Int, error: TVError?) async {
        guard let current = session, current.id == id, current.phase == .connected else { return }
        if current.wasPoweredOffRecently || current.latest.connection == .asleep {
            session?.announcements = .fading
        }
        if let error, !error.isTransient {
            await stopConnection(of: id, phase: .failed(error))
        } else if current.wasPoweredOffRecently {
            await stopConnection(of: id, phase: .asleep)
            // Switched off from the app; it may come back on with its own remote.
            await keepTryingIfUnanswered(id)
        } else if isInBackground {
            await stopConnection(of: id, phase: .suspended)
        } else {
            _ = await startRun(.reconnect, session: id)
            await current.engine.cancelHolds()
        }
    }

    // MARK: - Helpers

    private func shouldWakeAutomatically(_ kind: Run, _ id: Int) -> Bool {
        // Only a TV that looks asleep: one that announces itself is on already.
        guard configuration.wakesOnConnect, waker != nil, let current = session, current.id == id,
            current.phase == .asleep, current.device.macAddress != nil, !current.wasPoweredOffRecently
        else { return false }
        switch kind {
        case .initial, .resume:
            return true
        case .reconnect, .wake, .adopt, .probe:
            // An adopted controller was connected moments ago: the TV is awake. A probe never
            // switches a TV on by surprise.
            return false
        }
    }

    private func sendWake(_ waker: any TVWaker, _ device: TVDevice) async {
        _ = try? await waker.wake(device)
    }

    private func pause(_ duration: Duration, _ id: Int, _ runID: Int) async throws(TVError) {
        do {
            try await clock.sleep(for: duration)
        } catch {
            throw .cancelled
        }
        try ensureCurrent(id, runID)
    }

    /// The session and run are still the ones this code works for (cancelled or not).
    private func isSameRun(_ id: Int, _ runID: Int) -> Bool {
        guard let current = session else { return false }
        return current.id == id && current.runID == runID
    }

    private func isCurrent(_ id: Int, _ runID: Int) -> Bool {
        isSameRun(id, runID) && !Task.isCancelled
    }

    func current(_ id: Int, _ runID: Int) throws(TVError) -> Session {
        guard let current = session, isCurrent(id, runID) else { throw .cancelled }
        return current
    }

    func ensureCurrent(_ id: Int, _ runID: Int) throws(TVError) {
        guard isCurrent(id, runID) else { throw .cancelled }
    }

    /// Moves the session to `phase` while the run is still the current one.
    private func setPhase(_ phase: Phase, _ id: Int, _ runID: Int) throws(TVError) {
        try ensureCurrent(id, runID)
        session?.phase = phase
        publish()
    }
}
