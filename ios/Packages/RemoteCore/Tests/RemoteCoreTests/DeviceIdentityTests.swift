import Foundation
import Testing

@testable import RemoteCore

@Suite("Device identities: hashing, keys and coding")
struct DeviceIdentityTests {
    static let uuid = "uuid:0f2c4e1a-7b3d-4c5e-9f60-1a2b3c4d5e6f"
    static let mac = MACAddress("AA:BB:CC:DD:EE:01")

    // MARK: - SHA-256

    @Test(arguments: [
        ("", "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"),
        ("abc", "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"),
        (
            "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq",
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1"
        ),
    ])
    func sha256MatchesTheNISTVectors(_ text: String, _ hex: String) {
        #expect(PortableSHA256.hexDigest(of: text) == hex)
    }

    @Test(arguments: [
        (55, "9f4390f8d30c2dd92ec9f095b65e2b9ae9b0a925a5258e241c9f1e910f734318"),
        (56, "b35439a4ac6f0948b6d6f9e3c6af0f5f590ce20f1bde7090ef7970686ec6738a"),
        (63, "7d3e74a05d7db15bce4ad9ec0658ea98e3f06eeecf16b4c6fff2da457ddc2f34"),
        (64, "ffe054fe7ae0cb6dc65c3af9b61d5209f439851db43d0ba5997337df154668eb"),
    ])
    func sha256PadsAtEveryBlockBoundary(_ count: Int, _ hex: String) {
        #expect(PortableSHA256.hexDigest(of: String(repeating: "a", count: count)) == hex)
    }

    @Test func sha256HashesSeveralBlocks() {
        let data = Data((0..<768).map { UInt8(truncatingIfNeeded: $0) })
        let digits = Array("0123456789abcdef")
        let digest = String(PortableSHA256.hash(data).flatMap { [digits[Int($0 >> 4)], digits[Int($0 & 0x0F)]] })
        #expect(digest == "f3a25aa93aa2fbba28d79260535bbd6a5eb0fc1c24a8b0f04e12b484c1dfe363")
    }

    // MARK: - Keys

    @Test func theKeySchemeNeverChanges() throws {
        // Identities are stored: a change here would lose every identity an earlier build kept.
        let identity = try #require(DeviceIdentity(.foundSamsung(), updated: Date()))
        let uuidKey = "d5620407c643e50fc7a0245256a706756a03ded16812f908d991e6e427304ea1"
        let macKey = "293c62f252f6dbc96796889eb9be61235dde0d8cf77273fdf45e1b4045f01b15"
        #expect(identity.keys == [uuidKey, macKey])
        #expect(PortableSHA256.hexDigest(of: "samsung|" + Self.uuid) == uuidKey)
    }

    @Test func hostsNamesAndLetterCaseNeverChangeTheKeys() {
        var other = TVDevice.foundSamsung(host: "10.0.0.7")
        other.name = "Bedroom"
        other.customName = "Kitchen"
        other.room = "Upstairs"
        other.hardwareIDs = [Self.uuid.uppercased()]
        #expect(DeviceIdentity.keys(for: other) == DeviceIdentity.keys(for: .foundSamsung()))

        let addressOnly = TVDevice(tvProtocol: .samsungTizen, name: "Samsung", host: "192.168.1.20")
        #expect(DeviceIdentity.keys(for: addressOnly).isEmpty)
        #expect(DeviceIdentity(addressOnly, updated: Date()) == nil)
    }

    @Test func theDemoTVAndAnotherProtocolShareNoKey() {
        let demo = TVDevice(tvProtocol: .demo, name: "Demo TV", host: "demo.invalid")
        #expect(DeviceIdentity(demo, updated: Date()) == nil)

        var lg = TVDevice.foundSamsung()
        lg.tvProtocol = .lgWebOS
        let lgKeys = DeviceIdentity.keys(for: lg)
        #expect(lgKeys.count == 2)
        #expect(lgKeys.isDisjoint(with: DeviceIdentity.keys(for: .foundSamsung())))
    }

