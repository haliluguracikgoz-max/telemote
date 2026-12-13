import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import TransportTesting

@testable import LGWebOS

@Suite("SSAP codec", .timeLimit(.minutes(1)))
struct SSAPCodecTests {
    /// Fixture files with frames on the main socket.
    static let frameFiles = [
        "handshake.json",
        "ssap-apps.json",
        "ssap-audio.json",
        "ssap-ime.json",
        "ssap-power.json",
        "ssap-system.json",
        "ssap-tv.json",
        "pointer.json",
        "subscriptions.json",
        "errors.json",
    ]

    /// Every frame one side sent on the main socket in the fixtures, labelled with its case.
    static func mainFrames(from side: String) throws -> [(label: String, frame: FixtureJSON)] {
        var frames: [(label: String, frame: FixtureJSON)] = []
        for file in frameFiles {
            for fixtureCase in try LGFixtures.cases(file) {
                let name = fixtureCase["name"]?.stringValue ?? "?"
                for step in fixtureCase["steps"]?.arrayValue ?? [] {
                    guard step["from"]?.stringValue == side, (step["on"]?.stringValue ?? "main") == "main",
                        let frame = step["json"]
                    else { continue }
                    frames.append((label: "\(file): \(name)", frame: frame))
                }
            }
        }
        return frames
    }

    static func kind(_ inbound: SSAPInbound) -> String {
        switch inbound {
        case .hello: "hello"
        case .response: "response"
        case .registered: "registered"
        case .error: "error"
        case .invalid: "invalid"
        case .ignored: "ignored"
        }
    }

    /// A fixture id as the codec reports it: numbers become their decimal text.
    static func idText(_ value: FixtureJSON?) -> String? {
        if let text = value?.stringValue {
            return text
        }
        return value?.intValue.map { String($0) }
    }

    @Test func decodesEveryTVFrameInTheFixtures() throws {
        let frames = try Self.mainFrames(from: "tv")
        #expect(frames.count >= 120)
        for (label, frame) in frames {
            let inbound = try SSAPCodec.decode(frame.jsonText)
            #expect(Self.kind(inbound) == frame["type"]?.stringValue, "\(label)")
            #expect(inbound.testID == Self.idText(frame["id"]), "\(label)")
        }
    }

