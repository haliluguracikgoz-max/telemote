import Foundation
import Testing
import TransportTesting

@testable import Discovery

/// Input at and past every size and count limit: read when it fits, refused when it does not, and in
/// linear time either way. The parsers are iterative, so hostile nesting cannot exhaust the stack.
/// Tests yield between large inputs, so timing tests running beside them get a thread.
@Suite("Oversized input")
struct OversizedInputTests {
    /// Generous for any machine: parsing a megabyte in linear time takes milliseconds.
    static let budget = Duration.seconds(10)
    /// `JSONValue.decode`'s default size limit.
    static let jsonLimit = 262_144
    private static let lgFuzzMessages = "shared/protocol-fixtures/lg/fuzz-messages.json"

    @Test func xmlAtTheLimitsIsRead() async {
        let limit = XMLParserLimits().maximumBytes
        let padding = limit - "<a></a>".utf8.count
        let attributes = (1...64).map { " a\($0)=\"1\"" }.joined()
        let documents = [
            "<a>" + String(repeating: "x", count: padding) + "</a>",
            "<a>" + String(repeating: "&amp;", count: padding / 5) + "</a>",
            "<a b=\"" + String(repeating: "y", count: padding - 6) + "\"/>",
            "<a" + attributes + "/>",
            "<a>" + String(repeating: "<b/>", count: 19_999) + "</a>",
        ]
        for document in documents {
            await Task.yield()
            Self.expectRead(document, rootName: "a")
        }
        let longName = String(repeating: "n", count: 256)
        #expect((try? XMLTree.parse(Data(("<" + longName + "/>").utf8)))?.name == longName)
    }

    @Test func xmlPastTheLimitsIsRefusedQuickly() async {
        let limit = XMLParserLimits().maximumBytes
        let attributes = (1...65).map { " a\($0)=\"1\"" }.joined()
        let cases: [(document: String, error: XMLParseError)] = [
            ("<r><!--" + String(repeating: "-", count: limit - 16), .malformed),
            ("<r><![CDATA[" + String(repeating: "]", count: limit - 16), .malformed),
            ("<?" + String(repeating: "?", count: limit - 8), .malformed),
            ("<r/>" + String(repeating: " ", count: limit - 8) + "x", .malformed),
            ("<r>" + String(repeating: "<a>", count: 100_000), .tooDeep),
            ("<r>" + String(repeating: "<a/>", count: 30_000) + "</r>", .tooManyElements),
            ("<" + String(repeating: "n", count: 257) + "/>", .malformed),
            ("<a" + attributes + "/>", .malformed),
            (String(repeating: "x", count: limit + 1), .tooLarge),
        ]
        for (document, error) in cases {
            await Task.yield()
            Self.expectRefused(document, with: error)
        }
    }

    @Test func ssdpDatagramsStopAtTheirLimits() {
        let sender = "192.168.1.134"
        let fitting = Self.searchAnswer(paddedTo: SSDP.maximumDatagramBytes)
        #expect(fitting.count == SSDP.maximumDatagramBytes)
        #expect(SSDPParser.searchResponse(fitting, from: sender) != nil)
        #expect(SSDPParser.searchResponse(Self.searchAnswer(paddedTo: 8_193), from: sender) == nil)
        #expect(SSDPParser.searchResponse(Data(repeating: 0x41, count: 65_507), from: sender) == nil)
        let headers = (1...62).map { "X-\($0): v" }
        #expect(SSDPParser.searchResponse(Self.searchAnswer(extraHeaders: headers), from: sender) != nil)
        let tooMany = Self.searchAnswer(extraHeaders: headers + ["X-63: v"])
        #expect(SSDPParser.searchResponse(tooMany, from: sender) == nil)
        let base = "http://192.168.1.134:8060/"
        let location = base + String(repeating: "p", count: 512 - base.utf8.count)
        #expect(SSDPParser.searchResponse(Self.searchAnswer(location: location), from: sender) != nil)
        #expect(SSDPParser.searchResponse(Self.searchAnswer(location: location + "p"), from: sender) == nil)
    }

