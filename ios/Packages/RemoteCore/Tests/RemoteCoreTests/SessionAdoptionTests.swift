import Foundation
import RemoteCoreTesting
import Testing

@testable import RemoteCore

@Suite("Session: adopting a paired controller", .timeLimit(.minutes(1)))
struct SessionAdoptionTests {
    let harness = SessionHarness()

    /// A controller that a pairing flow connected.
    private func paired(_ device: TVDevice = .sample()) async throws -> FakeTVController {
        let fake = FakeTVController(device: device)
        try await fake.connect(pairing: FakePairing())
        return fake
    }

    @Test func aPairingControllerComesFromTheFactoryUnconnected() async throws {
        let device = TVDevice.sample()
        let fake = FakeTVController(device: device)
        harness.factory.register(fake)
        let manager = harness.makeManager()
        let controller = try await manager.makePairingController(for: device)
        #expect(controller === fake)
        #expect(fake.connects.value == 0)
        #expect(manager.state == .idle)
    }

    @Test func adoptsTheConnectionWithoutConnectingAgain() async throws {
        let device = TVDevice.sample()
        let fake = try await paired(device)
        let manager = harness.makeManager()
        try await manager.adopt(fake)
        let state = manager.state
        #expect(state.device == device.withFakeKeys())
        #expect(state.isConnected)
        #expect(state.controller.capabilities == ControllerState.connectedFake.capabilities)
        #expect(fake.connects.value == 1)
        #expect(await fake.pairingFlags == [true])
        try await manager.send(.key(.select, .tap))
        #expect(await fake.performed == [.key(.select, .tap)])
    }

    @Test func adoptingTheActiveControllerAgainKeepsTheConnection() async throws {
        let fake = try await paired()
        let manager = harness.makeManager()
        try await manager.adopt(fake)
        try await manager.adopt(fake)
        #expect(manager.state.isConnected)
        #expect(fake.connects.value == 1)
        #expect(fake.disconnects.value == 0)
    }

    @Test func adoptingClosesThePreviousSession() async throws {
        let first = TVDevice.sample(name: "Bedroom", host: "192.168.1.21")
        let second = TVDevice.sample(name: "Kitchen", host: "192.168.1.22")
        let (manager, oldTV) = try await harness.connected(first)
        let newTV = try await paired(second)
        try await manager.adopt(newTV)
        #expect(manager.state.device == second.withFakeKeys())
        #expect(manager.state.isConnected)
        #expect(oldTV.disconnects.value >= 1)
        try await manager.send(.key(.select, .tap))
        #expect(await newTV.performed == [.key(.select, .tap)])
        #expect(await oldTV.performed.isEmpty)
    }

    @Test func aKillSwitchBlocksPairingAndAdoptionUntilLifted() async throws {
        let device = TVDevice.sample()
        harness.killSwitches.disabled.set([device.tvProtocol])
        let manager = harness.makeManager()
        await #expect(throws: TVError.disabledRemotely) {
            _ = try await manager.makePairingController(for: device)
        }

        let fake = try await paired(device)
        await #expect(throws: TVError.disabledRemotely) {
            try await manager.adopt(fake)
        }
        #expect(manager.state.connection == .failed(.disabledRemotely))
        #expect(fake.disconnects.value >= 1)
        #expect(await fake.state.connection == .disconnected)

        harness.killSwitches.disabled.set([])
        await manager.killSwitchesDidChange()
        await waitForState(of: manager) { $0.isConnected }
        #expect(await fake.pairingFlags == [true, false])
    }

    @Test func aDropAfterAdoptionReconnectsWithoutPairing() async throws {
        let fake = try await paired()
        let manager = harness.makeManager()
        try await manager.adopt(fake)
        await fake.simulateDrop()
        await harness.clock.waitForSleepers(1)
        harness.clock.advance(by: .seconds(1))
        await waitForState(of: manager) { $0.isConnected }
        #expect(fake.connects.value == 2)
        #expect(await fake.pairingFlags == [true, false])
    }

    @Test func aControllerThatLostItsConnectionIsConnectedAgain() async throws {
        let fake = try await paired()
        await fake.simulateDrop()
        let manager = harness.makeManager()
        try await manager.adopt(fake)
        #expect(manager.state.isConnected)
        #expect(fake.connects.value == 2)
        #expect(await fake.pairingFlags == [true, false])
    }

    @Test func aControllerThatCannotReconnectFailsTheAdoption() async throws {
        let fake = try await paired()
        await fake.simulateDrop()
        await fake.script([.fail(.pairingRequired)])
        let manager = harness.makeManager()
        await #expect(throws: TVError.pairingRequired) {
            try await manager.adopt(fake)
        }
        #expect(manager.state.connection == .failed(.pairingRequired))
    }

    @Test func anAdoptedTVThatStopsAnsweringIsNotWoken() async throws {
        let fake = try await paired(.sample(mac: MACAddress("AA:BB:CC:DD:EE:01")))
        await fake.simulateDrop()
        await fake.script([.fail(.unreachable)])
        let manager = harness.makeManager(.testing(attempts: 1, wakesOnConnect: true))
        await #expect(throws: TVError.unreachable) {
            try await manager.adopt(fake)
        }
        #expect(manager.state.connection == .asleep)
        #expect(harness.waker.wakes.value == 0)
    }
}
