import Foundation
import RemoteCore

/// What `FakeTVController` does on a `connect` call.
public enum ConnectStep: Sendable {
    case succeed
    case fail(TVError)
    /// Waits until `finishConnect()`, `failConnect(with:)`, `disconnect()` or cancellation of the
    /// caller.
    case hang
    /// Plays the adapter's side of pairing: runs the script with the attempt number (1 for the
    /// first `connect`) and the pairing UI, then connects unless it throws. Without a pairing UI
    /// `connect` throws `TVError.pairingRequired`, as an adapter does. `finishConnect()`,
    /// `failConnect(with:)` and `disconnect()` end the script early (it is cancelled), like `.hang`.
    case pair(@Sendable (_ attempt: Int, _ pairing: any PairingInteraction) async throws -> Void)
}

/// A controller that records what it is asked to do and follows a script for `connect`, for tests
/// of code that drives a `TVController`. It keeps the adapter rules: `connect` returns only when
/// connected, `disconnect()` ends a `connect` in progress, and `perform` throws
/// `TVError.unreachable` while not connected.
public actor FakeTVController: TVController {
    public nonisolated let device: TVDevice
    /// Counts `connect` calls as they start.
    public nonisolated let connects = AsyncCounter()
    /// Counts `perform` calls as they start.
    public nonisolated let performCalls = AsyncCounter()
    /// Counts commands as they are recorded in `performed`.
    public nonisolated let performs = AsyncCounter()
    public nonisolated let disconnects = AsyncCounter()

    /// The commands performed, in order.
    public private(set) var performed: [Command] = []
    /// Whether each `connect` call got a pairing UI.
    public private(set) var pairingFlags: [Bool] = []

    private let broadcaster: StateBroadcaster<ControllerState>
    private var steps: [ConnectStep]
    private let otherwise: ConnectStep
    private let connectedState: ControllerState
    private var pendingConnect: Suspension?
    private var pendingPerform: Suspension?
    private var performFailure: TVError?
    private var reportedDevice: TVDevice?
    /// Published between `.connecting` and the connected state, like the late updates of a real
    /// adapter.
    private var noise: [ControllerState] = []

    /// - Parameters:
    ///   - steps: What the next `connect` calls do, in order.
    ///   - otherwise: What `connect` does once `steps` ran out.
    ///   - initialState: The state before the first `connect`; pass a connected state for a TV
    ///     that is ready without connecting.
    ///   - connectedState: The state a successful `connect` publishes.
    public init(
        device: TVDevice,
        steps: [ConnectStep] = [],
        otherwise: ConnectStep = .succeed,
        initialState: ControllerState = ControllerState(),
        connectedState: ControllerState = .connectedFake
    ) {
        self.device = device
        self.steps = steps
        self.otherwise = otherwise
        self.connectedState = connectedState
        broadcaster = StateBroadcaster(initialState)
    }

    public var state: ControllerState { broadcaster.value }

    public func stateUpdates() -> AsyncStream<ControllerState> {
        broadcaster.stream()
    }

    public func connect(pairing: (any PairingInteraction)?) async throws {
        pairingFlags.append(pairing != nil)
        let step = steps.isEmpty ? otherwise : steps.removeFirst()
        publish(.connecting)
        let wait = Suspension()
        pendingConnect = wait
        connects.increment()
        let attempt = connects.value
        do {
            switch step {
            case .succeed:
                break
            case .fail(let error):
                throw error
            case .hang:
                try await wait.wait()
            case .pair(let script):
                guard let pairing else { throw TVError.pairingRequired }
                try await Self.run(script, attempt: attempt, pairing: pairing, until: wait)
            }
        } catch {
            endConnect(wait)
            publish(.disconnected)
            throw error
        }
        endConnect(wait)
        for update in noise {
            broadcaster.send(update)
        }
        broadcaster.send(connectedState)
    }

    public func disconnect() async {
        pendingConnect?.resume(with: .failure(TVError.cancelled))
        pendingConnect = nil
        if state.connection != .disconnected {
            publish(.disconnected)
        }
        disconnects.increment()
    }

    public func perform(_ command: Command) async throws {
        performCalls.increment()
        if let wait = pendingPerform {
            pendingPerform = nil
            try await wait.wait()
        }
        guard state.connection == .connected else { throw TVError.unreachable }
        if let performFailure {
            throw performFailure
        }
        performed.append(command)
        performs.increment()
    }

    public func refreshedDevice() -> TVDevice? {
        reportedDevice
    }

    // MARK: - Test controls

    /// What `refreshedDevice()` returns: the device as the TV described itself.
    public func setRefreshedDevice(_ device: TVDevice?) {
        reportedDevice = device
    }

    /// Replaces what the next `connect` calls do.
    public func script(_ steps: [ConnectStep]) {
        self.steps = steps
    }

    /// Lets a `connect` waiting in `.hang` or `.pair` succeed now.
    public func finishConnect() {
        pendingConnect?.resume(with: .success(()))
        pendingConnect = nil
    }

    /// Makes a `connect` waiting in `.hang` or `.pair` fail now, like one that timed out.
    public func failConnect(with error: TVError) {
        pendingConnect?.resume(with: .failure(error))
        pendingConnect = nil
    }

    /// Updates published after `.connecting`, before the connected state.
    public func setNoise(_ updates: [ControllerState]) {
        noise = updates
    }

    /// Makes every `perform` throw `error`; nil performs again.
    public func failPerform(with error: TVError?) {
        performFailure = error
    }

    /// The next `perform` waits until the returned suspension is resumed.
    public func holdNextPerform() -> Suspension {
        let wait = Suspension()
        pendingPerform = wait
        return wait
    }

    /// The connection ends on the TV's side.
    public func simulateDrop(_ connection: ConnectionState = .disconnected) {
        publish(connection)
    }

    /// Publishes any state, such as a volume change or new capabilities.
    public func publishState(_ update: ControllerState) {
        broadcaster.send(update)
    }

    // MARK: - Helpers

    private func publish(_ connection: ConnectionState) {
        broadcaster.send(ControllerState(connection: connection))
    }

    private func endConnect(_ wait: Suspension) {
        if pendingConnect === wait {
            pendingConnect = nil
        }
    }

    /// Runs a pairing script until it ends or `wait` is resumed, whichever comes first, and
    /// cancels the other.
    private static func run(
        _ script: @escaping @Sendable (Int, any PairingInteraction) async throws -> Void,
        attempt: Int,
        pairing: any PairingInteraction,
        until wait: Suspension
    ) async throws {
        try await withThrowingTaskGroup(of: Void.self) { group in
            group.addTask {
                try await script(attempt, pairing)
            }
            group.addTask {
                try await wait.wait()
            }
            defer { group.cancelAll() }
            _ = try await group.next()
        }
    }
}

extension ControllerState {
    /// A connected TV with a d-pad, volume and power: what `FakeTVController` publishes by default.
    public static let connectedFake = ControllerState(
        connection: .connected,
        capabilities: [.dpad, .volume, .power],
        supportedKeys: [.up, .down, .left, .right, .select, .volumeUp, .volumeDown, .power]
    )
}
