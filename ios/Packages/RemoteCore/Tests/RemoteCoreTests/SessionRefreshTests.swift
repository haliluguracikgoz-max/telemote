import Foundation
import RemoteCoreTesting
import Testing

@testable import RemoteCore

@Suite("Session: saving what the TV reports", .timeLimit(.minutes(1)))
struct SessionRefreshTests {
    let harness = SessionHarness()
    private let mac = MACAddress("AA:BB:CC:DD:EE:07")

    /// `device` as the TV describes itself once connected; the adapter's copy lacks the user's
    /// name and room.
    private func report(of device: TVDevice) -> TVDevice {
        var reported = device
        reported.name = "Roku Ultra"
        reported.manufacturer = "Roku"
        reported.model = "4850X"
        reported.macAddress = mac
        reported.customName = nil
        reported.room = nil
        reported.hardwareIDs.insert("uuid:roku:ecp:X1")
        return reported
    }

    /// A registered fake TV for `device` that reports `report(of: device)`.
    private func reportingTV(_ device: TVDevice) async -> FakeTVController {
        let fake = FakeTVController(device: device)
        await fake.setRefreshedDevice(report(of: device))
        harness.factory.register(fake)
        return fake
    }

    /// The saved copy of a TV once `condition` holds for it.
    private func saved(
        _ id: DeviceID,
        in repository: DeviceRepository,
        where condition: (TVDevice) -> Bool
    ) async -> TVDevice? {
        for await devices in repository.updates() {
            if let device = devices.device(id), condition(device) {
                return device
            }
        }
        return nil
    }

    @Test func theReportReachesTheSessionAndTheSavedTV() async throws {
        var device = TVDevice.sample()
        device.customName = "Den"
        device.room = "Basement"
        let repository = DeviceRepository.inMemory(store: InMemoryDeviceStore(SavedDevices(devices: [device])))
        _ = await reportingTV(device)
        let manager = harness.makeManager(devices: repository)
        try await manager.connect(to: device)

        let shown = try #require(manager.state.device)
        #expect(shown.macAddress == mac)
        #expect(shown.model == "4850X")
        #expect(shown.name == "Roku Ultra")
        #expect(shown.displayName == "Den")
        #expect(shown.room == "Basement")

        let stored = await saved(device.id, in: repository) { $0.macAddress == mac }
        let tv = try #require(stored)
        #expect(tv.displayName == "Den")
        #expect(tv.room == "Basement")
        #expect(tv.host == device.host)
        #expect(tv.hardwareIDs.contains("uuid:roku:ecp:X1"))
    }

    @Test func wakeUsesAMACAddressTheTVReported() async throws {
        let device = TVDevice.sample()
        let fake = await reportingTV(device)
        let manager = harness.makeManager(.testing(attempts: 1))
        try await manager.connect(to: device)
        await fake.script([.fail(.unreachable), .succeed])
        await fake.simulateDrop()
        await harness.clock.waitForSleepers(1)
        harness.clock.advance(by: .seconds(1))
        await waitForState(of: manager) { $0.connection == .asleep }

        let waking: Task<Void, any Error> = Task { try await manager.wake() }
        await harness.waker.wakes.wait(for: 1)
        await harness.clock.waitForSleepers(1)
        harness.clock.advance(by: .seconds(2))
        try await waking.value
        #expect(manager.state.isConnected)
        #expect(harness.waker.woken.first?.macAddress == mac)
    }

