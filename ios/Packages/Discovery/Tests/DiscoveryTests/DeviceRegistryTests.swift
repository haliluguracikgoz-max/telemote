import Foundation
import RemoteCore
import Testing

@testable import Discovery

@Suite("Merging results")
struct DeviceRegistryTests {
    private static let now = Date(timeIntervalSince1970: 1_800_000_000)

    private static func roku(
        host: String = "192.168.1.134",
        ids: Set<String> = [],
        mac: String? = nil,
        name: RankedName? = nil,
        source: DiscoverySource = .unicastProbe
    ) -> DeviceCandidate {
        DeviceCandidate(
            tvProtocol: .rokuECP,
            host: host,
            name: name,
            macAddress: mac.flatMap { MACAddress($0) },
            hardwareIDs: ids,
            capabilities: [.dpad],
            source: source
        )
    }

    /// A Roku's SSDP answer (Wake-on-LAN MAC) and its device-info (Wi-Fi and Ethernet MACs) share
    /// the serial number.
    @Test func mergesBySharedHardwareIDEvenWithDifferentMACs() {
        var registry = DeviceRegistry(knownDevices: [])
        let first = Self.roku(ids: ["serial:x1", "mac:02:1a:2b:3c:4d:5e"], mac: "02:1a:2b:3c:4d:5e", source: .ssdp)
        registry.add(first, at: Self.now)
        registry.add(Self.roku(ids: ["serial:x1", "uuid:abc"], mac: "02:1a:2b:3c:4d:5f"), at: Self.now)
        #expect(registry.results.count == 1)
        let result = registry.results.first
        #expect(result?.sources == [.ssdp, .unicastProbe])
        #expect(result?.device.hardwareIDs == ["serial:x1", "mac:02:1a:2b:3c:4d:5e", "uuid:abc"])
        #expect(result?.device.macAddress == MACAddress("02:1a:2b:3c:4d:5e"))
    }

    @Test func differentMACAddressesStayApart() {
        var registry = DeviceRegistry(knownDevices: [])
        registry.add(Self.roku(mac: "02:00:00:00:00:01"), at: Self.now)
        registry.add(Self.roku(mac: "02:00:00:00:00:02"), at: Self.now)
        #expect(registry.results.count == 2)
    }

    @Test func theSameAddressMergesWhenAMACAddressIsUnknown() {
        var registry = DeviceRegistry(knownDevices: [])
        registry.add(Self.roku(mac: "02:00:00:00:00:01"), at: Self.now)
        registry.add(Self.roku(), at: Self.now)
        #expect(registry.results.count == 1)
        #expect(registry.hasEntry(of: .rokuECP, at: "192.168.1.134"))
        #expect(!registry.hasEntry(of: .rokuECP, at: "192.168.1.135"))
        #expect(!registry.hasEntry(of: .samsungTizen, at: "192.168.1.134"))
    }

    @Test func protocolsNeverMerge() {
        var registry = DeviceRegistry(knownDevices: [])
        registry.add(Self.roku(), at: Self.now)
        let androidTV = CandidateFactory.androidTV(
            host: "192.168.1.134",
            name: nil,
            bluetoothMAC: nil,
            source: .bonjour
        )
        registry.add(androidTV, at: Self.now)
        #expect(registry.results.map(\.device.tvProtocol) == [.rokuECP, .androidTVRemote])
    }

    @Test func followsATVToItsNewAddress() throws {
        var registry = DeviceRegistry(knownDevices: [])
        registry.add(Self.roku(mac: "02:00:00:00:00:01"), at: Self.now)
        let id = try #require(registry.results.first?.id)
        registry.add(Self.roku(host: "192.168.1.200", mac: "02:00:00:00:00:01"), at: Self.now)
        #expect(registry.results.count == 1)
        #expect(registry.results.first?.id == id)
        #expect(registry.results.first?.device.host == "192.168.1.200")
    }

