import Foundation
import Testing

@testable import AndroidTVRemote

@Suite("Android TV wire format")
struct WireTests {
    @Test(
        arguments: zip(
            [UInt64(0), 1, 127, 128, 300, 65_536, UInt64.max],
            ["00", "01", "7f", "8001", "ac02", "808004", "ffffffffffffffffff01"]
        )
    )
    func varintsMatchTheProtobufEncoding(value: UInt64, hex: String) throws {
        var writer = ProtobufWriter()
        writer.writeTag(1, .varint)
        writer.writeVarint(value)
        #expect(Hex.string(writer.bytes) == "08" + hex)
        var reader = ProtobufReader(writer.bytes)
        let first = try reader.nextField()
        let field = try #require(first)
        #expect(field.number == 1)
        #expect(field.value == .varint(value))
        let second = try reader.nextField()
        #expect(second == nil)
    }

    @Test func negativeInt32TakesTenBytesAndReadsBack() throws {
        var writer = ProtobufWriter()
        writer.writeInt32(1, -1)
        #expect(Hex.string(writer.bytes) == "08ffffffffffffffffff01")
        var reader = ProtobufReader(writer.bytes)
        let next = try reader.nextField()
        let field = try #require(next)
        #expect(try field.int32() == -1)
    }

    @Test func proto3DefaultsAreNotWritten() {
        var writer = ProtobufWriter()
        writer.writeInt32IfSet(1, 0)
        writer.writeUInt32IfSet(2, 0)
        writer.writeBoolIfSet(3, false)
        writer.writeStringIfSet(4, "")
        writer.writeBytesIfSet(5, [])
        #expect(writer.bytes.isEmpty)
    }

    @Test func emptyEmbeddedMessagesAreWritten() {
        let message = RemoteMessage(adjustVolumeLevel: RemoteEmptyMessage())
        #expect(Hex.string(message.serialized) == "9a0300")
    }

    @Test func fixedWidthFieldsAreSkippedAsUnknown() throws {
        // Field 99 as fixed64 and field 98 as fixed32, then a ping request.
        let bytes = try Hex.bytes("99060102030405060708" + "95060102030442020819")
        let message = try RemoteMessage(serialized: bytes)
        #expect(message.pingRequest == RemotePingRequest(val1: 25))
    }

    @Test func tagsAbove32BitsAreRejected() throws {
        let bytes = try Hex.bytes("80808080800100")
        #expect(throws: WireError.invalidTag) {
            try RemoteMessage(serialized: bytes)
        }
    }

    @Test func stringsKeepAByteOrderMark() throws {
        let link = "\u{FEFF}https://example.test/"
        let message = RemoteMessage(appLinkLaunchRequest: RemoteAppLinkLaunchRequest(appLink: link))
        let decoded = try RemoteMessage(serialized: message.serialized)
        #expect(decoded.appLinkLaunchRequest?.appLink == link)
    }

    @Test func wireErrorsMapToProtocolViolations() {
        #expect(WireError.truncated.tvError == .protocolViolation("truncated"))
        #expect(WireError.maxDepth.tvError == .protocolViolation("max_depth"))
    }
}

@Suite("Android TV framing")
struct FramingTests {
    private struct StreamFile: Decodable {
        var maxFrameSize: Int
        var streams: [Stream]

        enum CodingKeys: String, CodingKey {
            case maxFrameSize = "max_frame_size"
            case streams
        }
    }

    private struct Stream: Decodable {
        var id: String
        var chunksHex: [String]
        var expectedPayloadsHex: [String]

        enum CodingKeys: String, CodingKey {
            case id
            case chunksHex = "chunks_hex"
            case expectedPayloadsHex = "expected_payloads_hex"
        }
    }

    @Test func fixtureStreamsSplitIntoTheExpectedFrames() throws {
        let file = try AndroidTVFixtures.decode(StreamFile.self, "framing/streams.json")
        #expect(file.maxFrameSize == Framing.maximumMessageSize)
        #expect(file.streams.count == 4)
        for stream in file.streams {
            var decoder = FrameDecoder()
            var payloads: [String] = []
            for chunk in stream.chunksHex {
                payloads += try decoder.append(Hex.bytes(chunk)).map { Hex.string($0) }
            }
            #expect(payloads == stream.expectedPayloadsHex, "\(stream.id)")
        }
    }

    @Test func framesRoundTripThroughTheDecoder() throws {
        let payloads: [[UInt8]] = [
            [], [0x12, 0x00], Array(repeating: 0xAB, count: 300), Array(repeating: 1, count: 65_536),
        ]
        var decoder = FrameDecoder()
        let decoded = try decoder.append(Framing.frames(payloads))
        #expect(decoded == payloads)
    }

    @Test func aFrameAtTheLimitIsAcceptedAndOneMoreByteIsNot() throws {
        var decoder = FrameDecoder()
        let atLimit = try decoder.append(Hex.bytes("808004"))
        #expect(atLimit.isEmpty)
        #expect(decoder.bufferedByteCount == 3)
        var oversized = FrameDecoder()
        #expect(throws: WireError.frameTooLarge) {
            try oversized.append(Hex.bytes("818004"))
        }
    }

    @Test func aLongLengthPrefixFailsAsSoonAsItIsSeen() {
        var decoder = FrameDecoder()
        #expect(throws: WireError.lengthPrefixTooLong) {
            try decoder.append([0x80, 0x80, 0x80, 0x80, 0x80])
        }
    }
}