    @Test func adoptionShowsTheSavedTVAndSavesTheReport() async throws {
        let device = TVDevice.sample()
        var entry = device
        entry.customName = "Den"
        entry.room = "Basement"
        let repository = DeviceRepository.inMemory(store: InMemoryDeviceStore(SavedDevices(devices: [entry])))
        try await repository.load()
        let fake = FakeTVController(device: device)
        await fake.setRefreshedDevice(report(of: device))
        try await fake.connect(pairing: FakePairing())
        let manager = harness.makeManager(devices: repository)
        try await manager.adopt(fake)

        let shown = try #require(manager.state.device)
        #expect(shown.displayName == "Den")
        #expect(shown.room == "Basement")
        #expect(shown.macAddress == mac)
        let stored = await saved(device.id, in: repository) { $0.macAddress == mac }
        #expect(stored?.model == "4850X")
        #expect(stored?.displayName == "Den")
    }

    @Test func anAdoptedTVThatIsNotSavedShowsTheControllersDevice() async throws {
        let device = TVDevice.sample()
        let fake = FakeTVController(device: device)
        try await fake.connect(pairing: FakePairing())
        let manager = harness.makeManager(devices: DeviceRepository.inMemory())
        try await manager.adopt(fake)
        #expect(manager.state.device == device.withFakeKeys())
    }

    @Test func anEditKeepsTheMACAddressTheTVReported() async throws {
        let device = TVDevice.sample()
        _ = await reportingTV(device)
        let manager = harness.makeManager()
        try await manager.connect(to: device)
        var edited = device
        edited.customName = "Den"
        await manager.update(edited)
        #expect(manager.state.device?.displayName == "Den")
        #expect(manager.state.device?.macAddress == mac)
    }

    @Test func withoutADescriptionOnlyTheKeysAreRecorded() async throws {
        var device = TVDevice.sample()
        device.customName = "Den"
        let (manager, _) = try await harness.connected(device)
        #expect(manager.state.device == device.withFakeKeys())
    }

    @Test func aReportAboutAnotherTVIsIgnored() async throws {
        let device = TVDevice.sample()
        let fake = FakeTVController(device: device)
        await fake.setRefreshedDevice(report(of: .sample(name: "Other", host: "192.168.1.99")))
        harness.factory.register(fake)
        let manager = harness.makeManager()
        try await manager.connect(to: device)
        #expect(manager.state.device == device.withFakeKeys())
    }

    // MARK: - Supported keys

    @Test func theKeysOfAConnectedTVAreSaved() async throws {
        let device = TVDevice.sample()
        let repository = DeviceRepository.inMemory(store: InMemoryDeviceStore(SavedDevices(devices: [device])))
        harness.factory.register(FakeTVController(device: device))
        let manager = harness.makeManager(devices: repository)
        try await manager.connect(to: device)

        let keys = ControllerState.connectedFake.supportedKeys
        #expect(manager.state.device?.supportedKeys == keys)
        let stored = await saved(device.id, in: repository) { $0.supportedKeys == keys }
        #expect(stored?.displayName == device.displayName)
    }

    @Test func noReportedKeysKeepTheSavedOnes() async throws {
        var device = TVDevice.sample()
        device.supportedKeys = [.up, .down, .select]
        let fake = FakeTVController(device: device, connectedState: ControllerState(connection: .connected))
        harness.factory.register(fake)
        let manager = harness.makeManager()
        try await manager.connect(to: device)
        #expect(manager.state.controller.supportedKeys.isEmpty)
        #expect(manager.state.device?.supportedKeys == [.up, .down, .select])
    }

    @Test func theSavedKeysShowBeforeTheTVConnects() async throws {
        var device = TVDevice.sample()
        device.supportedKeys = [.up, .down, .select]
        let fake = FakeTVController(device: device, steps: [.hang])
        harness.factory.register(fake)
        let manager = harness.makeManager()
        let connecting: Task<Void, any Error> = Task { [device] in try await manager.connect(to: device) }
        await fake.connects.wait(for: 1)
        let state = await waitForState(of: manager) { $0.device?.id == device.id }
        #expect(!state.isConnected)
        #expect(state.controller.supportedKeys.isEmpty)
        #expect(state.device?.supportedKeys == [.up, .down, .select])
        connecting.cancel()
        _ = try? await connecting.value
    }
}
