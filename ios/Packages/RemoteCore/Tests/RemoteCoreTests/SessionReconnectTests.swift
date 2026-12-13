import Foundation
import RemoteCoreTesting
import Testing

@testable import RemoteCore

@Suite("Session: reconnecting", .timeLimit(.minutes(1)))
struct SessionReconnectTests {
    let harness = SessionHarness()

    private var clock: ManualClock { harness.clock }

    @Test func reconnectsWithBackoffAfterADrop() async throws {
        let (manager, fake) = try await harness.connected()
        await fake.script([.fail(.unreachable), .succeed])
        await fake.simulateDrop()
        let reconnecting = await waitForState(of: manager) { $0.connection == .reconnecting(attempt: 1) }
        // The remote keeps its layout while it reconnects.
        #expect(reconnecting.controller.capabilities == ControllerState.connectedFake.capabilities)
        await clock.waitForSleepers(1)
        clock.advance(by: .milliseconds(999))
        #expect(fake.connects.value == 1)
        clock.advance(by: .milliseconds(1))
        await fake.connects.wait(for: 2)
        await clock.waitForSleepers(1)
        clock.advance(by: .milliseconds(1_999))
        #expect(fake.connects.value == 2)
        clock.advance(by: .milliseconds(1))
        await waitForState(of: manager) { $0.isConnected }
        #expect(fake.connects.value == 3)
    }

    @Test func showsTheTVAsleepWhenTheAttemptsRunOut() async throws {
        let (manager, fake) = try await harness.connected(configuration: .testing(attempts: 3))
        await fake.script(Array(repeating: .fail(.unreachable), count: 3))
        await fake.simulateDrop()
        for expected in 2...4 {
            await clock.waitForSleepers(1)
            clock.advance(by: .seconds(10))
            await fake.connects.wait(for: expected)
        }
        await waitForState(of: manager) { $0.connection == .asleep }
        await #expect(throws: TVError.unreachable) {
            try await manager.send(.key(.select, .tap))
        }
    }

    @Test func aPermanentErrorStopsReconnecting() async throws {
        let (manager, fake) = try await harness.connected()
        await fake.script([.fail(.unauthorized)])
        await fake.simulateDrop()
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(1))
        await waitForState(of: manager) { $0.connection == .failed(.unauthorized) }
        #expect(fake.connects.value == 2)
        #expect(clock.sleeperCount == 0)
    }

    @Test func aFailedControllerIsNotRetried() async throws {
        let (manager, fake) = try await harness.connected()
        await fake.simulateDrop(.failed(.unauthorized))
        await waitForState(of: manager) { $0.connection == .failed(.unauthorized) }
        #expect(fake.connects.value == 1)
        #expect(clock.sleeperCount == 0)
    }

    @Test func lateUpdatesAreNotMistakenForADrop() async throws {
        let device = TVDevice.sample()
        let fake = FakeTVController(device: device)
        await fake.setNoise([
            ControllerState(connection: .disconnected),
            ControllerState(connection: .failed(.timedOut)),
        ])
        harness.factory.register(fake)
        let manager = harness.makeManager()
        try await manager.connect(to: device)
        // Updates arrive in order, so once the marker shows, the noise has been seen.
        var marker = ControllerState.connectedFake
        marker.volume = VolumeState(level: 42)
        await fake.publishState(marker)
        await waitForState(of: manager) { $0.controller.volume?.level == 42 }
        #expect(manager.state.isConnected)
        #expect(fake.connects.value == 1)
        #expect(clock.sleeperCount == 0)
    }

    @Test func commandsWaitForAReconnect() async throws {
        let (manager, fake) = try await harness.connected()
        await fake.simulateDrop()
        await waitForState(of: manager) { $0.connection == .reconnecting(attempt: 1) }
        let sending: Task<Void, any Error> = Task {
            try await manager.send(.key(.select, .tap))
        }
        // The backoff (1 s) and the command's grace period (2 s).
        await clock.waitForSleepers(2)
        clock.advance(by: .seconds(1))
        try await sending.value
        #expect(await fake.performed == [.key(.select, .tap)])
    }

    @Test func commandsGiveUpAfterTheGracePeriod() async throws {
        let (manager, fake) = try await harness.connected(configuration: .testing(initialBackoff: .seconds(5)))
        await fake.simulateDrop()
        await waitForState(of: manager) { $0.connection == .reconnecting(attempt: 1) }
        let sending: Task<Void, any Error> = Task {
            try await manager.send(.key(.select, .tap))
        }
        await clock.waitForSleepers(2)
        clock.advance(by: .seconds(2))
        await #expect(throws: TVError.timedOut) {
            try await sending.value
        }
        clock.advance(by: .seconds(3))
        await waitForState(of: manager) { $0.isConnected }
        #expect(await fake.performed.isEmpty)
    }

    @Test func tryAgainConnectsAtOnce() async throws {
        let (manager, fake) = try await harness.asleep(.sample(), then: [.succeed])
        try await manager.reconnect()
        #expect(manager.state.isConnected)
        #expect(fake.connects.value == 2)
    }
}