    @Test func longSSDPHeaderValuesAreCapped() throws {
        let headers = [
            "SERVER: " + String(repeating: "s", count: 1_000),
            "DLNADeviceName.lge.com: " + String(repeating: "%41", count: 1_000),
            "CACHE-CONTROL: max-age=" + String(repeating: "9", count: 8),
            "WAKEUP: MAC=" + String(repeating: "0", count: 500) + ";Timeout=" + String(repeating: "9", count: 30),
            "USN: uuid:roku:ecp:" + String(repeating: "S", count: 500),
        ]
        let datagram = Self.searchAnswer(extraHeaders: headers)
        let answer = try #require(SSDPParser.searchResponse(datagram, from: "192.168.1.134"))
        #expect(answer.server?.count == 200)
        #expect(answer.lgDeviceName == String(repeating: "A", count: 100))
        #expect(answer.maxAgeSeconds == nil)
        #expect(answer.wakeup == nil)
        #expect(answer.rokuSerial == nil)
        #expect(answer.deviceUUID == nil)
    }

    @Test func txtRecordsAtTheLimitsGiveBoundedClues() throws {
        var wire = Data()
        for index in 0..<32 {
            let entry = "k\(index + 10)=" + String(repeating: "v", count: 251)
            wire.append(UInt8(entry.utf8.count))
            wire.append(contentsOf: entry.utf8)
        }
        #expect(wire.count == 8_192)
        #expect(TXTRecord(wireFormat: wire)?.entries.count == 32)
        let long = String(repeating: "x", count: 100_000)
        let txt = TXTRecord(["fn": long, "md": long, "id": long, "bt": long, "se": "http://192.168.1.20:8001/" + long])
        let cast = BonjourService(name: long, type: BonjourServiceType.googleCast, txt: txt)
        guard case .receiver(_, let hint) = BonjourClassifier.clue(for: cast) else {
            Issue.record("A Google Cast receiver gives a receiver clue")
            return
        }
        #expect(hint.name?.text.count == 100)
        #expect(hint.model?.count == 100)
        #expect(hint.hardwareIDs.isEmpty)
        let samsung = BonjourService(name: long, type: BonjourServiceType.samsungMultiscreen, txt: txt)
        #expect(BonjourClassifier.clue(for: samsung) == .samsung(deviceUUID: nil, infoHost: nil))
        let androidTV = BonjourService(name: long, type: BonjourServiceType.androidTVRemote, txt: txt)
        let name = RankedName(String(repeating: "x", count: 100), rank: .announced)
        #expect(BonjourClassifier.clue(for: androidTV) == .androidTV(name: name, bluetoothMAC: nil))
    }

    @Test func jsonAtAndPastTheLimits() throws {
        let head = #"{"pad":""#
        let fitting = head + String(repeating: "p", count: Self.jsonLimit - head.utf8.count - 2) + #""}"#
        #expect(fitting.utf8.count == Self.jsonLimit)
        #expect(JSONValue.decode(fitting) != nil)
        #expect(JSONValue.decode(fitting + " ") == nil)
        let deepest = String(repeating: "[", count: 32) + String(repeating: "]", count: 32)
        #expect(JSONValue.decode(deepest) != nil)
        #expect(JSONValue.decode("[" + deepest + "]") == nil)
        let hello = #"{"type":"hello","payload":{"deviceType":"tv","pad":""#
        #expect(LGHandshake.parseHello(hello + #""}}"#) != nil)
        #expect(LGHandshake.parseHello(hello + String(repeating: "p", count: Self.jsonLimit) + #""}}"#) == nil)
        let json = [
            #"{"device":{"type":"Samsung SmartTV","name":""#,
            String(repeating: "n", count: 200_000),
            #"","modelName":""#,
            String(repeating: "m", count: 10_000),
            #""},"isSupport":""#,
            String(repeating: "[", count: 5_000) + String(repeating: "]", count: 5_000),
            #""}"#,
        ].joined()
        let info = try #require(SamsungDeviceInfo(json: Data(json.utf8)))
        #expect(info.name?.count == 100)
        #expect(info.modelName?.count == 40)
        #expect(info.hasTouchPad == nil)
    }

