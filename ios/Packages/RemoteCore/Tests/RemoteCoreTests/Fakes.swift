import Foundation
import Synchronization
import Testing

@testable import RemoteCore

/// A wait that the test ends with `resume(with:)`, or that ends when its task is cancelled.
final class Suspension: Sendable {
    private struct State {
        var continuation: CheckedContinuation<Void, any Error>?
        var result: Result<Void, any Error>?
    }

    private let state = Mutex(State())

    func wait() async throws {
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
                let result = state.withLock { state -> Result<Void, any Error>? in
                    if let result = state.result {
                        return result
                    }
                    state.continuation = continuation
                    return nil
                }
                if let result {
                    continuation.resume(with: result)
                }
            }
        } onCancel: {
            resume(with: .failure(CancellationError()))
        }
    }

    /// Ends the wait; only the first call counts.
    func resume(with result: Result<Void, any Error>) {
        let continuation = state.withLock { state -> CheckedContinuation<Void, any Error>? in
            guard state.result == nil else { return nil }
            state.result = result
            let continuation = state.continuation
            state.continuation = nil
            return continuation
        }
        continuation?.resume(with: result)
    }
}

/// What the fake controller does on its next `connect`.
enum ConnectStep: Sendable {
    case succeed
    case fail(TVError)
    /// Waits until `finishConnect()`, `disconnect()` or cancellation of the caller.
    case hang
}

/// A controller that records what it is asked to do and follows a script for `connect`.
actor FakeTVController: TVController {
    nonisolated let device: TVDevice
    /// Counts `connect` calls as they start.
    nonisolated let connects = AsyncCounter()
    /// Counts `perform` calls as they start, and commands as they are recorded.
    nonisolated let performCalls = AsyncCounter()
    nonisolated let performs = AsyncCounter()
    nonisolated let disconnects = AsyncCounter()

    private let broadcaster = StateBroadcaster(ControllerState())
    private var steps: [ConnectStep]
    private var pendingConnect: Suspension?
    private var pendingPerform: Suspension?
    private var performFailure: TVError?
    /// Published between `.connecting` and the connected state, like the late updates of a real
    /// adapter.
    private var noise: [ControllerState] = []
    private let connectedState: ControllerState
    private(set) var performed: [Command] = []
    private(set) var pairingFlags: [Bool] = []

    init(device: TVDevice = .sample(), steps: [ConnectStep] = [], connectedState: ControllerState = .connectedFake) {
        self.device = device
        self.steps = steps
        self.connectedState = connectedState
    }

    var state: ControllerState { broadcaster.value }

    func stateUpdates() -> AsyncStream<ControllerState> {
        broadcaster.stream()
    }

    func connect(pairing: (any PairingInteraction)?) async throws {
        pairingFlags.append(pairing != nil)
        let step = steps.isEmpty ? ConnectStep.succeed : steps.removeFirst()
        publish(.connecting)
        let wait = Suspension()
        if case .hang = step {
            pendingConnect = wait
        }
        connects.increment()
        do {
            switch step {
            case .succeed:
                break
            case .fail(let error):
                throw error
            case .hang:
                try await wait.wait()
            }
        } catch {
            publish(.disconnected)
            throw error
        }
        for update in noise {
            broadcaster.send(update)
        }
        broadcaster.send(connectedState)
    }

    func disconnect() async {
        pendingConnect?.resume(with: .failure(TVError.cancelled))
        pendingConnect = nil
        if state.connection != .disconnected {
            publish(.disconnected)
        }
        disconnects.increment()
    }

    func perform(_ command: Command) async throws {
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

    // MARK: Test controls

    /// Replaces what the next `connect` calls do.
    func script(_ steps: [ConnectStep]) {
        self.steps = steps
    }

    func finishConnect() {
        pendingConnect?.resume(with: .success(()))
        pendingConnect = nil
    }

    func setNoise(_ updates: [ControllerState]) {
        noise = updates
    }

    func failPerform(with error: TVError?) {
        performFailure = error
    }

    /// The next `perform` waits until the returned suspension is resumed.
    func holdNextPerform() -> Suspension {
        let wait = Suspension()
        pendingPerform = wait
        return wait
    }

    /// The connection ends on the TV's side.
    func simulateDrop(_ connection: ConnectionState = .disconnected) {
        publish(connection)
    }

    func publishState(_ update: ControllerState) {
        broadcaster.send(update)
    }

    private func publish(_ connection: ConnectionState) {
        broadcaster.send(ControllerState(connection: connection))
    }
}

/// Hands out the registered fake for a device, or a new one that connects at once.
final class FakeFactory: TVControllerFactory {
    private let controllers = Locked<[DeviceID: FakeTVController]>([:])

    func register(_ controller: FakeTVController) {
        controllers.update { $0[controller.device.id] = controller }
    }

    func makeController(for device: TVDevice) async throws -> any TVController {
        if let existing = controllers.value[device.id] {
            return existing
        }
        let controller = FakeTVController(device: device)
        register(controller)
        return controller
    }
}

final class FakeKillSwitches: KillSwitchProvider {
    let disabled = Locked<Set<TVProtocol>>([])

    func isDisabled(_ tvProtocol: TVProtocol) async -> Bool {
        disabled.value.contains(tvProtocol)
    }
}

final class FakeWaker: TVWaker {
    let wakes = AsyncCounter()

    func wake(_ device: TVDevice) async throws {
        wakes.increment()
    }
}

struct FakePairing: PairingInteraction {
    func show(_ prompt: PairingPrompt) async {}

    func requestCode(_ format: CodeFormat, attempt: Int) async throws -> String {
        throw TVError.cancelled
    }

    func finish() async {}
}

/// The fakes a session test needs, fresh for every test.
struct SessionHarness {
    let clock = ManualClock()
    let factory = FakeFactory()
    let killSwitches = FakeKillSwitches()
    let waker = FakeWaker()

    func makeManager(_ configuration: SessionManager.Configuration = .testing()) -> SessionManager {
        SessionManager(
            factory: factory,
            killSwitches: killSwitches,
            waker: waker,
            clock: clock,
            configuration: configuration
        )
    }

    /// A session connected to a new fake TV.
    func connected(
        _ device: TVDevice = .sample(),
        configuration: SessionManager.Configuration = .testing()
    ) async throws -> (SessionManager, FakeTVController) {
        let fake = FakeTVController(device: device)
        factory.register(fake)
        let manager = makeManager(configuration)
        try await manager.connect(to: device)
        return (manager, fake)
    }

    /// A session whose TV did not answer: the first connect failed and the TV shows as asleep.
    /// `steps` script the connects after that.
    func asleep(
        _ device: TVDevice,
        then steps: [ConnectStep],
        configuration: SessionManager.Configuration = .testing(attempts: 1)
    ) async throws -> (SessionManager, FakeTVController) {
        let fake = FakeTVController(device: device, steps: [.fail(.unreachable)] + steps)
        factory.register(fake)
        let manager = makeManager(configuration)
        await #expect(throws: TVError.unreachable) {
            try await manager.connect(to: device)
        }
        #expect(manager.state.connection == .asleep)
        return (manager, fake)
    }
}

