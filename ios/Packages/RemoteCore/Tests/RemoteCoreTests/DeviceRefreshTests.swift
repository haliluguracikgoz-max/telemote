import Foundation
import Testing

@testable import RemoteCore

@Suite("Device repository: what TVs report", .timeLimit(.minutes(1)))
struct DeviceRefreshTests {
    private let mac = MACAddress("AA:BB:CC:DD:EE:08")

    @Test func aReportUpdatesOnlyTheTVsOwnFacts() async throws {
        var bedroom = TVDevice.sample(name: "Bedroom", host: "192.168.1.21")
        bedroom.customName = "Kids"
        bedroom.room = "Upstairs"
        bedroom.port = 8_060
        bedroom.hardwareIDs = ["serial:a"]
        let kitchen = TVDevice.sample(name: "Kitchen", host: "192.168.1.22")
        let repository = DeviceRepository.inMemory(
            store: InMemoryDeviceStore(SavedDevices(devices: [bedroom, kitchen], lastUsedID: kitchen.id))
        )

        var reported = bedroom
        reported.name = "Roku Ultra"
        reported.manufacturer = "Roku"
        reported.model = "4850X"
        reported.macAddress = mac
        reported.capabilities = [.dpad, .volume]
        reported.supportedKeys = [.up, .select]
        reported.hardwareIDs = ["uuid:roku:ecp:X1"]
        reported.customName = "Stale"
        reported.room = nil
        reported.host = "10.0.0.9"
        reported.port = 9_999

        let result = try await repository.refresh(reported)
        let saved = try #require(result)
        #expect(saved.name == "Roku Ultra")
        #expect(saved.manufacturer == "Roku")
        #expect(saved.model == "4850X")
        #expect(saved.macAddress == mac)
        #expect(saved.capabilities == [.dpad, .volume])
        #expect(saved.supportedKeys == [.up, .select])
        #expect(saved.hardwareIDs == ["serial:a", "uuid:roku:ecp:X1"])
        #expect(saved.customName == "Kids")
        #expect(saved.room == "Upstairs")
        #expect(saved.host == "192.168.1.21")
        #expect(saved.port == 8_060)
        #expect(repository.saved.devices.map(\.id) == [bedroom.id, kitchen.id])
        #expect(repository.saved.lastUsedID == kitchen.id)
    }

    @Test func aTVThatIsNotSavedIsNotAdded() async throws {
        let repository = DeviceRepository.inMemory()
        let result = try await repository.refresh(.sample())
        #expect(result == nil)
        #expect(repository.saved.devices.isEmpty)
    }

    @Test func aReportThatChangesNothingWritesNothing() async throws {
        let device = TVDevice.sample(mac: mac)
        let store = FlakyDeviceStore()
        let repository = DeviceRepository.inMemory(store: store)
        _ = try await repository.save(device)
        await store.setFailsSaves(true)
        // A write would fail now.
        let result = try await repository.refresh(device)
        #expect(result == device)
    }

    @Test func reportedTextIsCleanedAndBounded() {
        var known = TVDevice.sample()
        known.hardwareIDs = Set((0..<30).map { "serial:\($0)" })
        known.supportedKeys = [.up]
        var reported = known
        reported.supportedKeys = []
        reported.name = "  Living\u{0007}Room  "
        reported.model = String(repeating: "M", count: 200)
        reported.manufacturer = "   "
        reported.hardwareIDs = ["uuid:" + String(repeating: "x", count: 200), "uuid:a", "uuid:b", "uuid:c"]

        let result = DeviceMatching.refreshed(known, with: reported)
        #expect(result.name == "Living Room")
        #expect(result.model?.count == DeviceRepository.maximumNameLength)
        #expect(result.manufacturer == known.manufacturer)
        #expect(result.supportedKeys == [.up])
        #expect(result.hardwareIDs.count == DeviceMatching.maximumHardwareIDs)
        #expect(result.hardwareIDs.isSuperset(of: known.hardwareIDs))
        #expect(result.hardwareIDs.contains("uuid:a"))
        #expect(result.hardwareIDs.contains("uuid:b"))
        #expect(!result.hardwareIDs.contains("uuid:c"))
    }

    @Test func anEditKeepsWhatTheTVReported() {
        var known = TVDevice.sample(mac: mac)
        known.model = "4850X"
        known.capabilities = [.dpad]
        known.supportedKeys = [.up]
        known.hardwareIDs = ["uuid:roku:ecp:X1"]
        var edit = known
        edit.customName = "Den"
        edit.macAddress = nil
        edit.model = nil
        edit.capabilities = []
        edit.supportedKeys = []
        edit.hardwareIDs = []

        let result = DeviceMatching.filling(edit, from: known)
        #expect(result.customName == "Den")
        #expect(result.macAddress == mac)
        #expect(result.model == "4850X")
        #expect(result.capabilities == [.dpad])
        #expect(result.supportedKeys == [.up])
        #expect(result.hardwareIDs == ["uuid:roku:ecp:X1"])
    }

    // MARK: - Supported keys

    @Test func reportedKeysAreSavedButNeverEmptied() async throws {
        let device = TVDevice.sample()
        let store = FlakyDeviceStore()
        let repository = DeviceRepository.inMemory(store: store)
        _ = try await repository.save(device)
        let saved = try await repository.saveSupportedKeys([.up, .select], for: device.id)
        #expect(saved?.supportedKeys == [.up, .select])
        #expect(repository.saved.device(device.id)?.supportedKeys == [.up, .select])

        await store.setFailsSaves(true)
        // A write would fail now: an empty set and the same keys write nothing.
        let afterEmpty = try await repository.saveSupportedKeys([], for: device.id)
        #expect(afterEmpty?.supportedKeys == [.up, .select])
        let afterSame = try await repository.saveSupportedKeys([.select, .up], for: device.id)
        #expect(afterSame?.supportedKeys == [.up, .select])
    }

    @Test func keysForATVThatIsNotSavedAreNotAdded() async throws {
        let repository = DeviceRepository.inMemory()
        let result = try await repository.saveSupportedKeys([.up], for: TVDevice.sample().id)
        #expect(result == nil)
        #expect(repository.saved.devices.isEmpty)
    }

    @Test func savingADiscoveredCopyKeepsTheKeys() async throws {
        var device = TVDevice.sample()
        device.supportedKeys = [.up, .select]
        let repository = DeviceRepository.inMemory()
        _ = try await repository.save(device)
        var discovered = device
        discovered.supportedKeys = []
        discovered.name = "Living Room TV"
        let saved = try await repository.save(discovered)
        #expect(saved.supportedKeys == [.up, .select])
        #expect(saved.name == "Living Room TV")
    }
}
