import Foundation
import Testing
import TransportTesting

@testable import Discovery

/// Random edits of a seed input: bit flips, insertions, deletions, duplications and truncation.
enum Mutator {
    private static let interesting: [UInt8] =
        Array("<>&;\"'=/:!?[]-#x\r\n\t 0".utf8) + [0x00, 0x7F, 0x80, 0xC3, 0xE2, 0xEF, 0xBB, 0xBF, 0xFF]

    static func mutate(_ seed: Data, using generator: inout SeededGenerator) -> Data {
        var bytes = [UInt8](seed)
        for _ in 0..<Int.random(in: 1...8, using: &generator) {
            let position = bytes.isEmpty ? 0 : Int.random(in: 0..<bytes.count, using: &generator)
            switch Int.random(in: 0..<5, using: &generator) {
            case 0 where !bytes.isEmpty:
                bytes[position] ^= UInt8(1 << Int.random(in: 0..<8, using: &generator))
            case 1:
                bytes.insert(interestingByte(using: &generator), at: position)
            case 2 where !bytes.isEmpty:
                bytes.remove(at: position)
            case 3 where !bytes.isEmpty:
                let end = min(bytes.count, position + Int.random(in: 1...32, using: &generator))
                let chunk = Array(bytes[position..<end])
                bytes.insert(contentsOf: chunk, at: position)
            case 4:
                bytes = Array(bytes.prefix(position))
            default:
                break
            }
        }
        return Data(bytes)
    }

    static func randomBytes(maximumCount: Int, using generator: inout SeededGenerator) -> Data {
        var bytes: [UInt8] = []
        for _ in 0..<Int.random(in: 0...maximumCount, using: &generator) {
            bytes.append(UInt8.random(in: 0...255, using: &generator))
        }
        return Data(bytes)
    }

    private static func interestingByte(using generator: inout SeededGenerator) -> UInt8 {
        if Bool.random(using: &generator) {
            return interesting[Int.random(in: 0..<interesting.count, using: &generator)]
        }
        return UInt8.random(in: 0...255, using: &generator)
    }
}

/// Parsers of what devices on the network send must survive any input and keep their guarantees.
/// Every iteration yields, so timing tests running beside these get a cooperative thread.
@Suite("Fuzzing")
struct FuzzTests {
    @Test func xmlParsersSurviveMutatedAnswers() async throws {
        var generator = SeededGenerator(seed: 0x5EED_0001)
        let seeds = try ["bodies/device-info-tv.xml", "bodies/root-description-tv.xml"].map {
            try Fixtures.data(FixtureFiles.rokuBody($0))
        }
        for iteration in 0..<1_500 {
            await Task.yield()
            let input = Mutator.mutate(seeds[iteration % seeds.count], using: &generator)
            _ = try? XMLTree.parse(input)
            _ = DeviceDescription(xml: input)
            if let info = RokuDeviceInfo(xml: input) {
                #expect(!info.displayName.isEmpty && info.displayName.count <= 100)
                #expect(info.displayName.unicodeScalars.allSatisfy { $0.properties.generalCategory != .control })
            }
        }
        for _ in 0..<500 {
            await Task.yield()
            _ = try? XMLTree.parse(Mutator.randomBytes(maximumCount: 512, using: &generator))
        }
    }

    @Test func ssdpAnswersKeepPointingAtTheirSender() async throws {
        var generator = SeededGenerator(seed: 0x5EED_0002)
        let responses = try #require(try Fixtures.json(FixtureFiles.roku)["ssdp"]?["responses"]?.arrayValue)
        let seeds = try responses.prefix(12).map { try $0.bytes(text: "datagram", base64: "datagramBase64") }
        var accepted = 0
        for iteration in 0..<3_000 {
            await Task.yield()
            let input = Mutator.mutate(seeds[iteration % seeds.count], using: &generator)
            guard let advertisement = SSDPParser.advertisement(input, from: "192.168.1.134") else { continue }
            accepted += 1
            #expect(advertisement.host == "192.168.1.134")
            #expect((1...65_535).contains(advertisement.port))
            #expect(advertisement.location.scheme?.lowercased() == "http")
            #expect(advertisement.rokuSerial.map { (1...32).contains($0.count) } ?? true)
        }
        #expect(accepted > 0)
    }

