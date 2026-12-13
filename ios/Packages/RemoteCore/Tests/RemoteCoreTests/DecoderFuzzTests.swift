import Foundation
import Testing

@testable import RemoteCore

/// A deterministic random number generator (SplitMix64), so fuzz runs are repeatable.
struct SplitMix64: RandomNumberGenerator {
    private var state: UInt64

    init(seed: UInt64) {
        state = seed
    }

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var mixed = state
        mixed = (mixed ^ (mixed >> 30)) &* 0xBF58_476D_1CE4_E5B9
        mixed = (mixed ^ (mixed >> 27)) &* 0x94D0_49BB_1331_11EB
        return mixed ^ (mixed >> 31)
    }
}

/// Random and mutated input for every decoder of stored data: none may crash, hang or accept
/// nesting beyond its limit. Seeds are fixed, so a failure always reproduces.
@Suite("Decoder fuzzing", .timeLimit(.minutes(1)))
struct DecoderFuzzTests {
    static let sampleList = SavedDevices(
        devices: [
            DeviceStoreTests.fullDevice,
            .sample(name: "Living Room", host: "192.168.1.20", mac: MACAddress("AA:BB:CC:DD:EE:01")),
            TVDevice(tvProtocol: .rokuECP, name: "Roku", host: "fe80::1", hardwareIDs: ["serial:r1"]),
        ],
        lastUsedID: DeviceStoreTests.fullDevice.id,
        pendingRemovals: [DeviceID(rawValue: "removed")]
    )

    static let sampleCredentials = DeviceCredentials(
        token: "token-value",
        clientKey: "client-key",
        pinnedCertificateSHA256: Data(repeating: 1, count: 32),
        extras: ["pairingID": "7", "name": "Telemote"]
    )

    @Test func randomBytesNeverCrashTheDecoders() {
        var random = SplitMix64(seed: 0x7E1E_0001)
        let elapsed = ContinuousClock().measure {
            for _ in 0..<1_000 {
                let count = Int.random(in: 0...512, using: &random)
                let data = Data((0..<count).map { _ in UInt8.random(in: 0...255, using: &random) })
                _ = DeviceListCoding.decode(data)
                _ = CredentialCoding.decode(data)
                _ = JSONShape.fits(data, maximumBytes: 1_024, maximumDepth: 8)
            }
        }
        #expect(elapsed < .seconds(30))
    }

    @Test func mutatedListsNeverCrashTheDecoder() throws {
        let valid = try DeviceListCoding.encode(Self.sampleList)
        #expect(DeviceListCoding.decode(valid) == Self.sampleList)
        var random = SplitMix64(seed: 0x7E1E_0002)
        var decoded = 0
        let elapsed = ContinuousClock().measure {
            for _ in 0..<2_000 {
                let mutated = Self.mutate(valid, using: &random)
                if DeviceListCoding.decode(mutated) != nil {
                    decoded += 1
                }
            }
        }
        #expect(decoded > 0)
        #expect(elapsed < .seconds(30))
    }

    @Test func mutatedCredentialsNeverCrashTheDecoder() throws {
        let valid = try CredentialCoding.encode(Self.sampleCredentials)
        #expect(CredentialCoding.decode(valid) == Self.sampleCredentials)
        var random = SplitMix64(seed: 0x7E1E_0003)
        let elapsed = ContinuousClock().measure {
            for _ in 0..<2_000 {
                _ = CredentialCoding.decode(Self.mutate(valid, using: &random))
            }
        }
        #expect(elapsed < .seconds(30))
    }

