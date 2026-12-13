import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import SamsungTizen

/// Fixed-seed fuzz of the event decoder (channel events, the `ms.channel.connect` token, app lists,
/// base64 field text) and of the handshake: every message cut at every position, every value given
/// a wrong type or removed, strange characters, random text, oversized and deeply nested messages
/// (docs/protocols/samsung.md §8).
@Suite("Samsung event fuzzing", .timeLimit(.minutes(1)))
struct SamsungEventFuzzTests {
    /// The decoder's answer to one message, and how long it took.
    struct TimedAnswer {
        var event: SamsungEvent?
        var error: TVError?
        var time: Duration
    }

    /// Far longer than any message takes; a hang or a quadratic blow-up on 1 MiB takes minutes.
    static let patience: Duration = .seconds(20)

    /// Distinct JSON objects: every TV frame of the session fixtures and every fuzz payload that is
    /// an object under 4 KiB.
    static func messages() throws -> [JSONValue] {
        var texts: [String] = []
        for name in samsungSessionFixtures {
            texts += try SamsungFixtures.frames(SamsungFixtures.load(name), from: "tv")
        }
        for fuzzCase in try SamsungFixtures.load("fuzz-payloads")["cases"]?.arrayValue ?? [] {
            let text = SamsungFixtures.payload(fuzzCase)
            if text.utf8.count < 4_096 {
                texts.append(text)
            }
        }
        var seen = Set<String>()
        var result: [JSONValue] = []
        for text in texts {
            guard let value = try? JSONValue.parse(text, limits: .document), value.objectValue != nil else { continue }
            if seen.insert(try value.jsonString()).inserted {
                result.append(value)
            }
        }
        return result
    }

    /// The messages as compact JSON text, so no cut of one is complete.
    static func texts() throws -> [String] {
        try messages().map { try $0.jsonString() }
    }

    /// Every cut of a short message; of a long one, the first and last 512 and every 7th between.
    static func cutPoints(_ count: Int) -> [Int] {
        guard count > 1_024 else { return Array(0..<count) }
        return Array(0..<512) + Array(stride(from: 512, to: count - 512, by: 7)) + Array((count - 512)..<count)
    }

    static func isRefusal(_ error: TVError) -> Bool {
        if case .protocolViolation = error {
            return true
        }
        return false
    }

    /// Decodes `text` as the session and the handshake do, noting what breaks the limits.
    static func check(_ text: String, into findings: inout FuzzFindings) {
        do {
            findings.note(SamsungParserRules.eventViolation(try SamsungEvent.decode(text)), input: text)
        } catch {
            findings.note(isRefusal(TVError(mapping: error)) ? nil : "threw \(error)", input: text)
        }
        var handshake = SamsungHandshake()
        findings.note(SamsungParserRules.outcomeViolation(handshake.receive(.text(text))), input: text)
    }

    static func timed(_ text: String) -> TimedAnswer {
        var event: SamsungEvent?
        var failure: TVError?
        let time = ContinuousClock().measure {
            do {
                event = try SamsungEvent.decode(text)
            } catch {
                failure = TVError(mapping: error)
            }
        }
        return TimedAnswer(event: event, error: failure, time: time)
    }

    /// A message cut anywhere is never read as an event, and the handshake keeps waiting for more.
    @Test func everyCutMessageIsIgnored() throws {
        var findings = FuzzFindings()
        var cuts = 0
        for text in try Self.texts() {
            let scalars = Array(text.unicodeScalars)
            for end in Self.cutPoints(scalars.count) {
                var cut = ""
                cut.unicodeScalars.append(contentsOf: scalars[..<end])
                cuts += 1
                findings.note((try? SamsungEvent.decode(cut)).map { "read as \($0)" }, input: cut)
                var handshake = SamsungHandshake()
                findings.note(handshake.receive(.text(cut)).map { "pairing result \($0)" }, input: cut)
            }
        }
        #expect(cuts > 5_000)
        #expect(findings.isEmpty, "\(findings.summary)")
    }

    /// Any value given another type or removed never breaks the limits: tokens stay printable ASCII,
    /// app ids and names stay within their limits and clean, and only a refusal is ever thrown.
    @Test func wrongTypesAnywhereKeepTheLimits() throws {
        var findings = FuzzFindings()
        var variants = 0
        for message in try Self.messages() {
            for path in message.paths(limit: 48) {
                for edit in FuzzJSON.edits {
                    let text = try message.applying(edit, at: path[...]).jsonString()
                    variants += 1
                    Self.check(text, into: &findings)
                }
            }
        }
        #expect(variants > 5_000)
        #expect(findings.isEmpty, "\(findings.summary)")
    }

