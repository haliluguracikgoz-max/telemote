import Foundation
import RemoteCore
import Testing
import TransportTesting

@testable import Discovery

@Suite("Bonjour")
struct BonjourTests {
    @Test func readsTXTRecordsFromTheWireFormat() throws {
        var wire = Data()
        for entry in ["se=http://192.168.1.20:8001/api/v2/", "FN=Living Room", "flag", "fn=ignored", "=nokey", "v="] {
            wire.append(UInt8(entry.utf8.count))
            wire.append(contentsOf: entry.utf8)
        }
        let record = try #require(TXTRecord(wireFormat: wire))
        #expect(record["se"] == "http://192.168.1.20:8001/api/v2/")
        #expect(record["fn"] == "Living Room")
        #expect(record["FN"] == "Living Room")
        #expect(record["flag"]?.isEmpty == true)
        #expect(record["v"]?.isEmpty == true)
        #expect(record.entries.count == 4)
    }

    @Test func refusesTruncatedOrOversizedTXTRecords() {
        #expect(TXTRecord(wireFormat: Data([5, 0x61, 0x62])) == nil)
        #expect(TXTRecord(wireFormat: Data(repeating: 0, count: 8193)) == nil)
        #expect(TXTRecord(wireFormat: Data())?.entries.isEmpty == true)
        let invalidUTF8 = TXTRecord(wireFormat: Data([4, 0x6B, 0x3D, 0xC3, 0x28]))
        #expect(invalidUTF8?.entries.isEmpty == true)
    }

    @Test func keysAreCaseInsensitive() {
        let record = TXTRecord(["Manufacturer": "Samsung", "model": "Q80"])
        #expect(record["manufacturer"] == "Samsung")
        #expect(record["MODEL"] == "Q80")
        #expect(TXTRecord(["MD": "first", "md": "second"])["md"] == "first")
    }

    /// shared/protocol-fixtures/samsung/discovery.json `bonjour`.
    @Test func classifiesTheSamsungFixtures() throws {
        let entries = try #require(try Fixtures.json(FixtureFiles.samsungDiscovery)["bonjour"]?.arrayValue)
        var checked = 0
        for entry in entries {
            guard let type = entry["serviceType"]?.stringValue, let name = entry["instanceName"]?.stringValue else {
                continue
            }
            let id = entry["id"]?.stringValue ?? "?"
            var txt: [String: String] = [:]
            for (key, value) in entry["txt"]?.objectValue ?? [:] {
                txt[key] = value.stringValue
            }
            let service = BonjourService(name: name, type: type, txt: TXTRecord(txt))
            let clue = BonjourClassifier.clue(for: service)
            let isSamsungCandidate = Self.pointsAtSamsung(clue)
            #expect(isSamsungCandidate == entry["expect"]?["samsungCandidate"]?.boolValue, "\(id)")
            if case .samsung(let uuid, let host) = clue {
                #expect(uuid.map(HardwareID.uuid) == entry["expect"]?["deviceId"]?.stringValue, "\(id)")
                #expect(host == "192.168.1.20", "\(id)")
            }
            checked += 1
        }
        #expect(checked == 3)
    }

    @Test func classifiesAndroidTVAndGoogleCast() throws {
        let android = BonjourService(
            name: "Living Room TV",
            type: "_androidtvremote2._tcp.",
            txt: TXTRecord(["bt": "02:11:22:33:44:55"])
        )
        guard case .androidTV(let name, let bluetooth) = BonjourClassifier.clue(for: android) else {
            Issue.record("expected an Android TV clue")
            return
        }
        #expect(name?.text == "Living Room TV")
        #expect(bluetooth == MACAddress("02:11:22:33:44:55"))

        let cast = BonjourService(
            name: "Cast-abc",
            type: "_googlecast._tcp",
            txt: TXTRecord(["fn": "Bedroom TV", "md": "Example 4K", "id": "0123456789abcdef0123456789abcdef"])
        )
        guard case .receiver(let brands, let hint) = BonjourClassifier.clue(for: cast) else {
            Issue.record("expected a receiver clue")
            return
        }
        #expect(brands == ProbeBrand.everyBrand)
        #expect(hint.name?.text == "Bedroom TV")
        #expect(hint.model == "Example 4K")
        #expect(hint.hardwareIDs == ["uuid:0123456789abcdef0123456789abcdef"])
    }

    @Test func ignoresAppleAirPlayReceiversAndUnknownTypes() {
        let withoutMaker = BonjourService(name: "Den", type: "_airplay._tcp", txt: TXTRecord(["model": "X14,1"]))
        #expect(BonjourClassifier.clue(for: withoutMaker) == nil)
        let apple = BonjourService(
            name: "Kitchen",
            type: "_airplay._tcp",
            txt: TXTRecord(["manufacturer": "Apple Inc."])
        )
        #expect(BonjourClassifier.clue(for: apple) == nil)
        #expect(BonjourClassifier.clue(for: BonjourService(name: "Printer", type: "_ipp._tcp")) == nil)
        let lg = BonjourService(name: "OLED", type: "_airplay._tcp", txt: TXTRecord(["manufacturer": "LG Electronics"]))
        guard case .receiver(let brands, _) = BonjourClassifier.clue(for: lg) else {
            Issue.record("expected a receiver clue")
            return
        }
        #expect(brands == [.lg])
    }

    @Test func samsungInfoHostMustBeAPrivateAddress() {
        #expect(BonjourClassifier.infoHost("http://192.168.1.20:8001/api/v2/") == "192.168.1.20")
        #expect(BonjourClassifier.infoHost("https://10.0.0.5:8002/api/v2/") == "10.0.0.5")
        #expect(BonjourClassifier.infoHost("http://203.0.113.9:8001/api/v2/") == nil)
        #expect(BonjourClassifier.infoHost("http://tv.local:8001/") == nil)
        #expect(BonjourClassifier.infoHost("ftp://192.168.1.20/") == nil)
        #expect(BonjourClassifier.infoHost(nil) == nil)
    }

    @Test func listsTheServiceTypesForInfoPlist() {
        let expected = ["_androidtvremote2._tcp", "_samsungmsf._tcp", "_airplay._tcp", "_googlecast._tcp"]
        #expect(BonjourServiceType.all == expected)
    }

    private static func pointsAtSamsung(_ clue: BonjourClue?) -> Bool {
        switch clue {
        case .samsung:
            return true
        case .receiver(let brands, _):
            return brands == [.samsung]
        case .androidTV, nil:
            return false
        }
    }
}