    @Test func deepNestingIsRefusedQuickly() {
        let open = Data(repeating: UInt8(ascii: "["), count: 100_000)
        let close = Data(repeating: UInt8(ascii: "]"), count: 100_000)
        let objects = Data(String(repeating: #"{"a":"#, count: 50_000).utf8)
        let elapsed = ContinuousClock().measure {
            #expect(DeviceListCoding.decode(open + close) == nil)
            #expect(DeviceListCoding.decode(objects) == nil)
            #expect(CredentialCoding.decode(Data(repeating: UInt8(ascii: "{"), count: 1_000)) == nil)
        }
        #expect(elapsed < .seconds(1))
    }

    /// Valid records just over their limit are refused, and the same records just under it decode.
    @Test func oversizedRecordsAreRefusedBeforeDecoding() throws {
        var device = DeviceStoreTests.fullDevice
        device.room = String(repeating: "r", count: DeviceListCoding.maximumBytes)
        #expect(DeviceListCoding.decode(try DeviceListCoding.encode(SavedDevices(devices: [device]))) == nil)
        device.room = String(repeating: "r", count: DeviceListCoding.maximumBytes - 4_096)
        let fittingList = try DeviceListCoding.encode(SavedDevices(devices: [device]))
        #expect(DeviceListCoding.decode(fittingList)?.devices == [device])

        let blob = String(repeating: "b", count: CredentialCoding.maximumBytes)
        #expect(CredentialCoding.decode(Data(#"{"extras":{"blob":"\#(blob)"}}"#.utf8)) == nil)
        let fitting = DeviceCredentials(extras: ["blob": String(blob.dropFirst(64))])
        #expect(CredentialCoding.decode(try CredentialCoding.encode(fitting)) == fitting)
    }

    @Test func truncatedRecordsNeverDecode() throws {
        let list = try DeviceListCoding.encode(Self.sampleList)
        for length in 0..<list.count {
            #expect(DeviceListCoding.decode(list.prefix(length)) == nil)
        }
        let credentials = try CredentialCoding.encode(Self.sampleCredentials)
        for length in 0..<credentials.count {
            #expect(CredentialCoding.decode(credentials.prefix(length)) == nil)
        }
    }

    @Test func theShapeCheckCountsOnlyStructure() {
        func fits(_ text: String, bytes: Int = 100, depth: Int = 1) -> Bool {
            JSONShape.fits(Data(text.utf8), maximumBytes: bytes, maximumDepth: depth)
        }
        #expect(fits(#"{"a":"[[[[{{{{"}"#))
        #expect(fits(#"["\"]"]"#))
        #expect(fits(#""\\""#, depth: 0))
        #expect(!fits("[[]]"))
        #expect(!fits("[", depth: 4))
        #expect(!fits("]", depth: 4))
        #expect(!fits("[]]", depth: 4))
        #expect(!fits(#""open"#, depth: 4))
        #expect(!fits("[]", bytes: 1, depth: 4))
    }

    /// One to four random edits: a changed, flipped, deleted, duplicated or inserted byte, a
    /// structural character, or a cut.
    static func mutate(_ data: Data, using random: inout SplitMix64) -> Data {
        var bytes = [UInt8](data)
        let structural = Array(#"[]{}",:\"#.utf8)
        for _ in 0..<Int.random(in: 1...4, using: &random) {
            guard !bytes.isEmpty else { break }
            let index = Int.random(in: 0..<bytes.count, using: &random)
            switch Int.random(in: 0..<6, using: &random) {
            case 0:
                bytes[index] = UInt8.random(in: 0...255, using: &random)
            case 1:
                bytes[index] ^= 1 << UInt8.random(in: 0...7, using: &random)
            case 2:
                bytes.removeSubrange(index..<min(bytes.count, index + Int.random(in: 1...16, using: &random)))
            case 3:
                let end = min(bytes.count, index + Int.random(in: 1...64, using: &random))
                bytes.insert(contentsOf: Array(bytes[index..<end]), at: index)
            case 4:
                bytes.insert(structural[Int.random(in: 0..<structural.count, using: &random)], at: index)
            default:
                bytes.removeSubrange(index...)
            }
        }
        return Data(bytes)
    }
}
