import Foundation

/// Owns the single foreground session: the active TV, its controller and its command engine.
///
/// - Connects through the `TVControllerFactory`, after checking the `KillSwitchProvider`.
/// - Reconnects with `ExponentialBackoff` when the connection drops (not right after the user
///   switched the TV off), and shows the TV as asleep when it stops answering.
/// - A paired TV stays paired (#21): in the foreground the session keeps trying a TV that does
///   not answer, the delay growing to the backoff's maximum, until it answers. Only a refusal of
///   the stored pairing stops it (`SessionState.needsPairing`). It never deletes stored secrets.
/// - A TV that does not answer but still announces itself (`TVPresence`) is on and cannot be
///   reached: it shows as `.failed(.unreachable)` instead of asleep, and the session tries again
///   every `awakeRetryInterval` (#28).
/// - A TV that refuses the connection is starting up, unless it was just switched off: it shows as
///   reconnecting and is tried as often, for up to `startupWindow`. Only then it shows as
///   `.failed(.connectionRefused)`.
/// - A prompt the TV shows during an automatic reconnect (Allow) is published as
///   `.pairing(prompt)`, and the session waits for the answer. It never asks again by itself:
///   when nobody answers (`.pairingTimedOut`), it stops until the user tries again.
/// - Closes the connection after `backgroundTimeout` in the background, tries nothing there, and
///   reconnects at once on foreground or after `networkDidChange()`: stored credentials, no
///   backoff before the first attempt.
/// - Wakes a sleeping TV through the `TVWaker` (`wake()`, or power on while asleep), then retries
///   for a bounded time.
/// - Sends commands in order through a `CommandEngine`; a command sent while a reconnect is in
///   progress waits up to `commandGracePeriod`.
/// - After each connect, saves what the TV reported about itself (`refreshedDevice()`: MAC
///   address, model...) into the session's device, so Wake TV can use it, and into `devices`.
///
/// The app calls `enterBackground()` and `enterForeground()` from its scene phase, and
/// `networkDidChange()` from its network path monitor.
public actor SessionManager {
    let factory: any TVControllerFactory
    let killSwitches: any KillSwitchProvider
    let waker: (any TVWaker)?
    /// Without it every TV that does not answer looks asleep.
    let presence: (any TVPresence)?
    /// Where reports of the TVs about themselves are saved.
    let devices: DeviceRepository?
    let clock: any Clock<Duration>
    let configuration: Configuration
    private let broadcaster = StateBroadcaster(SessionState.idle)
    private let activeEngine = LockedValue<CommandEngine?>(nil)

    var session: Session?
    private var generation = 0
    private var nextSessionID = 0
    var isInBackground = false
    private var backgroundSince: Stopwatch?
    private var backgroundTimer: Task<Void, Never>?

    public init(
        factory: any TVControllerFactory,
        killSwitches: any KillSwitchProvider,
        waker: (any TVWaker)? = nil,
        presence: (any TVPresence)? = nil,
        devices: DeviceRepository? = nil,
        clock: any Clock<Duration> = ContinuousClock(),
        configuration: Configuration = Configuration()
    ) {
        self.factory = factory
        self.killSwitches = killSwitches
        self.waker = waker
        self.presence = presence
        self.devices = devices
        self.clock = clock
        self.configuration = configuration
    }

    // MARK: - State

    /// The latest session state.
    public nonisolated var state: SessionState { broadcaster.value }

    /// Session states for the UI, starting with the current one.
    public nonisolated func stateUpdates() -> AsyncStream<SessionState> {
        broadcaster.stream()
    }

    // MARK: - Choosing a TV

    /// Makes `device` the active TV and connects to it, pairing through `pairing` when the TV
    /// asks. The previous TV's session is closed first. Returns once connected; otherwise throws
    /// why (`.disabledRemotely`, `.pairingRequired`, `.unreachable` when the TV does not answer...),
    /// and the state shows it too. Without `pairing` this can take a while: several attempts, and
    /// up to `startupWindow` for a TV that starts up.
    public func connect(to device: TVDevice, pairing: (any PairingInteraction)? = nil) async throws(TVError) {
        generation += 1
        let request = generation
        let id: Int
        if let current = session, current.device.id == device.id, current.device.hasSameEndpoint(as: device) {
            if current.phase == .connected {
                return
            }
            session?.device = DeviceMatching.filling(device, from: current.device)
            id = current.id
        } else {
            await endSession()
            guard generation == request else { throw .cancelled }
            id = try await beginSession(with: device, request: request)
        }
        session?.poweredOffAt = nil
        guard let run = await startRun(.initial(pairing), session: id) else { throw .cancelled }
        try await value(of: run)
    }

    /// A new controller for a pairing flow, not connected yet. Hand it to the pairing screen, and
    /// to `adopt(_:)` once paired. Throws `.disabledRemotely` when the TV's protocol is switched
    /// off and `.unsupported` when no adapter knows the TV.
    public func makePairingController(for device: TVDevice) async throws(TVError) -> any TVController {
        if await killSwitches.isDisabled(device.tvProtocol) {
            throw .disabledRemotely
        }
        return try await makeController(for: device)
    }

    /// Makes the TV of `controller`, which a pairing flow connected, the active TV and keeps that
    /// connection: the controller is not connected again, so the TV shows no second prompt. The
    /// previous TV's session is closed first. A controller that lost its connection meanwhile is
    /// connected again, without pairing. Returns once connected; otherwise throws like
    /// `connect(to:)`. When the protocol is switched off remotely, the controller is disconnected
    /// and this throws `.disabledRemotely`. The state shows the TV as saved in `devices` (custom
    /// name, room) when it is saved there; otherwise `controller.device`, and then pass the saved
    /// copy to `update(_:)`.
    public func adopt(_ controller: any TVController) async throws(TVError) {
        generation += 1
        let request = generation
        let id: Int
        if let current = session, current.controller === controller {
            if current.phase == .connected {
                return
            }
            id = current.id
        } else {
            await endSession()
            guard generation == request else {
                await controller.disconnect()
                throw .cancelled
            }
            id = makeSession(with: controller, device: savedCopy(of: controller.device))
        }
        guard let run = await startRun(.adopt, session: id) else { throw .cancelled }
        try await value(of: run)
    }

    /// Ends the session: closes the connection and clears the active TV.
    public func disconnect() async {
        generation += 1
        await endSession()
    }

    /// Keeps the active TV's details (name, room) fresh after an edit. What the TV reported about
    /// itself (MAC address, model...) stays when `device` lacks it.
    public func update(_ device: TVDevice) {
        guard let current = session, current.device.id == device.id, current.device.hasSameEndpoint(as: device)
        else { return }
        session?.device = DeviceMatching.filling(device, from: current.device)
        publish()
    }

    // MARK: - App lifecycle

    /// The app moved to the background. The connection stays open for `backgroundTimeout`; a TV
    /// that does not answer is not tried until the foreground.
    public func enterBackground() {
        guard !isInBackground else { return }
        isInBackground = true
        stopKeepingTrying()
        forgetPresence()
        let clock = self.clock
        backgroundSince = Stopwatch(clock: clock)
        backgroundTimer?.cancel()
        let timeout = configuration.backgroundTimeout
        backgroundTimer = Task { [weak self] in
            do {
                try await clock.sleep(for: timeout)
            } catch {
                return
            }
            await self?.backgroundTimeoutElapsed()
        }
    }

    /// The app is in the foreground again: reconnects at once when the connection was closed or
    /// lost, re-checks a TV that looked asleep, and cuts the backoff of a reconnect short, but
    /// never takes away a prompt the TV shows (Allow). Returns once the reconnect has started.
    public func enterForeground() async {
        let timeAway = backgroundSince?.elapsed
        isInBackground = false
        backgroundSince = nil
        backgroundTimer?.cancel()
        backgroundTimer = nil
        // The time away says nothing about how long the TV takes to start up.
        session?.startup = nil
        if let timeAway, timeAway >= configuration.backgroundTimeout {
            // A TV switched off from the app before that may be on again.
            session?.announcements = .unknown
            if let current = session, current.phase == .connected {
                // The app was suspended before the timer could close the connection, which is most
                // likely dead by now: start over.
                await stopConnection(of: current.id, phase: .suspended)
            }
        }
        guard !isInBackground, let current = session, !current.isWaitingForAnswerOnTV,
            current.phase.resumesOnForeground || current.isReconnectingAfterDrop
        else { return }
        _ = await startRun(.resume, session: current.id)
    }

    /// The device's network changed (a Wi-Fi network joined or switched, a path back after a
    /// loss): a TV that does not answer, or that is reconnecting after a drop, is tried again at
    /// once. A connected TV is left alone (its adapter notices a dead connection), and so is a
    /// prompt the TV shows; nothing happens in the background. Returns once the reconnect has
    /// started.
    public func networkDidChange() async {
        guard !isInBackground, let current = session, !current.isWaitingForAnswerOnTV,
            current.phase.isWorthRetrying || current.isReconnectingAfterDrop
        else { return }
        _ = await startRun(.resume, session: current.id)
    }

    // MARK: - Retrying, waking and kill switches

    /// Tries the active TV again now (a "Try again" button). Returns once connected. When the caller
    /// stops waiting, the session goes on by itself: a screen that closes never leaves the TV
    /// disconnected (#21).
    public func reconnect() async throws(TVError) {
        guard let current = session else { throw .unreachable }
        if current.phase == .connected {
            return
        }
        guard let run = await startRun(.resume, session: current.id) else { throw .cancelled }
        try await outcome(of: run)
    }

    /// Wakes the active TV through the `TVWaker` and reconnects, retrying for `wakeRetryWindow`, or
    /// longer while the TV starts up. Throws `.unsupported` when the TV has no MAC address or there
    /// is no waker, `.connectionRefused` when the TV never finishes starting up, and `.unreachable`
    /// when it still does not answer: the state then shows it asleep, or `.failed(.unreachable)`
    /// when it announces itself.
    public func wake() async throws(TVError) {
        guard let current = session else { throw .unreachable }
        if current.phase == .connected {
            return
        }
        guard current.device.macAddress != nil, waker != nil else { throw .unsupported }
        session?.poweredOffAt = nil
        guard let run = await startRun(.wake, session: current.id) else { throw .cancelled }
        try await value(of: run)
    }

    /// Re-checks the kill switches (after a config refresh): closes the session when its protocol
    /// is now disabled, and reconnects when it is enabled again.
    public func killSwitchesDidChange() async {
        guard let current = session else { return }
        let isDisabled = await killSwitches.isDisabled(current.device.tvProtocol)
        guard let latest = session, latest.id == current.id else { return }
        let isStoppedByKillSwitch = latest.phase == .failed(.disabledRemotely)
        if isDisabled, !isStoppedByKillSwitch {
            await stopConnection(of: latest.id, phase: .failed(.disabledRemotely))
        } else if !isDisabled, isStoppedByKillSwitch, !isInBackground {
            _ = await startRun(.resume, session: latest.id)
        }
    }

    // MARK: - Internals shared with the connection code

    /// Sends the session state to subscribers (when it changed) and opens or closes the command
    /// gate to match.
    func publish() {
        guard let current = session else {
            broadcast(.idle)
            return
        }
        current.gate.set(current.phase.gateStatus)
        broadcast(SessionState(device: current.device, controller: current.snapshot))
    }

    private func broadcast(_ state: SessionState) {
        if broadcaster.value != state {
            broadcaster.send(state)
        }
    }

    private func beginSession(with device: TVDevice, request: Int) async throws(TVError) -> Int {
        let controller = try await makeController(for: device)
        guard generation == request else {
            await controller.disconnect()
            throw .cancelled
        }
        return makeSession(with: controller, device: device)
    }

    private func makeController(for device: TVDevice) async throws(TVError) -> any TVController {
        do {
            return try await factory.makeController(for: device)
        } catch let error as TVError {
            throw error
        } catch is CancellationError {
            throw .cancelled
        } catch {
            // No adapter knows this TV.
            throw .unsupported
        }
    }

    /// `device` as saved in `devices` (the user's name and room) when it is saved at the same
    /// address, with what `device` knows filling the gaps; otherwise `device`.
    private func savedCopy(of device: TVDevice) -> TVDevice {
        guard let saved = devices?.saved.device(device.id), saved.hasSameEndpoint(as: device) else {
            return device
        }
        return DeviceMatching.filling(saved, from: device)
    }

    private func makeSession(with controller: any TVController, device: TVDevice) -> Int {
        nextSessionID += 1
        let id = nextSessionID
        let gate = ConnectionGate(.waiting)
        let engine = CommandEngine(
            controller: controller,
            gate: gate,
            clock: clock,
            keyRepeat: configuration.keyRepeat,
            gracePeriod: configuration.commandGracePeriod
        )
        var session = Session(id: id, device: device, controller: controller, engine: engine, gate: gate)
        session.observer = observe(controller, session: id)
        self.session = session
        activeEngine.set(engine)
        publish()
        return id
    }

    private func endSession() async {
        guard let ending = session else { return }
        session = nil
        activeEngine.set(nil)
        ending.gate.set(.closed(.cancelled))
        ending.observer?.cancel()
        ending.run?.cancel()
        ending.presenceQuestion?.cancel()
        publish()
        await ending.engine.cancelHolds()
        await ending.controller.disconnect()
    }

    private func backgroundTimeoutElapsed() async {
        backgroundTimer = nil
        guard isInBackground, let current = session else { return }
        await stopConnection(of: current.id, phase: .suspended)
    }
}