extension SessionManager.Configuration {
    /// Backoff without jitter (1 s, 2 s, 4 s...), so tests know every delay.
    static func testing(
        attempts: Int = 6,
        initialBackoff: Duration = .seconds(1),
        wakeRetryWindow: Duration = .seconds(25),
        wakesOnConnect: Bool = false
    ) -> Self {
        Self(
            backoff: ExponentialBackoff(initial: initialBackoff, maximum: .seconds(8), multiplier: 2, jitter: 0),
            maximumReconnectAttempts: attempts,
            wakeRetryWindow: wakeRetryWindow,
            wakesOnConnect: wakesOnConnect
        )
    }
}

extension TVDevice {
    static func sample(
        name: String = "Living Room",
        host: String = "192.168.1.20",
        mac: MACAddress? = nil
    ) -> TVDevice {
        TVDevice(tvProtocol: .lgWebOS, name: name, host: host, macAddress: mac)
    }
}

extension ControllerState {
    static let connectedFake = ControllerState(
        connection: .connected,
        capabilities: [.dpad, .volume, .power],
        supportedKeys: [.up, .down, .left, .right, .select, .volumeUp, .volumeDown, .power]
    )
}

/// Returns the first published session state that matches.
@discardableResult
func waitForState(of manager: SessionManager, where predicate: (SessionState) -> Bool) async -> SessionState {
    for await state in manager.stateUpdates() where predicate(state) {
        return state
    }
    return manager.state
}

/// Yields until `condition` holds, for state that sends no notification.
func eventually(_ condition: () async -> Bool) async {
    for _ in 0..<10_000 {
        if await condition() {
            return
        }
        await Task.yield()
    }
    Issue.record("The condition never held")
}

/// Runs `tap` `count` times on the real clock and returns the 95th percentile duration.
func tapLatency95(count: Int, _ tap: () async throws -> Void) async rethrows -> Duration {
    let clock = ContinuousClock()
    var samples: [Duration] = []
    samples.reserveCapacity(count)
    for _ in 0..<count {
        let start = clock.now
        try await tap()
        samples.append(start.duration(to: clock.now))
    }
    samples.sort()
    return samples[min(samples.count - 1, samples.count * 95 / 100)]
}
