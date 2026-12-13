import Foundation
import RemoteCoreTesting
import Testing

@testable import RemoteCore

@Suite("Session: connecting", .timeLimit(.minutes(1)))
struct SessionConnectionTests {
    let harness = SessionHarness()

    @Test func connectsAndPublishesTheState() async throws {
        let device = TVDevice.sample()
        let (manager, fake) = try await harness.connected(device)
        let state = manager.state
        #expect(state.device == device.withFakeKeys())
        #expect(state.isConnected)
        #expect(state.controller.capabilities == ControllerState.connectedFake.capabilities)
        #expect(await fake.pairingFlags == [false])
    }

    @Test func connectingAgainToTheConnectedTVKeepsTheConnection() async throws {
        let device = TVDevice.sample()
        let (manager, fake) = try await harness.connected(device)
        try await manager.connect(to: device)
        #expect(fake.connects.value == 1)
        #expect(manager.state.isConnected)
    }

    @Test func thePairingUIGoesToTheFirstAttemptOnly() async throws {
        let device = TVDevice.sample()
        let fake = FakeTVController(device: device)
        harness.factory.register(fake)
        let manager = harness.makeManager()
        try await manager.connect(to: device, pairing: FakePairing())
        #expect(await fake.pairingFlags == [true])
    }

    @Test func cancelledPairingJustDisconnects() async throws {
        let device = TVDevice.sample()
        harness.factory.register(FakeTVController(device: device, steps: [.fail(.cancelled)]))
        let manager = harness.makeManager()
        await #expect(throws: TVError.cancelled) {
            try await manager.connect(to: device, pairing: FakePairing())
        }
        #expect(manager.state.connection == .disconnected)
    }

    @Test func cancellingConnectStopsTrying() async throws {
        let device = TVDevice.sample()
        let fake = FakeTVController(device: device, steps: [.hang])
        harness.factory.register(fake)
        let manager = harness.makeManager()
        let connecting: Task<Void, any Error> = Task {
            try await manager.connect(to: device, pairing: FakePairing())
        }
        await fake.connects.wait(for: 1)
        connecting.cancel()
        await #expect(throws: TVError.cancelled) {
            try await connecting.value
        }
        await waitForState(of: manager) { $0.connection == .disconnected }
        #expect(fake.connects.value == 1)
    }

    @Test func aKillSwitchBlocksTheConnection() async throws {
        let device = TVDevice.sample()
        let fake = FakeTVController(device: device)
        harness.factory.register(fake)
        harness.killSwitches.disabled.set([device.tvProtocol])
        let manager = harness.makeManager()
        await #expect(throws: TVError.disabledRemotely) {
            try await manager.connect(to: device)
        }
        #expect(manager.state.connection == .failed(.disabledRemotely))
        #expect(fake.connects.value == 0)
    }

    @Test func aKillSwitchClosesALiveSessionUntilLifted() async throws {
        let device = TVDevice.sample()
        let (manager, fake) = try await harness.connected(device)
        harness.killSwitches.disabled.set([device.tvProtocol])
        await manager.killSwitchesDidChange()
        #expect(manager.state.connection == .failed(.disabledRemotely))
        #expect(fake.disconnects.value >= 1)
        await #expect(throws: TVError.disabledRemotely) {
            try await manager.send(.key(.select, .tap))
        }
        harness.killSwitches.disabled.set([])
        await manager.killSwitchesDidChange()
        await waitForState(of: manager) { $0.isConnected }
        #expect(fake.connects.value == 2)
    }

    @Test func switchingTVsClosesTheOldSession() async throws {
        let first = TVDevice.sample(name: "Bedroom", host: "192.168.1.21")
        let second = TVDevice.sample(name: "Kitchen", host: "192.168.1.22")
        let (manager, oldTV) = try await harness.connected(first)
        let newTV = FakeTVController(device: second)
        harness.factory.register(newTV)
        try await manager.connect(to: second)
        #expect(manager.state.device == second.withFakeKeys())
        #expect(manager.state.isConnected)
        #expect(oldTV.disconnects.value >= 1)
        try await manager.send(.key(.select, .tap))
        #expect(await newTV.performed == [.key(.select, .tap)])
        #expect(await oldTV.performed.isEmpty)
    }

    @Test func disconnectEndsTheSession() async throws {
        let (manager, fake) = try await harness.connected()
        await manager.disconnect()
        #expect(manager.state == .idle)
        #expect(fake.disconnects.value >= 1)
        await #expect(throws: TVError.unreachable) {
            try await manager.send(.key(.select, .tap))
        }
    }

    @Test func renamingTheActiveTVUpdatesTheState() async throws {
        var device = TVDevice.sample()
        let (manager, _) = try await harness.connected(device)
        device.customName = "Den"
        await manager.update(device)
        #expect(manager.state.device?.displayName == "Den")
        #expect(manager.state.isConnected)
    }

    @Test func queriesNeedAConnectedTV() async throws {
        let manager = harness.makeManager()
        await #expect(throws: TVError.unreachable) {
            _ = try await manager.apps()
        }
        let (connected, _) = try await harness.connected()
        await #expect(throws: TVError.unsupported) {
            _ = try await connected.inputs()
        }
    }

    @Test func tapsReachTheTVWithinTheLatencyBudget() async throws {
        let (manager, fake) = try await harness.connected()
        let p95 = try await tapLatency95(count: 500) {
            try await manager.send(.key(.select, .tap))
        }
        #expect(p95 < .milliseconds(30))
        #expect(fake.performs.value == 500)
    }
}