    /// Controls, separators, bidi and format characters and noncharacters put into real messages never
    /// break the limits.
    @Test func strangeCharactersKeepTheLimits() throws {
        var random = SplitMix64(seed: 0x00BE_EF00_D1CE)
        let texts = try Self.texts()
        var findings = FuzzFindings()
        for _ in 0..<4_000 {
            let seed = random.pick(texts)
            Self.check(FuzzText.damage(seed, &random), into: &findings)
        }
        #expect(findings.isEmpty, "\(findings.summary)")
    }

    /// Random text of any scalars is never taken for an event or a pairing result.
    @Test func randomTextIsIgnored() {
        var random = SplitMix64(seed: 0x0000_7E57_7E57)
        var findings = FuzzFindings()
        for _ in 0..<3_000 {
            let text = FuzzText.string(&random, maximumLength: 300)
            findings.note(SessionEffect(text) == .ignored ? nil : "not ignored", input: text)
            var handshake = SamsungHandshake()
            findings.note(handshake.receive(.text(text)).map { "pairing result \($0)" }, input: text)
        }
        #expect(findings.isEmpty, "\(findings.summary)")
    }

    /// Oversized, deeply nested and maximal messages end in bounded time: the size check comes first,
    /// nesting stops at depth 32, and a message of exactly 1 MiB is still read.
    @Test func hugeMessagesEndQuickly() {
        let limit = SamsungEvent.maximumMessageBytes
        let connect = #"{"data":{"token":"48213750"},"event":"ms.channel.connect"}"#
        let atLimit = connect + String(repeating: " ", count: limit - connect.utf8.count)
        let longEvent = #"{"event":""# + String(repeating: "a", count: limit - 12) + #""}"#
        let deep = String(repeating: "[", count: limit / 2) + String(repeating: "]", count: limit / 2)
        let emoji = String(repeating: "\u{1F600}", count: limit / 4 + 1)
        let answers = [atLimit, longEvent, atLimit + " ", emoji, deep].map(Self.timed)
        #expect(answers.allSatisfy { $0.time < Self.patience })
        let expected: [SamsungEvent?] = [.connected(token: SamsungTestTV.token), .ignored, nil, nil, nil]
        #expect(answers.map(\.event) == expected)
        let errors = answers.map(\.error)
        #expect(errors[0] == nil && errors[1] == nil)
        #expect(errors[2] == SamsungEvent.messageTooLarge && errors[3] == SamsungEvent.messageTooLarge)
        #expect(errors[4].map(Self.isRefusal) == true && errors[4] != SamsungEvent.messageTooLarge)
    }