    @Test func encodesHelloAndRegisterLikeTheFixtures() throws {
        let hello = try #require(FixtureJSON(parsing: try SSAPCodec.hello(id: LGLink.helloID)))
        #expect(try hello == LGFixtures.request("handshake.json", "hello.webos26"))
        let prompt = try #require(FixtureJSON(parsing: try SSAPCodec.register(id: LGLink.registerID, clientKey: nil)))
        #expect(try prompt == LGFixtures.request("handshake.json", "register.prompt-accepted"))
        let reuse = try #require(
            FixtureJSON(parsing: try SSAPCodec.register(id: LGLink.registerID, clientKey: LGFixtures.clientKey))
        )
        #expect(try reuse == LGFixtures.request("handshake.json", "register.client-key-reuse"))
    }

    @Test func registersWithTheUnsignedManifest() throws {
        let manifest = try #require(try LGFixtures.file("manifest.json")["manifest"])
        let frame = try #require(FixtureJSON(parsing: try SSAPCodec.register(id: LGLink.registerID, clientKey: nil)))
        #expect(frame["payload"]?["manifest"] == manifest)
        #expect(manifest["signed"] == nil)
        #expect(manifest["signatures"] == nil)
    }

    @Test func encodesEveryFixtureRequest() throws {
        let requests = try Self.mainFrames(from: "client").filter {
            ["request", "subscribe"].contains($0.frame["type"]?.stringValue ?? "")
        }
        #expect(requests.count >= 70)
        for (label, frame) in requests {
            // Captures from other clients have numeric ids; ours are always text.
            let id = try #require(Self.idText(frame["id"]), "\(label)")
            let uri = try #require(frame["uri"]?.stringValue, "\(label)")
            let payload = try frame.payloadObject()
            let text: String
            if frame["type"]?.stringValue == "subscribe" {
                text = try SSAPCodec.subscribe(id: id, uri: uri, payload: payload)
            } else {
                text = try SSAPCodec.request(id: id, uri: uri, payload: payload)
            }
            let encoded = try #require(FixtureJSON(parsing: text), "\(label)")
            #expect(encoded.removing("id") == frame.removing("id"), "\(label)")
            #expect(encoded["id"]?.stringValue == id, "\(label)")
        }
    }

    @Test func encodesUnsubscribeWithoutPayload() throws {
        let fixture = try #require(
            try LGFixtures.frames("subscriptions.json", "volume.updates", from: "client").first {
                $0["type"]?.stringValue == "unsubscribe"
            }
        )
        let frame = FixtureJSON(parsing: try SSAPCodec.unsubscribe(id: "90", uri: LGURI.getVolume))
        #expect(frame == fixture)
    }

    @Test func readsTheHelloOfEachProfile() throws {
        let webOS26 = LGHelloInfo(payload: try LGFixtures.replyPayload("handshake.json", "hello.webos26"))
        #expect(webOS26.deviceUUID == LGFixtures.deviceUUID)
        #expect(webOS26.releaseMajor == 11)
        let webOS6 = LGHelloInfo(payload: try LGFixtures.replyPayload("handshake.json", "hello.webos6"))
        #expect(webOS6.releaseMajor == 6)
        let legacy = LGHelloInfo(payload: try LGFixtures.replyPayload("handshake.json", "hello.legacy"))
        #expect(legacy.releaseMajor == 4)
        #expect(LGHelloInfo(payload: [:]) == LGHelloInfo(payload: ["deviceOSReleaseVersion": "beta"]))
    }

    @Test func splitsErrorStrings() throws {
        let prevent = try error("400.prevent-registering")
        #expect(prevent.code == 400)
        #expect(prevent.message == "prevent registering your device with TV")
        let permissions = try error("401.insufficient-permissions")
        #expect(permissions.code == 401)
        #expect(!permissions.isNotRegistered)
        #expect(permissions.requestFailure == .unsupported)
        let notRegistered = try error("401.not-registered")
        #expect(notRegistered.isNotRegistered)
        #expect(notRegistered.requestFailure == .unauthorized)
        #expect(try error("403.cancelled").message == "cancelled")
        #expect(try error("403.blacklisted").code == 403)
        #expect(try error("404.no-such-service").requestFailure == .unsupported)
        let details = try error("500.application-error.details")
        #expect(details.code == 500)
        #expect(details.serviceErrorCode == "-102")
        #expect(details.requestFailure == .protocolViolation("SSAP request failed"))
        #expect(try error("500.application-error.numeric-code").serviceErrorCode == "-1")
        #expect(SSAPError(errorString: "").code == nil)
        #expect(SSAPError(errorString: "cancelled").message == "cancelled")
        #expect(SSAPError(errorString: "999 odd").code == nil)
        #expect(SSAPError(errorString: String(repeating: "x", count: 1_000)).message.count == 256)
    }

    @Test func numericIDsBecomeText() throws {
        let notRegistered = try SSAPCodec.decode(try LGFixtures.reply("errors.json", "401.not-registered").jsonText)
        #expect(notRegistered.testID == "0")
        let push = try LGFixtures.reply("ssap-audio.json", "getVolume.setVolume-push-capture")
        #expect(try SSAPCodec.decode(push.jsonText).testID == "5")
        #expect(throws: TVError.self) {
            try SSAPCodec.decode(#"{"type":"response","id":1.5,"payload":{}}"#)
        }
        let long = String(repeating: "7", count: 65)
        #expect(throws: TVError.self) {
            try SSAPCodec.decode(#"{"type":"response","id":"\#(long)","payload":{}}"#)
        }
    }

    @Test func outcomesFollowReturnValue() throws {
        let failed = try SSAPCodec.decode(try LGFixtures.reply("errors.json", "response.returnValue-false").jsonText)
        guard case .failure(let error) = failed.outcome else {
            Issue.record("returnValue false is a failure")
            return
        }
        #expect(error.payload["errorText"] == "example failure")
        let ok = try SSAPCodec.decode(#"{"type":"response","id":"3","payload":{"returnValue":true}}"#)
        #expect(ok.outcome == .success(["returnValue": true]))
        let reuse = try LGFixtures.reply("handshake.json", "register.client-key-reuse")
        let registered = try SSAPCodec.decode(reuse.jsonText)
        #expect(registered.outcome == .success(["client-key": .string(LGFixtures.clientKey)]))
        let withoutID = try SSAPCodec.decode(try LGFixtures.reply("errors.json", "error.without-id").jsonText)
        #expect(withoutID.testID == nil)
        #expect(Self.kind(withoutID) == "error")
        #expect(try SSAPCodec.decode(#"{"type":"response","payload":{}}"#) == .ignored)
        #expect(try SSAPCodec.decode(#"{"type":"pong","id":"1"}"#) == .ignored)
    }

    private func error(_ name: String) throws -> SSAPError {
        let inbound = try SSAPCodec.decode(try LGFixtures.reply("errors.json", name).jsonText)
        guard case .error(_, let error) = inbound else {
            Issue.record("\(name) is not an error frame")
            return SSAPError(code: nil, message: "")
        }
        return error
    }
}