// MARK: - Commands

extension SessionManager {
    /// Sends one command to the active TV, in order with every other command. Power commands go
    /// through the session: power on (or the power key) wakes a TV that is not connected.
    public nonisolated func send(_ command: Command) async throws(TVError) {
        if command.powerIntent != nil {
            try await sendPower(command)
            return
        }
        guard let engine = activeEngine.value else { throw .unreachable }
        try await engine.send(command)
    }

    /// Starts pressing a key: native hold or repeated taps (see `CommandEngine.keyDown(_:)`).
    public nonisolated func keyDown(_ key: RemoteKey) async throws(TVError) {
        let tap = Command.key(key, .tap)
        if tap.powerIntent != nil {
            try await sendPower(tap)
            return
        }
        guard let engine = activeEngine.value else { throw .unreachable }
        try await engine.keyDown(key)
    }

    /// Stops pressing a key (see `CommandEngine.keyUp(_:)`).
    public nonisolated func keyUp(_ key: RemoteKey) async throws(TVError) {
        guard Command.key(key, .tap).powerIntent == nil, let engine = activeEngine.value else { return }
        try await engine.keyUp(key)
    }

    /// Installed apps of the connected TV.
    public func apps() async throws(TVError) -> [TVApp] {
        let controller = try connectedController()
        do {
            return try await controller.apps()
        } catch {
            throw TVError(error)
        }
    }

