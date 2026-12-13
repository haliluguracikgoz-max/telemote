import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import SamsungTizen

/// Every `ws-*` fixture (sessions recorded against the mock TV).
let samsungSessionFixtures = [
    "ws-app-icon", "ws-app-launch", "ws-app-launch-no-ack", "ws-app-launch-unknown", "ws-app-list",
    "ws-app-list-ignored", "ws-closed-before-connect", "ws-connect-port8001", "ws-connect-pre-event-flood",
    "ws-connect-pre-events", "ws-connect-token-new", "ws-connect-token-numeric", "ws-connect-token-reuse",
    "ws-connect-token-rotated", "ws-error-encrypted-tv", "ws-error-unknown-method", "ws-keys", "ws-ping",
    "ws-pointer", "ws-power-frame", "ws-power-off", "ws-power-on-network-standby", "ws-text-input",
    "ws-timeout-instant", "ws-timeout-prompt", "ws-unauthorized-deny", "ws-unauthorized-port8001",
    "ws-unauthorized-remembered", "ws-unsolicited-events",
]

@Suite("Samsung device info", .timeLimit(.minutes(1)))
struct SamsungDeviceInfoTests {
    static let fixtures = [
        "rest-device-info-2015-unsupported", "rest-device-info-2016", "rest-device-info-2017",
        "rest-device-info-2020", "rest-device-info-2020-standby", "rest-device-info-frame-2022",
    ]

    @Test(arguments: fixtures)
    func decodesTheFixture(_ name: String) throws {
        let expect = try #require(try SamsungFixtures.load(name)["expect"])
        let info = try SamsungDeviceInfo.parse(SamsungFixtures.infoBody(name))
        let isSupport: JSONValue = info.isSupport.map(JSONValue.object) ?? .null
        #expect(info.isSupported == expect["supported"]?.boolValue)
        #expect(info.unsupportedReason?.rawValue == expect["unsupportedReason"]?.stringValue)
        #expect(info.modelYear == expect["modelYear"]?.intValue)
        #expect(info.supportsTokenAuth == expect["tokenAuth"]?.boolValue)
        #expect(info.powerState?.rawValue == expect["powerState"]?.stringValue)
        #expect(info.isFrameTV == expect["frameTV"]?.boolValue)
        #expect(info.supportsTouchPad == expect["touchPad"]?.boolValue)
        #expect(info.wakeOnLANAddress?.description.lowercased() == expect["wolMac"]?.stringValue)
        #expect(isSupport == expect["isSupport"])
        #expect(info.name == expect["displayName"]?.stringValue)
        #expect(info.deviceID == expect["deviceId"]?.stringValue)
    }

    @Test(arguments: fixtures)
    func picksTheRemoteChannel(_ name: String) throws {
        let remote = try SamsungFixtures.load(name)["expect"]?["remote"]
        let info = try SamsungDeviceInfo.parse(SamsungFixtures.infoBody(name))
        let channels = SamsungChannel.candidates(for: info)
        switch remote?["scheme"]?.stringValue ?? "" {
        case "wss":
            #expect(channels == [.secure, .plain])
            #expect(remote?["port"]?.intValue == SamsungMessages.securePort)
        case "ws":
            #expect(channels == [.plain])
            #expect(remote?["port"]?.intValue == SamsungMessages.plainPort)
        default:
            #expect(channels.isEmpty)
        }
    }

    @Test func rejectsOtherDevices() {
        let body = Data(#"{"device":{"type":"Roku Streaming Player"},"type":"Roku"}"#.utf8)
        #expect(throws: TVError.protocolViolation("Not a Samsung TV")) {
            try SamsungDeviceInfo.parse(body)
        }
    }

    @Test func rejectsOversizedAndMalformedBodies() {
        let oversized = Data(repeating: UInt8(ascii: " "), count: SamsungDeviceInfo.maximumBodyBytes + 1)
        for body in [oversized, Data("not json".utf8), Data("[]".utf8), Data(#"{"device":1}"#.utf8), Data()] {
            #expect(throws: TVError.self) {
                try SamsungDeviceInfo.parse(body)
            }
        }
    }

