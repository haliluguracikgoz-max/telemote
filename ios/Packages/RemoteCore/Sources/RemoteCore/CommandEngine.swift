import Foundation

/// Runs one session's commands strictly in the order they arrive, one at a time, and turns held
/// keys into native press-and-hold or repeated taps.
///
/// The tap path is one hop into this actor and one into the controller: no extra task, queue or
/// stream in between, so a tap reaches the adapter's socket write well inside the 30 ms budget.
public actor CommandEngine {
    private enum HoldKind {
        case native
        case single
        case repeating(Task<Void, Never>)
    }

    private struct Hold {
        let id: Int
        var kind: HoldKind
        var failure: TVError?
    }

    private let controller: any TVController
    private let gate: ConnectionGate
    private let clock: any Clock<Duration>
    private let timing: KeyRepeatTiming
    private let gracePeriod: Duration
    private let holdableKeys = LockedValue<Set<RemoteKey>>([])

    private var isBusy = false
    private var queue: [CheckedContinuation<Void, Never>] = []
    private var holds: [RemoteKey: Hold] = [:]
    private var nextHoldID = 0

    /// An engine for a controller that is already connected (for example a widget's short-lived
    /// connection). Commands go straight to the controller.
    public init(
        controller: any TVController,
        clock: any Clock<Duration> = ContinuousClock(),
        keyRepeat: KeyRepeatTiming = KeyRepeatTiming()
    ) {
        self.init(controller: controller, gate: ConnectionGate(.open), clock: clock, keyRepeat: keyRepeat)
    }

    /// An engine whose commands wait at `gate`, up to `gracePeriod` while it is `.waiting`.
    init(
        controller: any TVController,
        gate: ConnectionGate,
        clock: any Clock<Duration>,
        keyRepeat: KeyRepeatTiming,
        gracePeriod: Duration = .zero
    ) {
        self.controller = controller
        self.gate = gate
        self.clock = clock
        self.timing = keyRepeat
        self.gracePeriod = gracePeriod
    }

    /// The keys the TV holds natively (`ControllerState.holdableKeys`). Others repeat by taps.
    public nonisolated func setHoldableKeys(_ keys: Set<RemoteKey>) {
        holdableKeys.set(keys)
    }

    /// Sends `command` after every command accepted before it. Failures come back as `TVError`.
    public func send(_ command: Command) async throws(TVError) {
        // A command may wait for a reconnect up to `gracePeriod` from now. Time it only when it
        // may wait at all, so the common tap path does no extra work.
        let clock = self.clock
        let waiting: Stopwatch? = (isBusy || !gate.isOpen) ? Stopwatch(clock: clock) : nil
        await acquireTurn()
        defer { releaseTurn() }
        try await write(command, waitingSince: waiting)
    }

    /// Starts pressing `key`: `.down` on a TV that holds it natively; otherwise one tap now and,
    /// for keys that repeat while held, more taps (after `initialDelay`, every `interval`) until
    /// `keyUp`. Throws when the first write fails.
    public func keyDown(_ key: RemoteKey) async throws(TVError) {
        if holds[key] != nil {
            await endStaleHold(key)
        }
        let isNative = holdableKeys.value.contains(key)
        guard isNative || key.repeatsWhileHeld else {
            try await send(.key(key, .tap))
            return
        }
        nextHoldID += 1
        let id = nextHoldID
        holds[key] = Hold(id: id, kind: isNative ? .native : .single, failure: nil)
        do {
            try await send(.key(key, isNative ? .down : .tap))
        } catch {
            if isHolding(key, id) {
                holds[key] = nil
            }
            throw TVError(error)
        }
        guard !isNative, isHolding(key, id) else { return }
        let task = Task { [weak self] in
            guard let self else { return }
            await self.repeatWhileHeld(key, holdID: id)
        }
        holds[key]?.kind = .repeating(task)
    }

    /// Stops pressing `key`: `.up` on a TV that holds it natively, otherwise stops the repeats.
    /// Throws the failure that stopped a repeat early, so the UI can still show it.
    public func keyUp(_ key: RemoteKey) async throws(TVError) {
        guard let hold = holds.removeValue(forKey: key) else { return }
        switch hold.kind {
        case .native:
            try await send(.key(key, .up))
        case .repeating(let task):
            task.cancel()
        case .single:
            break
        }
        if let failure = hold.failure {
            throw failure
        }
    }

    /// Stops every held key without sending anything: the connection dropped or the session ended.
    public func cancelHolds() {
        for case .repeating(let task) in holds.values.map(\.kind) {
            task.cancel()
        }
        holds.removeAll()
    }

    // MARK: - Private

    private func write(_ command: Command, waitingSince stopwatch: Stopwatch?) async throws(TVError) {
        if !gate.isOpen {
            let waited = stopwatch?.elapsed ?? .zero
            try await gate.waitUntilOpen(timeout: gracePeriod - waited, clock: clock)
        }
        do {
            try await controller.perform(command)
        } catch {
            throw TVError(error)
        }
    }

    private func acquireTurn() async {
        guard isBusy else {
            isBusy = true
            return
        }
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            queue.append(continuation)
        }
    }

    private func releaseTurn() {
        if queue.isEmpty {
            isBusy = false
        } else {
            queue.removeFirst().resume()
        }
    }

    /// Commands waiting for their turn (for tests).
    var waitingCount: Int { queue.count }

    /// The keys being held (for tests).
    var heldKeys: Set<RemoteKey> { Set(holds.keys) }

    /// The failure that stopped `key`'s repeat, while it is still held (for tests).
    func holdFailure(for key: RemoteKey) -> TVError? {
        holds[key]?.failure
    }

    private func isHolding(_ key: RemoteKey, _ holdID: Int) -> Bool {
        holds[key]?.id == holdID
    }

    /// A second `keyDown` without `keyUp` (a lost touch-up): finish the old press first.
    private func endStaleHold(_ key: RemoteKey) async {
        guard let hold = holds.removeValue(forKey: key) else { return }
        switch hold.kind {
        case .native:
            try? await send(.key(key, .up))
        case .repeating(let task):
            task.cancel()
        case .single:
            break
        }
    }

    private func repeatWhileHeld(_ key: RemoteKey, holdID: Int) async {
        var heldFor = timing.initialDelay
        do {
            try await clock.sleep(for: timing.initialDelay)
            while isHolding(key, holdID), heldFor <= timing.maximumHold {
                try await repeatTap(key, holdID: holdID)
                try await clock.sleep(for: timing.interval)
                heldFor += timing.interval
            }
        } catch let error as TVError {
            if isHolding(key, holdID) {
                holds[key]?.failure = error
            }
            return
        } catch {
            return
        }
        if isHolding(key, holdID) {
            holds[key] = nil
        }
    }

    private func repeatTap(_ key: RemoteKey, holdID: Int) async throws(TVError) {
        await acquireTurn()
        defer { releaseTurn() }
        guard isHolding(key, holdID), !Task.isCancelled else { return }
        switch gate.status {
        case .open:
            break
        case .waiting:
            throw .unreachable
        case .closed(let error):
            throw error
        }
        try await write(.key(key, .tap), waitingSince: nil)
    }
}