    /// Inputs of the connected TV.
    public func inputs() async throws(TVError) -> [TVInput] {
        let controller = try connectedController()
        do {
            return try await controller.inputs()
        } catch {
            throw TVError(error)
        }
    }

    /// Channels of the connected TV.
    public func channels() async throws(TVError) -> [TVChannel] {
        let controller = try connectedController()
        do {
            return try await controller.channels()
        } catch {
            throw TVError(error)
        }
    }

    private func sendPower(_ command: Command) async throws(TVError) {
        guard let current = session, let intent = command.powerIntent else { throw .unreachable }
        if current.phase.wantsWake(for: intent) {
            if current.device.macAddress != nil, waker != nil {
                try await wake()
            } else {
                try await reconnect()
            }
            return
        }
        guard current.phase == .connected || current.phase.isConnecting else { throw current.phase.commandError }
        if intent != .on {
            let clock = self.clock
            session?.poweredOffAt = Stopwatch(clock: clock)
        }
        do {
            try await current.engine.send(command)
        } catch {
            if intent != .on, session?.id == current.id {
                session?.poweredOffAt = nil
            }
            throw TVError(error)
        }
    }

    private func connectedController() throws(TVError) -> any TVController {
        guard let current = session else { throw .unreachable }
        guard current.phase == .connected else { throw current.phase.commandError }
        return current.controller
    }
}
