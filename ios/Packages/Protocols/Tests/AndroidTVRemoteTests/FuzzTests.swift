import Foundation
import RemoteCore
import Testing

@testable import AndroidTVRemote

/// `fuzz/malformed.json` plus seeded random inputs: decoding must fail with a `WireError`, never
/// trap, and whatever decodes must re-encode to a message that decodes to the same value.
@Suite("Android TV fuzz", .timeLimit(.minutes(1)))
struct FuzzTests {
    private struct FuzzFile: Decodable {
        var maxFrameSize: Int
        var maxMessageDepth: Int
        var cases: [FuzzCase]

        enum CodingKeys: String, CodingKey {
            case maxFrameSize = "max_frame_size"
            case maxMessageDepth = "max_message_depth"
            case cases
        }
    }

    private struct FuzzCase: Decodable {
        var id: String
        var layer: String
        var messageType: String?
        var bytesHex: String
        var expect: String
        var errorCode: String?
        var expectedPayloadsHex: [String]?

        enum CodingKeys: String, CodingKey {
            case id
            case layer
            case messageType = "message_type"
            case bytesHex = "bytes_hex"
            case expect
            case errorCode = "error_code"
            case expectedPayloadsHex = "expected_payloads_hex"
        }

        var isPairing: Bool { messageType == "polo.wire.protobuf.OuterMessage" }
    }

    private static func fuzzFile() throws -> FuzzFile {
        try AndroidTVFixtures.decode(FuzzFile.self, "fuzz/malformed.json")
    }

    @Test func limitsMatchTheFixture() throws {
        let file = try Self.fuzzFile()
        #expect(file.maxFrameSize == Framing.maximumMessageSize)
        #expect(file.maxMessageDepth == ProtobufReader.maximumDepth)
        #expect(file.cases.count >= 30)
    }