    @Test func readsTheModelYearAndTheEncryptedSeries() {
        #expect(SamsungDeviceInfo.modelYear(fromModel: "16_JAZZL_UHD_BASIC") == 2016)
        #expect(SamsungDeviceInfo.modelYear(fromModel: "20_MUSEL_UHD") == 2020)
        #expect(SamsungDeviceInfo.modelYear(fromModel: "X0_BAD") == nil)
        #expect(SamsungDeviceInfo.modelYear(fromModel: "2020") == nil)
        #expect(SamsungDeviceInfo.modelYear(fromModel: nil) == nil)
        #expect(SamsungDeviceInfo.needsEncryptedPairing("UE48JU6400"))
        #expect(SamsungDeviceInfo.needsEncryptedPairing("UE40H6200"))
        #expect(!SamsungDeviceInfo.needsEncryptedPairing("QE55Q80TATXXU"))
        #expect(!SamsungDeviceInfo.needsEncryptedPairing("UE4"))
        #expect(!SamsungDeviceInfo.needsEncryptedPairing(nil))
    }

    @Test func namesAndIDsFromTheTVAreSafeToStore() {
        let disguised = "  [TV] Living\nroom\u{202E}  "
        #expect(SamsungDeviceInfo.displayText(disguised, maximumLength: 100) == "[TV] Living room")
        #expect(SamsungDeviceInfo.displayText("\u{0007}\u{200F}", maximumLength: 100) == nil)
        #expect(SamsungDeviceInfo.displayText(String(repeating: "a", count: 300), maximumLength: 40)?.count == 40)
        #expect(SamsungDeviceInfo.displayText(nil, maximumLength: 40) == nil)
        let uuid = "3f688ac0-3687-4145-b4ff-da4c40c6eb6d"
        #expect(SamsungDeviceInfo.uuid("uuid:" + uuid.uppercased()) == uuid)
        #expect(SamsungDeviceInfo.uuid(uuid) == uuid)
        #expect(SamsungDeviceInfo.uuid("uuid:not a uuid") == nil)
        #expect(SamsungDeviceInfo.uuid(nil) == nil)
    }
}

@Suite("Samsung keys", .timeLimit(.minutes(1)))
struct SamsungKeyTests {
    /// `keys.json` names that differ from the `RemoteKey` raw values.
    static let aliases: [String: RemoteKey] = ["ok": .select, "source": .input]

    @Test func mapsExactlyTheVerifiedFixtureKeys() throws {
        var verified: [RemoteKey: String] = [:]
        for entry in try SamsungFixtures.load("keys")["canonical"]?.arrayValue ?? [] {
            guard entry["evidence"]?.stringValue == "V2", let name = entry["remoteKey"]?.stringValue,
                let key = Self.aliases[name] ?? RemoteKey(rawValue: name), let code = entry["key"]?.stringValue
            else { continue }
            verified[key] = code
        }
        #expect(verified.count > 20)
        for key in RemoteKey.allCases {
            #expect(SamsungKeys.code(for: key) == verified[key], "\(key)")
        }
        #expect(SamsungKeys.supported == Set(verified.keys))
    }
}

@Suite("Samsung messages", .timeLimit(.minutes(1)))
struct SamsungMessageTests {
    @Test(arguments: samsungSessionFixtures)
    func appFramesMatchTheEncoders(_ name: String) throws {
        for text in try SamsungFixtures.frames(SamsungFixtures.load(name), from: "app") {
            let frame = try #require(SamsungFixtures.json(text))
            guard let encoded = try Self.encode(like: frame) else { continue }
            #expect(SamsungFixtures.json(encoded) == frame, "\(name): \(text)")
        }
    }

    @Test(arguments: samsungSessionFixtures)
    func channelURLsMatchTheFixtures(_ name: String) throws {
        let connection = try #require(try SamsungFixtures.load(name)["connection"])
        var query: [String: String] = [:]
        for pair in connection["query"]?.arrayValue ?? [] {
            if let key = pair[0]?.stringValue, let value = pair[1]?.stringValue {
                query[key] = value
            }
        }
        let clientName = try #require(SamsungEvent.decodeBase64UTF8(query["name"]))
        let url = SamsungMessages.channelURL(
            host: SamsungTestTV.host,
            secure: connection["scheme"]?.stringValue == "wss",
            clientName: clientName,
            token: query["token"]
        )
        let expected = connection["url"]?.stringValue?.replacingOccurrences(of: "{host}", with: SamsungTestTV.host)
        #expect(url?.absoluteString == expected)
    }