    /// A message nested deeper than 32 is refused whole, even a valid event, without reading it.
    @Test func tooDeepAMessageIsRefused() {
        let nested = String(repeating: "[", count: 40) + String(repeating: "]", count: 40)
        let answer = Self.timed(#"{"data":{"token":"48213750","x":\#(nested)},"event":"ms.channel.connect"}"#)
        #expect(answer.event == nil)
        #expect(answer.error.map(Self.isRefusal) == true)
        #expect(answer.error != SamsungEvent.messageTooLarge)
    }

    /// An app list and a field text that fill 1 MiB are read whole, in bounded time.
    @Test func fullSizeAppListsAndTextAreRead() {
        let limit = SamsungEvent.maximumMessageBytes
        let entry = #"{"appId":"111299001912","name":"YouTube"}"#
        let head = #"{"data":{"data":["#
        let tail = #"]},"event":"ed.installedApp.get"}"#
        let entries = (limit - head.utf8.count - tail.utf8.count) / (entry.utf8.count + 1)
        let list = head + Array(repeating: entry, count: entries).joined(separator: ",") + tail
        let groups = (limit - 64) / 4
        let field = #"{"data":""# + String(repeating: "YWFh", count: groups) + #"","event":"ms.remote.imeUpdate"}"#
        #expect(list.utf8.count <= limit && field.utf8.count <= limit)
        let apps = Self.timed(list)
        #expect(apps.time < Self.patience)
        if case .installedApps(let decoded)? = apps.event {
            let youTube = SamsungApp(id: "111299001912", name: "YouTube", launchType: .deepLink)
            #expect(decoded.count == entries && decoded.allSatisfy { $0 == youTube })
        } else {
            Issue.record("No app list: \(String(describing: apps.error))")
        }
        let text = Self.timed(field)
        #expect(text.time < Self.patience)
        if case .textInputUpdated(let value)? = text.event {
            #expect(value.utf8.count == groups * 3 && value.utf8.allSatisfy { $0 == UInt8(ascii: "a") })
        } else {
            Issue.record("No field text: \(String(describing: text.error))")
        }
    }

    /// Oversized text and binary frames during pairing count as skipped messages: the handshake gives
    /// up after 32 of them and takes no result from them.
    @Test func oversizedAndBinaryFramesEndThePairing() {
        let oversized = String(repeating: " ", count: SamsungEvent.maximumMessageBytes + 1)
        var handshake = SamsungHandshake()
        var outcome: SamsungHandshake.Outcome?
        var steps = 0
        while outcome == nil, steps < 100 {
            steps += 1
            let message: WebSocketMessage = steps.isMultiple(of: 2) ? .text(oversized) : .binary(Data([0xFF, 0x00]))
            outcome = handshake.receive(message)
        }
        #expect(outcome == .gaveUp)
        #expect(steps == SamsungHandshake.maximumSkippedMessages + 1)
    }

    /// Random pairing traffic (damaged and strange messages, binary and oversized frames) always ends
    /// within the limit, and a pairing result taken from it carries a valid token.
    @Test func randomPairingTrafficEndsWithinTheLimit() throws {
        var random = SplitMix64(seed: 0x0000_5EED_0F00)
        let texts = try Self.texts()
        let oversized = String(repeating: " ", count: SamsungEvent.maximumMessageBytes + 1)
        var findings = FuzzFindings()
        for attempt in 0..<300 {
            var handshake = SamsungHandshake()
            var outcome: SamsungHandshake.Outcome?
            var steps = 0
            while outcome == nil, steps <= SamsungHandshake.maximumSkippedMessages {
                steps += 1
                outcome = handshake.receive(Self.pairingMessage(texts, oversized: oversized, &random))
            }
            findings.note(outcome == nil ? "no end" : nil, input: "attempt \(attempt)")
            let result = outcome == .gaveUp ? nil : outcome
            findings.note(SamsungParserRules.outcomeViolation(result), input: "attempt \(attempt)")
        }
        #expect(findings.isEmpty, "\(findings.summary)")
    }

    /// One random message of pairing traffic.
    static func pairingMessage(_ texts: [String], oversized: String, _ random: inout SplitMix64) -> WebSocketMessage {
        let seed = random.pick(texts)
        switch random.below(8) {
        case 0:
            return .binary(Data((0..<random.below(64)).map { _ in random.byte() }))
        case 1:
            return .text(oversized)
        case 2, 3:
            return .text(FuzzText.damage(seed, &random))
        default:
            return .text(SamsungFuzzTests.mutate(seed, using: &random))
        }
    }
}

/// A live session under a flood of messages it must drop.
@Suite("Samsung session fuzzing", .timeLimit(.minutes(1)))
struct SamsungSessionFuzzTests {
    /// 400 messages the session drops: what the decoder ignores or refuses, binary frames, an
    /// oversized and a deeply nested frame, and pairing events that come after the handshake.
    static func flood() throws -> [WebSocketMessage] {
        var random = SplitMix64(seed: 0x0000_F100_D000)
        let texts = try SamsungEventFuzzTests.texts()
        let deep = String(repeating: "[", count: 100_000) + String(repeating: "]", count: 100_000)
        let oversized = String(repeating: " ", count: SamsungEvent.maximumMessageBytes + 1)
        var flood: [WebSocketMessage] = [.text(oversized), .text(deep), .binary(Data([0xFF, 0x00]))]
        while flood.count < 400 {
            let seed = random.pick(texts)
            let damaged = random.below(3) == 0
            let text = damaged ? FuzzText.damage(seed, &random) : SamsungFuzzTests.mutate(seed, using: &random)
            if case .event = SessionEffect(text) {
                continue
            }
            flood.append(.text(text))
        }
        return flood
    }

    /// The flood never ends or stalls the session: the reader keeps the order, the touch event after it
    /// still counts, and a key press still goes out.
    @Test func aFloodOfBadMessagesKeepsTheSession() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired(fixture: "ws-unsolicited-events")
        for message in try Self.flood() {
            socket.receive(message)
        }
        socket.receive(.text(try SamsungFixtures.tvFrame("ws-pointer", event: "ms.remote.touchEnable")))
        try await tv.waitForState { $0.capabilities.contains(.pointer) }
        #expect(await tv.controller.state.connection == .connected)
        try await tv.controller.perform(.key(.home, .tap))
        #expect(socket.sentText.contains { $0.contains("KEY_HOME") })
    }

    /// The info request tells the transport to stop reading at the body limit, so an endless body is
    /// never buffered whole.
    @Test func theInfoRequestStopsAtTheBodyLimit() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        try await tv.connectPaired()
        let requests = tv.http.requests
        #expect(!requests.isEmpty)
        #expect(requests.allSatisfy { $0.maximumResponseBytes == SamsungDeviceInfo.maximumBodyBytes })
    }
}
