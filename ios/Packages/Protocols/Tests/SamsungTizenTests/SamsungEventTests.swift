import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import SamsungTizen

/// What a TV message does once the session is open: the controller drops oversized and malformed
/// messages and ignores pairing events.
enum SessionEffect: Equatable {
    case ignored
    /// Over `SamsungEvent.maximumMessageBytes`.
    case rejected
    case event(SamsungEvent)

    init(_ text: String) {
        do {
            let event = try SamsungEvent.decode(text)
            switch event {
            case .connected, .unauthorized, .pairingTimedOut, .ignored:
                self = .ignored
            default:
                self = .event(event)
            }
        } catch {
            self = TVError(mapping: error) == SamsungEvent.messageTooLarge ? .rejected : .ignored
        }
    }
}

@Suite("Samsung event decoding", .timeLimit(.minutes(1)))
struct SamsungEventTests {
    @Test func fuzzPayloadsDecodeAsTheFixtureSays() throws {
        let cases = try SamsungFixtures.load("fuzz-payloads")["cases"]?.arrayValue ?? []
        #expect(cases.count > 60)
        for fuzzCase in cases {
            let id = fuzzCase["id"]?.stringValue ?? ""
            let text = SamsungFixtures.payload(fuzzCase)
            if let bytes = fuzzCase["expectedBytes"]?.intValue {
                #expect(text.utf8.count == bytes, "\(id)")
            }
            let expect = fuzzCase["expect"]
            var handshake = SamsungHandshake()
            let outcome = handshake.receive(.text(text))
            let effect = SessionEffect(text)
            switch (fuzzCase["context"]?.stringValue ?? "", expect?["result"]?.stringValue ?? "") {
            case (_, "any"):
                continue
            case ("handshake", let result):
                let expected = Self.outcome(result, token: expect?["token"]?.stringValue)
                #expect(outcome == expected, "\(id)")
            default:
                let expected = try Self.effect(expect)
                #expect(effect == expected, "\(id)")
            }
        }
    }

    @Test(arguments: samsungSessionFixtures)
    func handshakesFollowTheFixtures(_ name: String) throws {
        let fixture = try SamsungFixtures.load(name)
        let expect = fixture["expect"]
        var handshake = SamsungHandshake()
        var outcome: SamsungHandshake.Outcome?
        for frame in try SamsungFixtures.handshakeFrames(fixture) where outcome == nil {
            outcome = handshake.receive(.text(frame))
        }
        switch expect?["outcome"]?.stringValue ?? "" {
        case "denied":
            #expect(outcome == .denied)
        case "prompt-timeout":
            #expect(outcome == .timedOut)
        case "failed":
            #expect(outcome == .gaveUp)
        case "closed-before-connect":
            #expect(outcome == nil)
        default:
            guard case .connected(let token) = outcome else {
                Issue.record("\(name): no ms.channel.connect in the handshake")
                return
            }
            guard let action = expect?["token"]?["action"]?.stringValue else { return }
            let expected = Self.tokenAction(action, value: expect?["token"]?["value"]?.stringValue ?? "")
            #expect(SamsungTokenAction(received: token, stored: Self.queryToken(fixture)) == expected)
        }
    }

    @Test func touchEventsBeforeTheResultAreKept() throws {
        var handshake = SamsungHandshake()
        var outcome: SamsungHandshake.Outcome?
        for frame in try SamsungFixtures.handshakeFrames(SamsungFixtures.load("ws-connect-pre-events")) {
            outcome = handshake.receive(.text(frame))
        }
        #expect(outcome == .connected(token: SamsungTestTV.token))
        #expect(handshake.touchEnabled == false)
        #expect(handshake.skippedMessages == 3)
    }