    @Test func theTokenGoesOnlyToTheSecurePort() {
        let plain = SamsungMessages.channelURL(host: "10.0.0.2", secure: false, clientName: "Telemote", token: "1")
        let expected = "ws://10.0.0.2:8001/api/v2/channels/samsung.remote.control?name=VGVsZW1vdGU%3D"
        #expect(plain?.absoluteString == expected)
        #expect(SamsungMessages.channelURL(host: "evil.com/x", secure: true, clientName: "a", token: nil) == nil)
        #expect(SamsungMessages.percentEncoded("a+b/c=d&e f~") == "a%2Bb%2Fc%3Dd%26e%20f~")
        #expect(SamsungMessages.deviceInfoURL(host: "10.0.0.2")?.absoluteString == "http://10.0.0.2:8001/api/v2/")
    }

    @Test func textEncodingMatchesTheFixture() throws {
        for entry in try SamsungFixtures.load("ws-text-input")["encodingCases"]?.arrayValue ?? [] {
            let text = try #require(entry["text"]?.stringValue)
            let base64 = try #require(entry["base64"]?.stringValue)
            #expect(SamsungMessages.base64(text) == base64)
            #expect(SamsungEvent.decodeBase64UTF8(base64) == text)
        }
    }

    /// What the adapter's encoder makes for the message `frame` describes; nil for messages the
    /// adapter never sends (icons, unknown methods).
    static func encode(like frame: JSONValue) throws -> String? {
        let params = frame["params"]
        let method = frame["method"]?.stringValue ?? ""
        let kind = params?["TypeOfRemote"]?.stringValue ?? params?["event"]?.stringValue ?? ""
        switch (method, kind) {
        case ("ms.remote.control", "SendRemoteKey"):
            let command = try #require(SamsungKeyCommand(rawValue: params?["Cmd"]?.stringValue ?? ""))
            return try SamsungMessages.key(params?["DataOfCmd"]?.stringValue ?? "", command)
        case ("ms.remote.control", "SendInputString"):
            let text = try #require(SamsungEvent.decodeBase64UTF8(params?["Cmd"]?.stringValue))
            return try SamsungMessages.inputString(text)
        case ("ms.remote.control", "SendInputEnd"):
            return try SamsungMessages.inputEnd()
        case ("ms.remote.control", "ProcessMouseDevice"):
            guard params?["Cmd"]?.stringValue == "Move" else { return try SamsungMessages.pointerClick() }
            let position = params?["Position"]
            return try SamsungMessages.pointerMove(dx: position?["x"]?.intValue ?? 0, dy: position?["y"]?.intValue ?? 0)
        case ("ms.channel.emit", "custom.remote.textReceived"):
            return try SamsungMessages.textReceived()
        case ("ms.channel.emit", SamsungEvent.installedAppsEvent):
            return try SamsungMessages.installedAppsRequest()
        case ("ms.channel.emit", SamsungEvent.launchEvent):
            let data = params?["data"]
            let type = try #require(SamsungLaunchType(rawValue: data?["action_type"]?.stringValue ?? ""))
            return try SamsungMessages.launch(
                appID: data?["appId"]?.stringValue ?? "",
                type: type,
                metaTag: data?["metaTag"]?.stringValue ?? ""
            )
        default:
            return nil
        }
    }
}

@Suite("Samsung Wake-on-LAN", .timeLimit(.minutes(1)))
struct SamsungWakeOnLANTests {
    @Test func parsesMACsAndBuildsTheFixturePackets() throws {
        let fixture = try SamsungFixtures.load("wol-magic-packet")
        let cases = fixture["cases"]?.arrayValue ?? []
        #expect(cases.count > 5)
        for entry in cases {
            let id = entry["id"]?.stringValue ?? ""
            let mac = SamsungWakeOnLAN.parseMAC(entry["mac"]?.stringValue ?? "")
            #expect(mac?.description.lowercased() == entry["canonical"]?.stringValue, "\(id)")
            if let mac, let packetHex = entry["packetHex"]?.stringValue {
                let packet = try Fixtures.bytes(hex: packetHex)
                #expect(WakeOnLAN.magicPacket(for: mac) == packet, "\(id)")
            }
        }
        #expect(fixture["send"]?["repeat"]?.intValue == SamsungWakeOnLAN.repeatCount)
        #expect(fixture["send"]?["intervalMs"]?.intValue == 100)
        #expect(SamsungWakeOnLAN.interval == .milliseconds(100))
    }

    @Test func toleratesSurroundingWhitespaceOnly() {
        #expect(SamsungWakeOnLAN.parseMAC("  02:00:00:12:34:56\n")?.description == "02:00:00:12:34:56")
        #expect(SamsungWakeOnLAN.parseMAC("02:00:00:12:34:5") == nil)
        #expect(SamsungWakeOnLAN.parseMAC("02.00.00.12.34.56") == nil)
        #expect(SamsungWakeOnLAN.parseMAC("0200001234567") == nil)
    }
}