    @Test func frameCasesBehaveAsSpecified() throws {
        for fuzz in try Self.fuzzFile().cases where fuzz.layer == "frame" {
            let bytes = try Hex.bytes(fuzz.bytesHex)
            var decoder = FrameDecoder()
            switch fuzz.expect {
            case "need_more_data":
                let payloads = try decoder.append(bytes)
                #expect(payloads.isEmpty, "\(fuzz.id)")
            case "frame_error":
                #expect(throws: WireError.self, "\(fuzz.id)") {
                    try decoder.append(bytes)
                }
            case "ok":
                let payloads = try decoder.append(bytes).map { Hex.string($0) }
                #expect(payloads == fuzz.expectedPayloadsHex, "\(fuzz.id)")
            default:
                Issue.record("Unknown expectation \(fuzz.expect) in \(fuzz.id)")
            }
        }
    }

    @Test func payloadCasesFailWithTheExpectedErrorCode() throws {
        for fuzz in try Self.fuzzFile().cases where fuzz.layer == "payload" {
            let bytes = try Hex.bytes(fuzz.bytesHex)
            let result = Result { () throws in
                if fuzz.isPairing {
                    _ = try PoloOuterMessage(serialized: bytes)
                } else {
                    _ = try RemoteMessage(serialized: bytes)
                }
            }
            switch (fuzz.expect, result) {
            case ("decode_error", .failure(let error)):
                #expect((error as? WireError)?.rawValue == fuzz.errorCode, "\(fuzz.id)")
            case ("ok", .success), ("semantic_error", .success):
                break
            default:
                Issue.record("\(fuzz.id): expected \(fuzz.expect), got \(result)")
            }
        }
    }

    @Test func acceptedCasesDecodeTheExpectedValues() throws {
        func remote(_ hex: String) throws -> RemoteMessage {
            try RemoteMessage(serialized: Hex.bytes(hex))
        }
        #expect(try remote("98060142060819109ad74b").pingRequest == RemotePingRequest(val1: 25, val2: 1_239_962))
        #expect(try remote("420808191801109ad74b").pingRequest == RemotePingRequest(val1: 25, val2: 1_239_962))
        #expect(try remote("420b08ffffffffffffffffff01").pingRequest == RemotePingRequest(val1: -1))
        #expect(try remote("520208135202100352020814").keyInject == RemoteKeyInject(keyCode: 20, direction: 3))
        #expect(try remote("520508e8071003").keyInject == RemoteKeyInject(keyCode: 1_000, direction: 3))
        #expect(try remote("") == RemoteMessage())
        #expect(try remote("420b08ffffffffffffffffff7f").pingRequest == RemotePingRequest(val1: -1))
        #expect(try remote(String(repeating: "aa01021a00", count: 3)).imeBatchEdit?.editInfo.count == 3)
    }

    @Test func thePairingHandshakeRefusesSemanticErrors() throws {
        for hex in ["080210c801", "080110c80152150a0961747672656d6f7465120854656c656d6f7465"] {
            let message = try PoloOuterMessage(serialized: Hex.bytes(hex))
            #expect(throws: TVError.self) {
                var handshake = PairingHandshake()
                return try handshake.receive(message)
            }
        }
    }

    @Test func randomMutationsOfFixturePayloadsNeverTrap() throws {
        var generator = SeededGenerator(seed: 0x7E1E_0A7E)
        var seeds = try AndroidTVFixtures.controlFile().messages.map { try $0.payload }
        seeds += try AndroidTVFixtures.pairingMessages().map { try $0.payload }
        var decoded = 0
        for seed in seeds {
            for _ in 0..<200 {
                let sample = Self.mutate(seed, using: &generator)
                decoded += Self.checkDecoding(sample)
            }
        }
        #expect(decoded > 0)
    }

    @Test func randomBytesNeverTrap() {
        var generator = SeededGenerator(seed: 0xA11D_7E57)
        for _ in 0..<5_000 {
            let count = Int.random(in: 0...64, using: &generator)
            let sample = (0..<count).map { _ in UInt8.random(in: 0...255, using: &generator) }
            _ = Self.checkDecoding(sample)
        }
    }

    @Test func randomChunkingFindsTheSameFrames() throws {
        let payloads = try AndroidTVFixtures.controlFile().messages.map { try $0.payload }
        let stream = [UInt8](Framing.frames(payloads))
        var generator = SeededGenerator(seed: 0xC0FFEE)
        for _ in 0..<50 {
            var decoder = FrameDecoder()
            var found: [[UInt8]] = []
            var offset = 0
            while offset < stream.count {
                let size = Int.random(in: 1...97, using: &generator)
                let end = min(stream.count, offset + size)
                found += try decoder.append(stream[offset..<end])
                offset = end
            }
            #expect(found == payloads)
        }
    }

    @Test func randomFrameStreamsEndInFramesOrAFramingError() {
        var generator = SeededGenerator(seed: 0xF4A3E5)
        for _ in 0..<2_000 {
            var decoder = FrameDecoder()
            for _ in 0..<8 {
                let count = Int.random(in: 0...16, using: &generator)
                let chunk = (0..<count).map { _ in UInt8.random(in: 0...255, using: &generator) }
                do {
                    for payload in try decoder.append(chunk) {
                        #expect(payload.count <= Framing.maximumMessageSize)
                    }
                } catch {
                    #expect(error is WireError)
                    break
                }
            }
        }
    }

    /// Decodes `bytes` as both message types. Returns how many decoded.
    private static func checkDecoding(_ bytes: [UInt8]) -> Int {
        var decoded = 0
        do {
            let message = try RemoteMessage(serialized: bytes)
            #expect(try RemoteMessage(serialized: message.serialized) == message)
            decoded += 1
        } catch {
            #expect(error is WireError)
        }
        do {
            let message = try PoloOuterMessage(serialized: bytes)
            #expect(try PoloOuterMessage(serialized: message.serialized) == message)
            decoded += 1
        } catch {
            #expect(error is WireError)
        }
        return decoded
    }

    /// One to three random edits of `seed`: a bit flip, a new byte, a cut, an insertion, a copy or a
    /// removal. `FuzzLimitTests` uses it too.
    static func mutate(_ seed: [UInt8], using generator: inout SeededGenerator) -> [UInt8] {
        var bytes = seed
        for _ in 0..<Int.random(in: 1...3, using: &generator) {
            let position = bytes.isEmpty ? 0 : Int.random(in: 0..<bytes.count, using: &generator)
            switch Int.random(in: 0..<6, using: &generator) {
            case 0 where !bytes.isEmpty:
                bytes[position] ^= 1 << UInt8.random(in: 0..<8, using: &generator)
            case 1 where !bytes.isEmpty:
                bytes[position] = UInt8.random(in: 0...255, using: &generator)
            case 2:
                bytes = Array(bytes.prefix(position))
            case 3:
                bytes.insert(UInt8.random(in: 0...255, using: &generator), at: position)
            case 4 where !bytes.isEmpty:
                let end = Int.random(in: position...bytes.count, using: &generator)
                bytes.insert(contentsOf: bytes[position..<end], at: position)
            default:
                let end = Int.random(in: position...bytes.count, using: &generator)
                bytes.removeSubrange(position..<end)
            }
        }
        return bytes
    }
}
