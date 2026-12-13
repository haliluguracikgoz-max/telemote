import Foundation
import RemoteCore
import Testing

@testable import AndroidTVRemote

/// Worst cases for the decoders and for the code that acts on what they decode: the largest frame
/// one byte at a time, nesting at the depth limit, a field repeated thousands of times, and mutated
/// messages and certificates fed to the control session, the pairing handshake and the pairing
/// secret. Nothing may trap, hang or take more than linear time.
@Suite("Android TV fuzz limits", .timeLimit(.minutes(1)))
struct FuzzLimitTests {
    @Test func aFrameAtTheLimitArrivesByteByByte() throws {
        let payload = (0..<Framing.maximumMessageSize).map { UInt8(truncatingIfNeeded: $0) }
        var decoder = FrameDecoder()
        var found: [[UInt8]] = []
        for byte in Framing.frame(payload) {
            found += try decoder.append(CollectionOfOne(byte))
        }
        #expect(found == [payload])
        #expect(decoder.bufferedByteCount == 0)
    }

    @Test func aChunkOfEmptyFramesYieldsEveryFrame() throws {
        var decoder = FrameDecoder()
        let payloads = try decoder.append([UInt8](repeating: 0, count: Framing.maximumMessageSize))
        let nonEmpty = payloads.filter { !$0.isEmpty }
        #expect(payloads.count == Framing.maximumMessageSize)
        #expect(nonEmpty.isEmpty)
    }

    /// `RemoteError` carries a `RemoteMessage`, so the two can nest without end. The reader stops at
    /// `ProtobufReader.maximumDepth`; the outer message is depth 1.
    @Test func nestingStopsAtTheDepthLimit() throws {
        let deepest = try RemoteMessage(serialized: Self.nested(depth: ProtobufReader.maximumDepth))
        #expect(deepest.error != nil)
        #expect(throws: WireError.maxDepth) {
            try RemoteMessage(serialized: Self.nested(depth: ProtobufReader.maximumDepth + 1))
        }
    }

    /// A singular message field that occurs again merges into the first one (protobuf). A repeated
    /// field inside must grow in place: copying it at every occurrence takes quadratic time, which at
    /// this size runs far past the time limit.
    @Test func repeatedOccurrencesMergeInLinearTime() throws {
        let edit = Self.field(21, Self.field(3, []))  // remote_ime_batch_edit { edit_info {} }
        let edits = try RemoteMessage(serialized: Self.repeated(edit, 200_000))
        #expect(edits.imeBatchEdit?.editInfo.count == 200_000)

        let error = Self.field(3, Self.field(2, edit))  // remote_error { message { remote_ime_batch_edit } }
        let errors = try RemoteMessage(serialized: Self.repeated(error, 50_000))
        #expect(errors.error?.message?.value.imeBatchEdit?.editInfo.count == 50_000)
    }

    @Test func repeatedPairingOptionsMergeInLinearTime() throws {
        let header: [UInt8] = [0x08, 0x02, 0x10, 0xC8, 0x01]  // protocol_version 2, STATUS_OK
        let options = PoloOptions(inputEncodings: [PoloOuterMessage.hexadecimalCode], preferredRole: .input)
        let occurrence = Self.field(20, options.serialized)
        let message = try PoloOuterMessage(serialized: header + Self.repeated(occurrence, 50_000))
        #expect(message.options?.inputEncodings.count == 50_000)
    }

    @Test func mutatedControlMessagesNeverTrapTheSession() throws {
        var generator = SeededGenerator(seed: 0x5E55_10E5)
        var decoded = 0
        for seed in try AndroidTVFixtures.controlFile().messages.map({ try $0.payload }) {
            var session = RemoteSession(client: AndroidTVRemoteController.clientInfo)
            for _ in 0..<200 {
                let sample = FuzzTests.mutate(seed, using: &generator)
                guard let message = try? RemoteMessage(serialized: sample) else { continue }
                decoded += 1
                for reply in session.receive(message) {
                    #expect(try RemoteMessage(serialized: reply.serialized) == reply)
                }
                _ = session.controllerState(connection: .connected)
            }
        }
        #expect(decoded > 0)
    }

    @Test func mutatedPairingMessagesNeverTrapTheHandshake() throws {
        var generator = SeededGenerator(seed: 0x9A1E_5EED)
        let steps = try Self.handshakesAtEveryStep()
        var decoded = 0
        for seed in try AndroidTVFixtures.pairingMessages().map({ try $0.payload }) {
            for _ in 0..<200 {
                let sample = FuzzTests.mutate(seed, using: &generator)
                guard let message = try? PoloOuterMessage(serialized: sample) else { continue }
                decoded += 1
                _ = try? PairingHandshake.check(message.status)
                for step in steps {
                    var handshake = step
                    _ = try? handshake.receive(message)
                }
            }
        }
        #expect(decoded > 0)
        #expect(steps.count == 5)
    }

    /// The TV's certificate is parsed for its RSA key (§6.3). A certificate that does not parse is a
    /// protocol violation, never a trap.
    @Test func mutatedServerCertificatesNeverTrapThePairingSecret() throws {
        let vector = try AndroidTVFixtures.vector("telemote_client__shield_style_tv")
        let client = try vector.clientCertificate
        let server = try [UInt8](vector.serverCertificate)
        var generator = SeededGenerator(seed: 0xCE27_F00D)
        var rejected = 0
        for _ in 0..<500 {
            let mutated = Data(FuzzTests.mutate(server, using: &generator))
            let result = Result { () throws in
                try PairingSecret.alpha(clientCertificate: client, serverCertificate: mutated, nonce: [1, 2])
            }
            if case .failure(let error) = result {
                #expect(error as? TVError == .protocolViolation("Unsupported certificate"))
                rejected += 1
            }
        }
        #expect(rejected > 0)
    }

    /// One handshake at every step that waits for the TV: after the request, after the options,
    /// after the configuration, while the code is typed, and after the secret.
    private static func handshakesAtEveryStep() throws -> [PairingHandshake] {
        var handshake = PairingHandshake()
        var steps = [handshake]
        for id in ["tv2c_pairing_request_ack", "tv2c_options", "tv2c_configuration_ack"] {
            _ = try handshake.receive(pairingMessage(id))
            steps.append(handshake)
        }
        _ = handshake.secret(Array(repeating: 0xAB, count: 32))
        steps.append(handshake)
        return steps
    }

    private static func pairingMessage(_ id: String) throws -> PoloOuterMessage {
        try PoloOuterMessage(serialized: AndroidTVFixtures.pairingMessage(id).payload)
    }

    /// One length-delimited field: tag, length, bytes.
    private static func field(_ number: UInt64, _ value: [UInt8]) -> [UInt8] {
        var writer = ProtobufWriter()
        writer.writeVarint(number << 3 | 2)
        writer.writeVarint(UInt64(value.count))
        return writer.bytes + value
    }

    private static func repeated(_ bytes: [UInt8], _ count: Int) -> [UInt8] {
        Array(repeatElement(bytes, count: count).joined())
    }

    /// A `RemoteMessage` whose deepest message is at `depth`: `remote_error` (field 3) and
    /// `RemoteError.message` (field 2) in turn.
    private static func nested(depth: Int) -> [UInt8] {
        var bytes: [UInt8] = []
        for level in stride(from: depth - 1, through: 1, by: -1) {
            bytes = field(level.isMultiple(of: 2) ? 2 : 3, bytes)
        }
        return bytes
    }
}
