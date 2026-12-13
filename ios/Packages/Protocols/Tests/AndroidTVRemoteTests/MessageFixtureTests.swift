import Foundation
import Testing
import Transport

@testable import AndroidTVRemote

@Suite("Android TV message fixtures")
struct MessageFixtureTests {
    private struct KeyFile: Decodable {
        var count: Int
        var keys: [KeyFixture]
    }

    private struct KeyFixture: Decodable {
        var key: String
        var code: Int32
        var shortFrameHex: String
        var startLongFrameHex: String
        var endLongFrameHex: String

        enum CodingKeys: String, CodingKey {
            case key
            case code
            case shortFrameHex = "short_frame_hex"
            case startLongFrameHex = "start_long_frame_hex"
            case endLongFrameHex = "end_long_frame_hex"
        }
    }

    private struct CaptureFile: Decodable {
        var captures: [Capture]
    }

    private struct Capture: Decodable {
        var id: String
        var port: Int
        var payloadHex: String
        var roundtrip: Bool

        enum CodingKeys: String, CodingKey {
            case id
            case port
            case payloadHex = "payload_hex"
            case roundtrip
        }
    }

    @Test func everyControlMessageDecodesAndRoundTrips() throws {
        let messages = try AndroidTVFixtures.controlFile().messages
        #expect(messages.count >= 30)
        for fixture in messages {
            let payload = try fixture.payload
            let message = try RemoteMessage(serialized: payload)
            if fixture.roundtrip {
                #expect(Hex.string(message.serialized) == fixture.payloadHex, "\(fixture.id)")
            }
            #expect(Hex.string(Framing.frame(payload)) == fixture.frameHex, "\(fixture.id)")
        }
    }

    @Test func everyPairingMessageDecodesAndRoundTrips() throws {
        for fixture in try AndroidTVFixtures.pairingMessages() {
            let payload = try fixture.payload
            let message = try PoloOuterMessage(serialized: payload)
            #expect(message.protocolVersion == 2, "\(fixture.id)")
            if fixture.roundtrip {
                #expect(Hex.string(message.serialized) == fixture.payloadHex, "\(fixture.id)")
            }
            #expect(Hex.string(Framing.frame(payload)) == fixture.frameHex, "\(fixture.id)")
        }
    }

    @Test func realDeviceCapturesDecode() throws {
        let file = try AndroidTVFixtures.decode(CaptureFile.self, "real-device-captures.json")
        #expect(!file.captures.isEmpty)
        for capture in file.captures {
            let payload = try Hex.bytes(capture.payloadHex)
            let encoded: [UInt8]
            if capture.port == 6_467 {
                encoded = try PoloOuterMessage(serialized: payload).serialized
            } else {
                encoded = try RemoteMessage(serialized: payload).serialized
            }
            if capture.roundtrip {
                #expect(Hex.string(encoded) == capture.payloadHex, "\(capture.id)")
            }
        }
    }

    @Test func decodedFieldsMatchTheFixtures() throws {
        let configure = try RemoteMessage(serialized: AndroidTVFixtures.controlMessage("tv2c_configure").payload)
        #expect(configure.configure?.code1 == 639)
        #expect(configure.configure?.deviceInfo?.model == "Telemote Mock TV")
        let volume = try RemoteMessage(serialized: AndroidTVFixtures.controlMessage("tv2c_volume").payload)
        #expect(volume.setVolumeLevel?.volumeMax == 100)
        #expect(volume.setVolumeLevel?.volumeLevel == 10)
        let error = try RemoteMessage(serialized: AndroidTVFixtures.controlMessage("tv2c_remote_error").payload)
        #expect(error.error?.value == true)
        #expect(error.error?.message?.value.keyInject == RemoteKeyInject(keyCode: 19, direction: 3))
        let field = try RemoteMessage(
            serialized: AndroidTVFixtures.controlMessage("tv2c_ime_key_inject_text_field").payload
        )
        #expect(field.imeKeyInject?.appInfo?.counter == 5)
        #expect(field.imeKeyInject?.textFieldStatus?.counterField == 68)
        let badSecret = try AndroidTVFixtures.pairingMessage("tv2c_status_bad_secret").payload
        let status = try PoloOuterMessage(serialized: badSecret)
        #expect(status.status == .badSecret)
    }