    @Test func overlongAndExtraHardwareIDsAreLeftOut() {
        let overlong = "serial:" + String(repeating: "9", count: 130)
        var roku = TVDevice(tvProtocol: .rokuECP, name: "Roku", host: "192.168.1.30", macAddress: Self.mac)
        roku.hardwareIDs = Set((0..<40).map { "serial:\($0)" })
        roku.hardwareIDs.formUnion([overlong, ""])
        let keys = DeviceIdentity.keys(for: roku)
        #expect(keys.count == DeviceIdentity.maximumKeys)
        #expect(!keys.contains(PortableSHA256.hexDigest(of: "roku|" + overlong)))
        #expect(keys.contains(PortableSHA256.hexDigest(of: "roku|mac:aa:bb:cc:dd:ee:01")))
    }

    // MARK: - Coding

    @Test func identitiesRoundTripWithoutARawID() throws {
        let device = TVDevice.foundSamsung(id: DeviceID(rawValue: "tv-1"))
        let identity = try #require(DeviceIdentity(device, updated: Date(timeIntervalSince1970: 1_800_000_000)))
        let data = try DeviceIdentityCoding.encode(identity)
        #expect(DeviceIdentityCoding.decode(data) == identity)
        let text = try #require(String(data: data, encoding: .utf8))
        for raw in ["uuid", "0f2c", "aa:bb", "AA:BB", "samsung", "Samsung", "192.168"] {
            #expect(!text.contains(raw))
        }
    }

    @Test func damagedOrForeignItemsReadAsNoIdentity() throws {
        let identity = try #require(DeviceIdentity(.foundSamsung(id: DeviceID(rawValue: "tv-1")), updated: Date()))
        let data = try DeviceIdentityCoding.encode(identity)
        for count in 0..<data.count {
            #expect(DeviceIdentityCoding.decode(data.prefix(count)) == nil)
        }
        let digest = String(repeating: "a", count: 64)
        let tooMany = (0...DeviceIdentity.maximumKeys).map { "\"\(PortableSHA256.hexDigest(of: "\($0)"))\"" }
        let foreign = [
            #"{"id":"tv-1","keys":["uuid:0f2c"],"updated":0}"#,
            #"{"id":"tv-1","keys":["\#(digest.uppercased())"],"updated":0}"#,
            #"{"id":"tv-1","keys":[],"updated":0}"#,
            #"{"id":"","keys":["\#(digest)"],"updated":0}"#,
            #"{"id":"tv-1","keys":[\#(tooMany.joined(separator: ","))],"updated":0}"#,
            #"{"id":"tv-1","keys":["\#(String(repeating: "a", count: 9_000))"],"updated":0}"#,
        ]
        for text in foreign {
            #expect(DeviceIdentityCoding.decode(Data(text.utf8)) == nil)
        }
        let valid = Data(#"{"id":"tv-1","keys":["\#(digest)"],"updated":0}"#.utf8)
        #expect(DeviceIdentityCoding.decode(valid)?.id == DeviceID(rawValue: "tv-1"))
    }

    // MARK: - In memory

    @Test func theInMemoryIndexSavesReplacesAndRemoves() async throws {
        let index = InMemoryDeviceIdentityIndex()
        let first = DeviceIdentity(id: DeviceID(rawValue: "tv-1"), keys: ["a"], updated: Date())
        let second = DeviceIdentity(id: DeviceID(rawValue: "tv-2"), keys: ["c"], updated: Date())
        try await index.save(first)
        try await index.save(DeviceIdentity(id: first.id, keys: ["b"], updated: Date()))
        try await index.save(second)
        let kept = try await index.identities()
        #expect(Set(kept.map(\.keys)) == [["b"], ["c"]])

        try await index.remove(first.id)
        let afterRemoval = try await index.identities()
        #expect(afterRemoval == [second])
        try await index.removeAll()
        let afterReset = try await index.identities()
        #expect(afterReset.isEmpty)
    }
}

extension TVDevice {
    /// A Samsung TV as discovery finds it: a new random id, its REST uuid and its MAC address.
    static func foundSamsung(
        id: DeviceID = .random(),
        host: String = "192.168.1.20",
        uuid: String = DeviceIdentityTests.uuid,
        mac: MACAddress? = DeviceIdentityTests.mac
    ) -> TVDevice {
        var device = TVDevice(id: id, tvProtocol: .samsungTizen, name: "Samsung", host: host, macAddress: mac)
        device.hardwareIDs = [uuid]
        return device
    }
}