    /// LG's corpus of malformed, deep, huge and oversized TV messages: none passes for a hello, a
    /// system-info reply or a Samsung device-info answer, and each is turned down quickly.
    @Test func brandFuzzMessagesNeverPassForATV() async throws {
        let cases = try #require(try Fixtures.json(Self.lgFuzzMessages)["cases"]?.arrayValue)
        #expect(cases.count >= 30)
        for fuzzCase in cases {
            await Task.yield()
            let name = fuzzCase["name"]?.stringValue ?? "?"
            let text = try Self.message(of: fuzzCase)
            Self.expectNoTV(in: text, name: name)
        }
    }

    @Test func longTypedTextIsRefusedUnread() {
        let texts = [
            String(repeating: "1", count: 1_000_000),
            String(repeating: " ", count: 2_000) + "192.168.1.20",
            "192.168.1.2" + String(repeating: "\u{0301}", count: 500),
            String(repeating: "\u{0661}", count: 600),
        ]
        for text in texts {
            let time = ContinuousClock().measure {
                #expect(throws: ManualAddressError.invalidFormat) { try ManualAddress(text) }
            }
            #expect(time < Self.budget)
        }
        let padded = String(repeating: " ", count: 900) + "192.168.1.20"
        #expect((try? ManualAddress(padded))?.host == "192.168.1.20")
    }

    // The timed checks are synchronous helpers: in an async test, `measure` resolves to its async
    // overload, which needs `await`.

    /// Expects `document` to parse, within the budget, to a root named `rootName`.
    private static func expectRead(_ document: String, rootName: String) {
        var name: String?
        let time = ContinuousClock().measure { name = (try? XMLTree.parse(Data(document.utf8)))?.name }
        #expect(name == rootName)
        #expect(time < budget)
    }

    /// Expects `document` to be refused with `error` within the budget.
    private static func expectRefused(_ document: String, with error: XMLParseError) {
        let time = ContinuousClock().measure {
            #expect(throws: error) { try XMLTree.parse(Data(document.utf8)) }
        }
        #expect(time < budget)
    }

    /// Expects `text` to pass for no TV message (an LG hello or system-info reply, or a Samsung
    /// device-info answer) and to be turned down within the budget.
    private static func expectNoTV(in text: String, name: String) {
        var passed = true
        let time = ContinuousClock().measure {
            let isLG = LGHandshake.parseHello(text) != nil || LGHandshake.isSystemInfoReply(text)
            passed = isLG || SamsungDeviceInfo(json: Data(text.utf8)) != nil
        }
        #expect(!passed, "\(name)")
        #expect(time < budget, "\(name)")
    }

    /// A Roku search answer from 192.168.1.134 with `extraHeaders`, padded to `size` bytes with an
    /// `X-PAD` header when given.
    private static func searchAnswer(
        location: String = "http://192.168.1.134:8060/",
        extraHeaders: [String] = [],
        paddedTo size: Int? = nil
    ) -> Data {
        var lines = ["HTTP/1.1 200 OK", "ST: roku:ecp", "LOCATION: " + location] + extraHeaders
        if let size {
            let unpadded = (lines + ["X-PAD: ", "", ""]).joined(separator: "\r\n").utf8.count
            lines.append("X-PAD: " + String(repeating: "p", count: max(0, size - unpadded)))
        }
        return Data((lines + ["", ""]).joined(separator: "\r\n").utf8)
    }

    /// A corpus message: its `text`, or its generator's `prefix`, `repeat` × `count` and `suffix`.
    private static func message(of fuzzCase: FixtureJSON) throws -> String {
        if let text = fuzzCase["text"]?.stringValue {
            return text
        }
        let generator = try #require(fuzzCase["generator"])
        let prefix = try #require(generator["prefix"]?.stringValue)
        let piece = try #require(generator["repeat"]?.stringValue)
        let count = try #require(generator["count"]?.intValue)
        let suffix = try #require(generator["suffix"]?.stringValue)
        return prefix + String(repeating: piece, count: count) + suffix
    }
}
