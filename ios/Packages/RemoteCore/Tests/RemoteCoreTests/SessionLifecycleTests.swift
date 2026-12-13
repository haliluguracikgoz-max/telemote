import Foundation
import RemoteCoreTesting
import Testing

@testable import RemoteCore

@Suite("Session: background, wake and power", .timeLimit(.minutes(1)))
struct SessionLifecycleTests {
    let harness = SessionHarness()

    private var clock: ManualClock { harness.clock }

    private var waker: FakeWaker { harness.waker }

    private static let mac = MACAddress("02:00:00:00:00:01")

    @Test func closesInTheBackgroundAndReconnectsOnForeground() async throws {
        let (manager, fake) = try await harness.connected()
        await manager.enterBackground()
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(299))
        #expect(manager.state.isConnected)
        clock.advance(by: .seconds(1))
        let closed = await waitForState(of: manager) { $0.connection == .disconnected }
        #expect(closed.controller.capabilities == ControllerState.connectedFake.capabilities)
        await fake.disconnects.wait(for: 1)
        await manager.enterForeground()
        await waitForState(of: manager) { $0.isConnected }
        #expect(fake.connects.value == 2)
        // No backoff before the first attempt.
        #expect(clock.now.offset == .seconds(300))
    }

    @Test func aShortTripToTheBackgroundKeepsTheConnection() async throws {
        let (manager, fake) = try await harness.connected()
        await manager.enterBackground()
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(100))
        await manager.enterForeground()
        #expect(clock.sleeperCount == 0)
        clock.advance(by: .seconds(600))
        #expect(manager.state.isConnected)
        #expect(fake.connects.value == 1)
    }

    @Test func aLongSuspensionStartsOver() async throws {
        // iOS suspended the app, so the background timer may not have run.
        let (manager, fake) = try await harness.connected()
        await manager.enterBackground()
        clock.advance(by: .seconds(400))
        await manager.enterForeground()
        await fake.connects.wait(for: 2)
        await waitForState(of: manager) { $0.isConnected }
        #expect(fake.disconnects.value >= 1)
        #expect(fake.connects.value == 2)
    }

    @Test func aDropInTheBackgroundWaitsForTheForeground() async throws {
        let (manager, fake) = try await harness.connected()
        await manager.enterBackground()
        await fake.simulateDrop()
        await waitForState(of: manager) { $0.connection == .disconnected }
        #expect(fake.connects.value == 1)
        await manager.enterForeground()
        await waitForState(of: manager) { $0.isConnected }
        #expect(fake.connects.value == 2)
    }

    @Test func wakesASleepingTVAndRetries() async throws {
        let (manager, fake) = try await harness.asleep(.sample(mac: Self.mac), then: [.fail(.unreachable), .succeed])
        let waking: Task<Void, any Error> = Task { try await manager.wake() }
        await waker.wakes.wait(for: 1)
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(2))
        // The first attempt fails, so the wake signal goes out again.
        await waker.wakes.wait(for: 2)
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(2))
        try await waking.value
        #expect(manager.state.isConnected)
        #expect(fake.connects.value == 3)
    }

    @Test func wakingGivesUpAfterTheRetryWindow() async throws {
        let (manager, fake) = try await harness.asleep(
            .sample(mac: Self.mac),
            then: Array(repeating: .fail(.unreachable), count: 3),
            configuration: .testing(attempts: 1, wakeRetryWindow: .seconds(6))
        )
        let waking: Task<Void, any Error> = Task { try await manager.wake() }
        for expected in 2...4 {
            await clock.waitForSleepers(1)
            clock.advance(by: .seconds(2))
            await fake.connects.wait(for: expected)
        }
        await #expect(throws: TVError.unreachable) {
            try await waking.value
        }
        #expect(manager.state.connection == .asleep)
        #expect(waker.wakes.value == 4)
    }

    @Test func wakingNeedsAMACAddress() async throws {
        let (manager, _) = try await harness.asleep(.sample(), then: [])
        await #expect(throws: TVError.unsupported) {
            try await manager.wake()
        }
        #expect(waker.wakes.value == 0)
    }

    @Test func powerOnWakesASleepingTV() async throws {
        let (manager, _) = try await harness.asleep(.sample(mac: Self.mac), then: [.succeed])
        let powering: Task<Void, any Error> = Task { try await manager.send(.powerOn) }
        await waker.wakes.wait(for: 1)
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(2))
        try await powering.value
        #expect(manager.state.isConnected)
    }

    @Test func powerOnWithoutWakeOnLANTriesAgain() async throws {
        let (manager, fake) = try await harness.asleep(.sample(), then: [.succeed])
        try await manager.keyDown(.powerOn)
        try await manager.keyUp(.powerOn)
        #expect(manager.state.isConnected)
        #expect(waker.wakes.value == 0)
        #expect(await fake.performed.isEmpty)
    }

    @Test func switchingTheTVOffShowsItAsleep() async throws {
        let (manager, fake) = try await harness.connected()
        try await manager.send(.powerOff)
        #expect(await fake.performed == [.powerOff])
        await fake.simulateDrop()
        await waitForState(of: manager) { $0.connection == .asleep }
        #expect(fake.connects.value == 1)
        #expect(clock.sleeperCount == 0)
    }

    @Test func thePowerKeyGoesToAConnectedTV() async throws {
        let (manager, fake) = try await harness.connected()
        try await manager.keyDown(.power)
        try await manager.keyUp(.power)
        #expect(await fake.performed == [.key(.power, .tap)])
    }

    @Test func wakesOnConnectWhenAllowed() async throws {
        let device = TVDevice.sample(mac: Self.mac)
        harness.factory.register(FakeTVController(device: device, steps: [.fail(.unreachable), .succeed]))
        let manager = harness.makeManager(.testing(attempts: 1, wakesOnConnect: true))
        let connecting: Task<Void, any Error> = Task { try await manager.connect(to: device) }
        await waker.wakes.wait(for: 1)
        await clock.waitForSleepers(1)
        clock.advance(by: .seconds(2))
        try await connecting.value
        #expect(manager.state.isConnected)
    }
}