@Suite("Samsung pairing rules", .timeLimit(.minutes(1)))
struct SamsungPairingRuleTests {
    @Test func tokenActions() {
        #expect(SamsungTokenAction(received: nil, stored: nil) == SamsungTokenAction.none)
        #expect(SamsungTokenAction(received: nil, stored: "1") == .keep)
        #expect(SamsungTokenAction(received: "1", stored: nil) == .store("1"))
        #expect(SamsungTokenAction(received: "1", stored: "1") == .keep)
        #expect(SamsungTokenAction(received: "2", stored: "1") == .replace("2"))
        #expect(SamsungTokenAction.replace("2").apply(to: "1") == "2")
        #expect(SamsungTokenAction.keep.apply(to: "1") == "1")
        #expect(SamsungTokenAction.none.apply(to: nil) == nil)
    }

    @Test func onlyTransportFailuresWithoutAStoredTokenFallBackToPort8001() {
        for error in [TVError.unreachable, .connectionRefused, .timedOut, .protocolViolation("TLS handshake failed")] {
            #expect(SamsungChannel.allowsPlainFallback(after: error, hasStoredToken: false))
            // Port 8001 takes no token: a 2018+ set would show its prompt there (#21).
            #expect(!SamsungChannel.allowsPlainFallback(after: error, hasStoredToken: true))
        }
        for error in [TVError.certificateChanged, .untrustedHost, .pairingRejected, .pairingTimedOut, .cancelled] {
            #expect(!SamsungChannel.allowsPlainFallback(after: error, hasStoredToken: false))
        }
        let answer = TVError.protocolViolation("No pairing result")
        #expect(!SamsungChannel.allowsPlainFallback(after: answer, hasStoredToken: false))
    }

    @Test func pairingResultsOfAFirstPairing() throws {
        #expect(try SamsungHandshake.token(from: .connected(token: "1"), paired: false, promptShown: true) == "1")
        #expect(throws: TVError.pairingRejected) {
            try SamsungHandshake.token(from: .denied, paired: false, promptShown: true)
        }
        for promptShown in [false, true] {
            #expect(throws: TVError.pairingTimedOut) {
                try SamsungHandshake.token(from: .timedOut, paired: false, promptShown: promptShown)
            }
        }
        #expect(throws: TVError.protocolViolation("No pairing result")) {
            try SamsungHandshake.token(from: .gaveUp, paired: false, promptShown: false)
        }
        #expect(SamsungHandshake.closedBeforeResult(paired: false) == .pairingRejected)
    }

    /// Only a refusal or an unanswered prompt ends the pairing of a TV we paired with (#21).
    @Test func pairingResultsOfAPairedTV() throws {
        #expect(try SamsungHandshake.token(from: .connected(token: nil), paired: true, promptShown: true) == nil)
        #expect(throws: TVError.unauthorized) {
            try SamsungHandshake.token(from: .denied, paired: true, promptShown: false)
        }
        #expect(throws: TVError.timedOut) {
            try SamsungHandshake.token(from: .timedOut, paired: true, promptShown: false)
        }
        #expect(throws: TVError.pairingTimedOut) {
            try SamsungHandshake.token(from: .timedOut, paired: true, promptShown: true)
        }
        let closed = SamsungHandshake.closedBeforeResult(paired: true)
        #expect(closed == .protocolViolation("Closed before the pairing result"))
    }

    @Test func failedConnectionsMapToStates() {
        #expect(SamsungTizenController.connectionState(after: .cancelled) == .disconnected)
        #expect(SamsungTizenController.connectionState(after: .timedOut) == .asleep)
        #expect(SamsungTizenController.connectionState(after: .unreachable) == .asleep)
        #expect(SamsungTizenController.connectionState(after: .pairingRejected) == .failed(.pairingRejected))
    }

    @Test func pointerDeltasAreWholeClampedPixels() {
        #expect(SamsungTizenController.pointerDelta(2.4) == 2)
        #expect(SamsungTizenController.pointerDelta(-2.6) == -3)
        #expect(SamsungTizenController.pointerDelta(1e9) == 10_000)
        #expect(SamsungTizenController.pointerDelta(-.infinity) == nil)
        #expect(SamsungTizenController.pointerDelta(.nan) == nil)
    }
}