    @Test func txtRecordsSurviveRandomBytes() async {
        var generator = SeededGenerator(seed: 0x5EED_0003)
        for _ in 0..<3_000 {
            await Task.yield()
            let bytes = Mutator.randomBytes(maximumCount: 300, using: &generator)
            guard let record = TXTRecord(wireFormat: bytes) else { continue }
            #expect(record.entries.count <= bytes.count)
            #expect(record.entries.keys.allSatisfy { !$0.isEmpty && $0 == $0.lowercased() })
        }
    }

    @Test func jsonParsersSurviveMutatedAnswers() async throws {
        var generator = SeededGenerator(seed: 0x5EED_0004)
        let samsung = try BrandAnswers.samsungJSON()
        let hello = Data(try BrandAnswers.lgMessage("hello.webos26").utf8)
        for iteration in 0..<2_000 {
            await Task.yield()
            let input = Mutator.mutate(iteration.isMultiple(of: 2) ? samsung : hello, using: &generator)
            if let info = SamsungDeviceInfo(json: input) {
                #expect((info.name?.count ?? 0) <= 100)
            }
            if let text = String(bytes: input, encoding: .utf8) {
                _ = LGHandshake.parseHello(text)
                _ = LGHandshake.modelName(fromSystemInfoReply: text)
            }
        }
        let deep = String(repeating: "[", count: 100_000) + String(repeating: "]", count: 100_000)
        #expect(JSONValue.decode(deep) == nil)
    }

    /// Typed addresses with typos: whatever is accepted reads back as itself.
    @Test func manualAddressesNormalizeConsistently() async {
        var generator = SeededGenerator(seed: 0x5EED_0005)
        let seeds = [
            "192.168.1.20", "10.0.0.5", "172.16.0.1", "169.254.3.4", "fe80::1%en0", "[fd12:3456::1]",
            "[fe80::abcd%en1]", "::ffff:10.0.0.1", "\u{0661}\u{0660}\u{066B}\u{0660}\u{066B}\u{0660}\u{066B}\u{0665}",
        ]
        let alphabet = Array("0123456789abcdefABCDEF:.%[] ,\u{066B}\u{0661}enx-")
        var accepted = 0
        for iteration in 0..<5_000 {
            await Task.yield()
            var characters = Array(seeds[iteration % seeds.count])
            for _ in 0..<Int.random(in: 0...3, using: &generator) {
                let position = Int.random(in: 0...characters.count, using: &generator)
                let character = alphabet[Int.random(in: 0..<alphabet.count, using: &generator)]
                switch Int.random(in: 0..<3, using: &generator) {
                case 0 where position < characters.count:
                    characters[position] = character
                case 1 where position < characters.count:
                    characters.remove(at: position)
                default:
                    characters.insert(character, at: position)
                }
            }
            let text = String(characters)
            guard let address = try? ManualAddress(text) else { continue }
            accepted += 1
            #expect((try? ManualAddress(address.host)) == address, "\(text)")
            #expect(!address.host.contains("[") && !address.host.contains("]"), "\(text)")
        }
        #expect(accepted > 500)
    }

    @Test func displayTextIsAlwaysSafe() async {
        var generator = SeededGenerator(seed: 0x5EED_0006)
        let pool: [Unicode.Scalar] = [
            "a", "Z", " ", "\u{0}", "\u{7}", "\u{1B}", "\u{7F}", "\u{85}", "\u{202E}", "\u{2066}", "\u{0130}",
        ]
        let isBidiControl = { (scalar: Unicode.Scalar) in
            (0x202A...0x202E).contains(scalar.value) || (0x2066...0x2069).contains(scalar.value)
        }
        for _ in 0..<2_000 {
            await Task.yield()
            var scalars = String.UnicodeScalarView()
            for _ in 0..<Int.random(in: 0...300, using: &generator) {
                scalars.append(pool[Int.random(in: 0..<pool.count, using: &generator)])
            }
            guard let cleaned = DisplayText.clean(String(scalars), maximumLength: 50) else { continue }
            #expect(!cleaned.isEmpty && cleaned.count <= 50)
            #expect(cleaned.unicodeScalars.allSatisfy { $0.properties.generalCategory != .control })
            #expect(!cleaned.unicodeScalars.contains(where: isBidiControl))
        }
    }
}
