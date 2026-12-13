import Foundation
import RemoteCoreTesting
import Testing

@testable import RemoteCore

/// The fakes a session test needs, fresh for every test.
struct SessionHarness {
    let clock = ManualClock()
    let factory = FakeFactory()
    let killSwitches = FakeKillSwitches()
    let waker = FakeWaker()

    func makeManager(
        _ configuration: SessionManager.Configuration = .testing(),
        devices: DeviceRepository? = nil
    ) -> SessionManager {
        SessionManager(
            factory: factory,
            killSwitches: killSwitches,
            waker: waker,
            devices: devices,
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
    /// Backoff without jitter (1 s, 2 s, 4 s...), so tests know every delay. Unlike the app, it
    /// does not keep trying a TV that does not answer unless `keepsTrying` (see
    /// `SessionPersistenceTests`).
    static func testing(
        attempts: Int = 6,
        keepsTrying: Bool = false,
        initialBackoff: Duration = .seconds(1),
        wakeRetryWindow: Duration = .seconds(25),
        wakesOnConnect: Bool = false
    ) -> Self {
        Self(
            backoff: ExponentialBackoff(initial: initialBackoff, maximum: .seconds(8), multiplier: 2, jitter: 0),
            maximumReconnectAttempts: attempts,
            keepsTrying: keepsTrying,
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

    /// The device as a session shows it once a fake TV connected: with the keys the fake reported
    /// (`ControllerState.connectedFake`).
    func withFakeKeys() -> TVDevice {
        var device = self
        device.supportedKeys = ControllerState.connectedFake.supportedKeys
        return device
    }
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