    @Test func aKnownTVKeepsItsIdentityAndSettings() throws {
        let known = TVDevice(
            id: DeviceID(rawValue: "saved-roku"),
            tvProtocol: .rokuECP,
            name: "Old name",
            customName: "Salon",
            host: "192.168.1.134",
            room: "Living room",
            capabilities: [.dpad, .volume],
            hardwareIDs: ["serial:x1"]
        )
        var registry = DeviceRegistry(knownDevices: [known])
        let found = Self.roku(host: "192.168.1.77", ids: ["serial:x1"], name: RankedName("New name", rank: .deviceAPI))
        registry.add(found, at: Self.now)
        let result = try #require(registry.results.first)
        #expect(result.id == known.id)
        #expect(result.isKnown)
        #expect(result.sources == [.unicastProbe, .knownDevice])
        #expect(result.device.customName == "Salon")
        #expect(result.device.room == "Living room")
        #expect(result.device.capabilities == [.dpad, .volume])
        #expect(result.device.name == "New name")
        #expect(result.device.host == "192.168.1.77")
        #expect(result.device.lastSeen == Self.now)

        var unnamed = DeviceRegistry(knownDevices: [known])
        unnamed.add(Self.roku(), at: Self.now)
        #expect(unnamed.results.first?.device.name == "Old name")
    }

    @Test func higherRankedNamesWin() {
        var registry = DeviceRegistry(knownDevices: [])
        let steps: [(name: RankedName?, expected: String)] = [
            (RankedName("Model X", rank: .model), "Model X"),
            (RankedName("Announced", rank: .announced), "Announced"),
            (RankedName("Model Y", rank: .model), "Announced"),
            (RankedName("From the TV", rank: .deviceAPI), "From the TV"),
            (RankedName("Announced again", rank: .announced), "From the TV"),
            (nil, "From the TV"),
        ]
        for step in steps {
            registry.add(Self.roku(name: step.name), at: Self.now)
            #expect(registry.results.first?.device.name == step.expected)
        }
    }

    @Test func hintsApplyToEveryEntryAtTheirAddress() throws {
        var registry = DeviceRegistry(knownDevices: [])
        let hint = HostHint(
            name: RankedName("Den TV", rank: .announced),
            manufacturer: "Roku",
            hardwareIDs: ["uuid:abc"]
        )
        registry.addHint(hint, for: "192.168.1.134")
        registry.add(Self.roku(), at: Self.now)
        let device = try #require(registry.results.first?.device)
        #expect(device.name == "Den TV")
        #expect(device.manufacturer == "Roku")
        #expect(device.hardwareIDs.contains("uuid:abc"))

        registry.addHint(HostHint(model: "Ultra"), for: "192.168.1.134")
        registry.addHint(HostHint(name: RankedName("Lower", rank: .model)), for: "192.168.1.134")
        #expect(registry.results.first?.device.model == "Ultra")
        #expect(registry.results.first?.device.name == "Den TV")
        registry.addHint(HostHint(name: RankedName("Elsewhere", rank: .deviceAPI)), for: "192.168.1.135")
        #expect(registry.results.first?.device.name == "Den TV")
    }

    @Test func theLatestKnownSupportWins() {
        var registry = DeviceRegistry(knownDevices: [])
        var disabled = Self.roku()
        disabled.support = .needsSettingChange(.rokuMobileControl)
        registry.add(disabled, at: Self.now)
        #expect(registry.results.first?.support == .needsSettingChange(.rokuMobileControl))
        registry.add(Self.roku(), at: Self.now)
        #expect(registry.results.first?.support == .needsSettingChange(.rokuMobileControl))
        var enabled = Self.roku()
        enabled.support = .supported
        registry.add(enabled, at: Self.now)
        #expect(registry.results.first?.support == .supported)

        var fresh = DeviceRegistry(knownDevices: [])
        fresh.add(Self.roku(), at: Self.now)
        #expect(fresh.results.first?.support == .supported)
    }

    @Test func onlySupportedTVsAreDevices() {
        let unsupported = DiscoveryResult(
            device: TVDevice(tvProtocol: .samsungTizen, name: "Old", host: "192.168.1.20"),
            sources: [.unicastProbe],
            support: .unsupported(.encryptedPairing),
            isKnown: false
        )
        let supported = DiscoveryResult(
            device: TVDevice(tvProtocol: .rokuECP, name: "Den", host: "192.168.1.134"),
            sources: [.ssdp],
            support: .supported,
            isKnown: false
        )
        let snapshot = DiscoverySnapshot(results: [unsupported, supported])
        #expect(snapshot.devices.map(\.name) == ["Den"])
        #expect(snapshot.access == .undetermined)
        #expect(snapshot.isSearching)
    }
}
