import Foundation
import RemoteCore
import Testing
import Transport

@testable import RokuECP

/// Replays every case of `shared/protocol-fixtures/roku/manifest.json`. The mock TV's self-test
/// checks the same cases against the reference client (`tools/mock-tvs/roku/lib/reference.mjs`),
/// so the adapter parses, classifies and encodes exactly like it.
@Suite struct RokuFixtureReplayTests {
    @Test func manifestLoads() throws {
        let manifest = try RokuFixtures.manifest()
        #expect(manifest.formatVersion == 1)
        #expect(manifest.brand == "roku")
        #expect(manifest.http.count >= 65)
        #expect(manifest.parsing.count >= 45)
        #expect(manifest.encoding.count >= 20)
    }

    @Test("Parsing case", arguments: RokuFixtures.parsingCases)
    func parsingCase(_ fixture: ParsingFixture) throws {
        let body = try fixture.bodyData()
        let expected = try ParsedValue.expected(fixture.parser, in: fixture.expect)
        do {
            let parsed = try ParsedValue.parse(fixture.parser, body)
            #expect(fixture.expect.result == "accept", "accepted, but the reference rejects it")
            if let expected {
                #expect(parsed == expected)
            }
        } catch let error as TVError {
            #expect(fixture.expect.result == "reject", "rejected (\(error)), but the reference accepts it")
            #expect(error.isProtocolViolation)
        }
    }

    @Test("HTTP case", arguments: RokuFixtures.httpCases)
    func httpCase(_ fixture: HTTPFixture) throws {
        guard let response = try fixture.httpResponse() else {
            #expect(fixture.expect.outcome == ECPOutcome.unreachable.rawValue)
            return
        }
        let outcome = ECPOutcome.classify(status: response.status, body: response.body)
        #expect(outcome.rawValue == fixture.expect.outcome)
        #expect((outcome.error == nil) == (outcome == .ok))
        guard let parser = fixture.parser, let expected = try ParsedValue.expected(parser, in: fixture.expect) else {
            return
        }
        let parsed = try ParsedValue.parse(parser, response.body)
        #expect(parsed == expected)
    }

    @Test("Encoding case", arguments: RokuFixtures.encodingCases)
    func encodingCase(_ fixture: EncodingFixture) throws {
        switch fixture.kind {
        case "key":
            let actions: [KeyAction] = [.tap, .down, .up]
            let action = try #require(actions.first { ECPTarget.command(for: $0) == fixture.action })
            let key = try #require(fixture.key)
            #expect([ECPTarget.key(key, action)] == fixture.expect.targets)
        case "text":
            let text = try #require(fixture.text)
            #expect(ECPTarget.literals(text) == fixture.expect.targets)
        case "launch":
            let appID = try #require(fixture.appId)
            let parameters = (fixture.params ?? []).compactMap { pair in
                pair.count == 2 ? ECPParameter(name: pair[0], value: pair[1]) : nil
            }
            #expect([ECPTarget.launch(appID, parameters: parameters)] == fixture.expect.targets)
        case "icon":
            let appID = try #require(fixture.appId)
            #expect([ECPTarget.icon(appID)] == fixture.expect.targets)
        case "magicPacket":
            // The app wakes the TV with Transport's packet (the adapter sends none itself).
            let mac = try #require(MACAddress(fixture.mac ?? ""))
            #expect(WakeOnLAN.magicPacket(for: mac).base64EncodedString() == fixture.expect.packetBase64)
        default:
            Issue.record("Unknown encoding kind \(fixture.kind)")
        }
    }

    @Test func deepLinksBecomeLaunchParameters() throws {
        let reserved = "contentId=s1%3Ae2%20%26%20more%2Fx%3Fy%3Dz&mediaType=series"
        let parameters = try #require(ECPTarget.launchParameters(deepLink: reserved))
        let expected = [
            ECPParameter(name: "contentId", value: "s1:e2 & more/x?y=z"),
            ECPParameter(name: "mediaType", value: "series"),
        ]
        #expect(parameters == expected)
        // The deep-link-reserved fixture's target, built from the deep link.
        #expect(ECPTarget.launch("12", parameters: parameters) == "/launch/12?" + reserved)
        func contentID(_ value: String) -> [ECPParameter] {
            [ECPParameter(name: "contentId", value: value)]
        }
        #expect(ECPTarget.launchParameters(deepLink: "?contentId=abc") == contentID("abc"))
        #expect(ECPTarget.launchParameters(deepLink: "a1b2c3") == contentID("a1b2c3"))
        // An invalid escape is kept as typed.
        #expect(ECPTarget.launchParameters(deepLink: "contentId=100%") == contentID("100%"))
        #expect(ECPTarget.launchParameters(deepLink: nil)?.isEmpty == true)
        #expect(ECPTarget.launchParameters(deepLink: "")?.isEmpty == true)
        #expect(ECPTarget.launchParameters(deepLink: "=x") == nil)
        #expect(ECPTarget.launchParameters(deepLink: Array(repeating: "a=1", count: 17).joined(separator: "&")) == nil)
        #expect(ECPTarget.launchParameters(deepLink: String(repeating: "a", count: 2_049)) == nil)
    }
}