    @Test func clientPairingMessagesMatchTheFixtures() throws {
        let alpha = try Hex.bytes(AndroidTVFixtures.vector("telemote_client__shield_style_tv").secretHex)
        let expected = [
            "c2tv_pairing_request": PairingHandshake.request(clientName: "Telemote"),
            "c2tv_options": PoloOuterMessage.options(),
            "c2tv_configuration": PoloOuterMessage.configuration(),
            "c2tv_secret": PoloOuterMessage.secret(alpha),
        ]
        for (id, message) in expected {
            #expect(try Hex.string(message.serialized) == AndroidTVFixtures.pairingMessage(id).payloadHex, "\(id)")
        }
    }

    @Test func clientControlMessagesMatchTheFixtures() throws {
        let expected: [String: RemoteMessage] = try [
            "c2tv_key_dpad_up_short": CommandEncoder.keyInject(19, .short),
            "c2tv_key_dpad_center_start_long": CommandEncoder.keyInject(23, .startLong),
            "c2tv_key_dpad_center_end_long": CommandEncoder.keyInject(23, .endLong),
            "c2tv_key_power_short": CommandEncoder.keyInject(AndroidKeyCode.power, .short),
            "c2tv_app_link_https": CommandEncoder.appLink(
                id: "com.google.android.youtube.tv",
                deepLink: "https://www.youtube.com/results?search_query=telemote"
            ),
            "c2tv_app_link_market": CommandEncoder.appLink(id: "com.google.android.youtube.tv", deepLink: nil),
            "c2tv_ping_response_negative": RemoteMessage(pingResponse: RemotePingResponse(val1: -1)),
        ]
        for (id, message) in expected {
            #expect(try Hex.string(message.serialized) == AndroidTVFixtures.controlMessage(id).payloadHex, "\(id)")
        }
    }

    @Test func keyTableMatchesTheFixture() throws {
        let file = try AndroidTVFixtures.decode(KeyFile.self, "control/keys.json")
        #expect(file.count == 68)
        #expect(file.keys.count == 68)
        for key in file.keys {
            let short = Framing.frame(CommandEncoder.keyInject(key.code, .short).serialized)
            let start = Framing.frame(CommandEncoder.keyInject(key.code, .startLong).serialized)
            let end = Framing.frame(CommandEncoder.keyInject(key.code, .endLong).serialized)
            #expect(Hex.string(short) == key.shortFrameHex, "\(key.key)")
            #expect(Hex.string(start) == key.startLongFrameHex, "\(key.key)")
            #expect(Hex.string(end) == key.endLongFrameHex, "\(key.key)")
        }
        let tvKeys = Set(file.keys.map(\.code))
        for remoteKey in AndroidKeyCode.supportedKeys {
            let code = try #require(AndroidKeyCode.code(for: remoteKey))
            #expect(tvKeys.contains(code), "\(remoteKey) maps to a code outside TvKeys.h")
        }
        #expect(tvKeys.contains(AndroidKeyCode.enter))
        #expect(tvKeys.contains(AndroidKeyCode.delete))
        #expect(AndroidKeyCode.supportedKeys.count == 46)
    }

    @Test func aRealSizeVoiceChunkHasTheFixtureFrame() {
        let samples = [UInt8](repeating: 0, count: 20_480)
        let message = RemoteMessage(voicePayload: RemoteVoicePayload(sessionID: 1, samples: samples))
        let frame = Framing.frame(message.serialized)
        #expect(frame.count == 20_494)
        #expect(Hex.string(frame.prefix(16)) == "8ba001fa0186a00108011280a0010000")
        #expect(Hex.string(Hashing.sha256(frame)).hasPrefix("b6b58cb47b3c1b3af31294e40191c00d"))
    }
}