    @Test func binaryAndEndlessNoiseEndTheHandshake() {
        var handshake = SamsungHandshake()
        var outcome = handshake.receive(.binary(Data([0x01, 0x02])))
        #expect(outcome == nil)
        for _ in 1..<SamsungHandshake.maximumSkippedMessages {
            outcome = handshake.receive(.text(#"{"event":"ms.channel.ready"}"#))
        }
        #expect(outcome == nil)
        outcome = handshake.receive(.text("{}"))
        #expect(outcome == .gaveUp)
    }

    @Test func tokensAreNormalised() {
        #expect(SamsungEvent.normalizedToken(.string("48213750")) == "48213750")
        #expect(SamsungEvent.normalizedToken(.number(48_213_750)) == "48213750")
        #expect(SamsungEvent.normalizedToken(.number(1e30)) == nil)
        #expect(SamsungEvent.normalizedToken(.number(-1)) == nil)
        #expect(SamsungEvent.normalizedToken(.string("")) == nil)
        #expect(SamsungEvent.normalizedToken(.string("48 13")) == nil)
        #expect(SamsungEvent.normalizedToken(.string(String(repeating: "7", count: 257))) == nil)
        #expect(SamsungEvent.normalizedToken(.bool(true)) == nil)
        #expect(SamsungEvent.normalizedToken(nil) == nil)
    }

    @Test func strictBase64() {
        #expect(SamsungEvent.decodeBase64UTF8("SGVsbG8=") == "Hello")
        #expect(SamsungEvent.decodeBase64UTF8("SGVsbG8") == nil)
        #expect(SamsungEvent.decodeBase64UTF8("SGVs=G8=") == nil)
        #expect(SamsungEvent.decodeBase64UTF8("SGV\nbG8=") == nil)
        #expect(SamsungEvent.decodeBase64UTF8("//79") == nil)
        // Canonical only: QR== has unused bits set (QQ== is "A"); a leading U+FEFF is kept.
        #expect(SamsungEvent.decodeBase64UTF8("QQ==") == "A")
        #expect(SamsungEvent.decodeBase64UTF8("QR==") == nil)
        #expect(SamsungEvent.decodeBase64UTF8("77u/SGk=") == "\u{FEFF}Hi")
        #expect(SamsungEvent.decodeBase64UTF8(nil) == nil)
    }

    /// The handshake outcome a fuzz case expects; nil keeps the handshake waiting ("ignore").
    static func outcome(_ result: String, token: String?) -> SamsungHandshake.Outcome? {
        switch result {
        case "connected": .connected(token: token)
        case "denied": .denied
        case "prompt-timeout": .timedOut
        default: nil
        }
    }

    static func effect(_ expect: JSONValue?) throws -> SessionEffect {
        switch expect?["result"]?.stringValue ?? "" {
        case "app-list":
            var apps: [SamsungApp] = []
            for entry in expect?["apps"]?.arrayValue ?? [] {
                let type = try #require(SamsungLaunchType(rawValue: entry["launchType"]?.stringValue ?? ""))
                let id = try #require(entry["appId"]?.stringValue)
                let name = try #require(entry["name"]?.stringValue)
                apps.append(SamsungApp(id: id, name: name, launchType: type))
            }
            return .event(.installedApps(apps))
        case "app-list-invalid":
            return .event(.invalidInstalledApps)
        case "launch-ack":
            return .event(.launchResult(expect?["ok"] == .bool(true)))
        case "error":
            return .event(.error(message: expect?["message"]?.stringValue))
        case "ime-update":
            return .event(.textInputUpdated(expect?["text"]?.stringValue ?? ""))
        case "reject-oversized":
            return .rejected
        default:
            return .ignored
        }
    }

    /// A fixture's `token.action` as a `SamsungTokenAction`.
    static func tokenAction(_ action: String, value: String) -> SamsungTokenAction {
        switch action {
        case "store": .store(value)
        case "replace": .replace(value)
        case "keep": .keep
        default: SamsungTokenAction.none
        }
    }

    /// The token the app sent in the fixture's channel URL.
    static func queryToken(_ fixture: JSONValue) -> String? {
        for pair in fixture["connection"]?["query"]?.arrayValue ?? [] where pair[0]?.stringValue == "token" {
            return pair[1]?.stringValue
        }
        return nil
    }
}

@Suite("Samsung fuzzing", .timeLimit(.minutes(1)))
struct SamsungFuzzTests {
    static let alphabet = Array(#"{}[]":,\0123456789eE+-.truefalsenull é€😀"#.unicodeScalars)

    /// Every TV frame of the session fixtures and every fuzz payload under 64 KiB.
    static func seeds() throws -> [String] {
        var seeds: [String] = []
        for name in samsungSessionFixtures {
            seeds += try SamsungFixtures.frames(SamsungFixtures.load(name), from: "tv")
        }
        for fuzzCase in try SamsungFixtures.load("fuzz-payloads")["cases"]?.arrayValue ?? [] {
            let text = SamsungFixtures.payload(fuzzCase)
            if text.utf8.count < 65_536 {
                seeds.append(text)
            }
        }
        return seeds
    }

    @Test func mutatedMessagesNeverCrashTheDecoders() throws {
        var random = SplitMix64(seed: 0x5A4D_5355_4E47)
        let seeds = try Self.seeds()
        #expect(seeds.count > 50)
        for _ in 0..<3_000 {
            let seed = seeds[Int(random.next() % UInt64(seeds.count))]
            let text = Self.mutate(seed, using: &random)
            _ = SessionEffect(text)
            var handshake = SamsungHandshake()
            _ = handshake.receive(.text(text))
        }
    }

    @Test func randomHandshakesEndWithinTheLimit() throws {
        var random = SplitMix64(seed: 0x00C0_FFEE)
        let seeds = try Self.seeds()
        for _ in 0..<200 {
            var handshake = SamsungHandshake()
            var outcome: SamsungHandshake.Outcome?
            var steps = 0
            while outcome == nil {
                let seed = seeds[Int(random.next() % UInt64(seeds.count))]
                outcome = handshake.receive(.text(Self.mutate(seed, using: &random)))
                steps += 1
            }
            #expect(steps <= SamsungHandshake.maximumSkippedMessages + 1)
        }
    }

    @Test func mutatedDeviceInfoNeverCrashesTheParser() throws {
        var random = SplitMix64(seed: 0x1F0_2020)
        var bodies: [String] = []
        for name in SamsungDeviceInfoTests.fixtures {
            let data = try SamsungFixtures.infoBody(name)
            bodies.append(String(bytes: data, encoding: .utf8) ?? "")
        }
        for _ in 0..<1_000 {
            let seed = bodies[Int(random.next() % UInt64(bodies.count))]
            let body = Self.mutate(seed, using: &random)
            _ = try? SamsungDeviceInfo.parse(Data(body.utf8))
        }
    }

    @Test func randomMACTextNeverCrashesTheParser() {
        var random = SplitMix64(seed: 0x0200_0012_3456)
        for _ in 0..<2_000 {
            _ = SamsungWakeOnLAN.parseMAC(Self.mutate("02:00:00:12:34:56", using: &random))
        }
    }

    /// One to four edits: replace, insert, delete, truncate or duplicate a run of scalars.
    static func mutate(_ seed: String, using random: inout SplitMix64) -> String {
        var scalars = Array(seed.unicodeScalars)
        for _ in 0...Int(random.next() % 4) {
            let index = scalars.isEmpty ? 0 : Int(random.next() % UInt64(scalars.count))
            let scalar = alphabet[Int(random.next() % UInt64(alphabet.count))]
            switch random.next() % 5 {
            case 0 where !scalars.isEmpty:
                scalars[index] = scalar
            case 1:
                scalars.insert(scalar, at: index)
            case 2 where !scalars.isEmpty:
                scalars.removeSubrange(index..<min(scalars.count, index + Int(random.next() % 8) + 1))
            case 3 where !scalars.isEmpty:
                scalars.removeSubrange(index...)
            default:
                let end = min(scalars.count, index + Int(random.next() % 16))
                scalars.insert(contentsOf: Array(scalars[index..<end]), at: index)
            }
        }
        var result = ""
        result.unicodeScalars.append(contentsOf: scalars)
        return result
    }
}