/// Parser and classifier details beyond the fixtures.
@Suite struct ECPParsingTests {
    private func deviceInfo(_ inner: String) -> Data {
        Data("<device-info>\(inner)</device-info>".utf8)
    }

    @Test func nestingIsLimitedTo64Levels() throws {
        // The root is level 1: 63 nested elements reach the limit, 64 pass it.
        let allowed = deviceInfo(String(repeating: "<a>", count: 63) + String(repeating: "</a>", count: 63))
        _ = try ECPParser.deviceInfo(allowed)
        let tooDeep = deviceInfo(String(repeating: "<a>", count: 64) + String(repeating: "</a>", count: 64))
        #expect(throws: TVError.self) { try ECPParser.deviceInfo(tooDeep) }
        // Self-closing elements open no level.
        let selfClosing = String(repeating: "<a>", count: 63) + "<b/>" + String(repeating: "</a>", count: 63)
        _ = try ECPParser.deviceInfo(deviceInfo(selfClosing))
    }

    @Test func entitiesFollowTheXMLRules() throws {
        let decoded = try ECPXML.parse(Data("<a>&amp;&lt;&gt;&quot;&apos;&#65;&#x1F600;&#x10FFFF;</a>".utf8))
        #expect(decoded.text == "&<>\"'A\u{1F600}\u{10FFFF}")
        for body in ["<a>&#xD800;</a>", "<a>&#X41;</a>", "<a>&#x110000;</a>", "<a>&#0;</a>", "<a>&abcdefghijk;</a>"] {
            #expect(throws: TVError.self, "\(body)") { try ECPXML.parse(Data(body.utf8)) }
        }
    }

    @Test func textIsTrimmedWithJavaScriptWhitespace() throws {
        let name = "<user-device-name>\u{3000}\u{A0} Den \u{2028}</user-device-name>"
        let info = try ECPParser.deviceInfo(deviceInfo(name))
        #expect(info.displayName == "Den")
        #expect(ECPText.trimmed("\u{FEFF}\t x \u{205F}") == "x")
        #expect(ECPText.trimmed(" \n ").isEmpty)
    }

    @Test func valuesAreReadDefensively() {
        #expect(ECPValue.integer("-15") == -15)
        #expect(ECPValue.integer("+15") == nil)
        #expect(ECPValue.integer("1234567890123456") == nil)
        #expect(ECPValue.milliseconds("6916 MS") == 6_916)
        #expect(ECPValue.milliseconds("-1") == nil)
        #expect(ECPValue.mac("02-1A-2B-3C-4D-5E") == "02:1a:2b:3c:4d:5e")
        #expect(ECPValue.mac("02:1a-2b:3c:4d:5e") == nil)
        #expect(ECPValue.bool(" TRUE ") == true)
        #expect(ECPValue.bool("yes") == nil)
    }

    @Test func limitedModeMarkerMatchesAnyCase() {
        let shouted = Data("ECP COMMAND NOT ALLOWED IN LIMITED MODE.".utf8)
        #expect(ECPOutcome.classify(status: 403, body: shouted) == .limitedMode)
        #expect(ECPOutcome.classify(status: 403, body: Data("Limited".utf8)) == .forbidden)
        #expect(ECPOutcome.classify(status: 500, body: Data()) == .otherError)
        #expect(ECPOutcome.classify(status: 204, body: Data()) == .ok)
    }

    @Test func iconsAreRecognizedByContent() {
        #expect(ECPImage.isImage(Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00])))
        #expect(ECPImage.isImage(Data([0xFF, 0xD8, 0xFF, 0xE0])))
        #expect(ECPImage.isImage(Data("GIF89a".utf8)))
        #expect(ECPImage.isImage(Data("RIFF\u{0}\u{0}\u{0}\u{0}WEBP".utf8)))
        #expect(!ECPImage.isImage(Data("<html></html>".utf8)))
        #expect(!ECPImage.isImage(Data()))
    }

    @Test func controlModeAndVersionsAreRead() throws {
        #expect(RokuControlMode(settingValue: "Default") == .enabled)
        #expect(RokuControlMode(settingValue: "LIMITED") == .limited)
        #expect(RokuControlMode(settingValue: "something-new") == .unknown)
        #expect(RokuControlMode(settingValue: nil) == .unknown)
        let info = try ECPParser.deviceInfo(deviceInfo("<software-version>16.1.0</software-version>"))
        #expect(info.isSoftwareVersion(atLeast: 16, 1))
        #expect(!info.isSoftwareVersion(atLeast: 16, 2))
    }

    @Test func deviceInfoDescriptionHidesIdentifiers() throws {
        let body = try RokuFixtures.manifest().httpCase("device-info-tv").responseBody()
        let info = try ECPParser.deviceInfo(body)
        let mirrored = Mirror(reflecting: info).children.map { String(describing: $0.value) }.joined()
        for text in [String(describing: info), String(reflecting: info), mirrored] {
            for secret in ["X01900ABC123", "02:1a:2b:3c:4d:5e", "Living Room", "Oturma"] {
                #expect(!text.contains(secret))
            }
        }
    }
}
