import Foundation
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// Recorded answers cut short. A cut-off answer never crashes a parser, a cut-off XML or JSON
/// document is never taken for a whole one, and what a cut-off datagram or TXT record still yields
/// is part of what the whole one says. Cuts fall where an answer looks most whole (after each `>`,
/// line end or JSON value), in its last 32 bytes and at 64 seeded places: every prefix would be
/// quadratic, seconds of parsing for a 9 KB datagram. Tests yield between answers, so timing tests
/// running beside them get a thread.
@Suite("Truncated input")
struct TruncationTests {
    /// The Roku bodies discovery reads: device-info answers and the UPnP root description.
    private static let xmlBodies = [
        "bodies/device-info-tv.xml",
        "bodies/device-info-tv-limited.xml",
        "bodies/device-info-tv-standby.xml",
        "bodies/device-info-tv-no-ecp-setting-mode.xml",
        "bodies/device-info-stick.xml",
        "bodies/root-description-tv.xml",
    ]
    private static let samsungAnswers = ["2015-unsupported", "2016", "2017", "2020", "2020-standby", "frame-2022"]
    private static let lgAnswers = ["hello.webos26", "hello.webos6", "hello.legacy", "getSystemInfo.before-register"]

    @Test func truncatedXMLIsNeverAWholeDocument() async throws {
        for file in Self.xmlBodies {
            await Task.yield()
            let document = try Fixtures.data(FixtureFiles.rokuBody(file))
            #expect((try? XMLTree.parse(document)) != nil, "\(file)")
            let cuts = Self.cuts(of: document, after: ">", below: Self.contentLength(of: document))
            let accepted = cuts.filter { (try? XMLTree.parse(document.prefix($0))) != nil }
            #expect(accepted.isEmpty, "\(file): \(accepted.prefix(3))")
        }
    }

    @Test func truncatedJSONIsNeverAWholeAnswer() async throws {
        for name in Self.samsungAnswers {
            await Task.yield()
            let document = try BrandAnswers.samsungJSON(name)
            #expect(SamsungDeviceInfo(json: document) != nil, "\(name)")
            let accepted = Self.acceptedPrefixes(of: document) { SamsungDeviceInfo(json: $0) != nil }
            #expect(accepted.isEmpty, "\(name): \(accepted.prefix(3))")
        }
        for name in Self.lgAnswers {
            await Task.yield()
            let document = Data(try BrandAnswers.lgMessage(name).utf8)
            #expect(JSONValue.decode(document) != nil, "\(name)")
            let accepted = Self.acceptedPrefixes(of: document) { prefix in
                let text = String(bytes: prefix, encoding: .utf8) ?? ""
                return LGHandshake.parseHello(text) != nil || LGHandshake.isSystemInfoReply(text)
            }
            #expect(accepted.isEmpty, "\(name): \(accepted.prefix(3))")
        }
    }

    @Test func truncatedDatagramsStillPointAtTheirSender() async throws {
        var wholeAnswers = 0
        for (datagram, sender) in try Self.recordedDatagrams() {
            await Task.yield()
            if SSDPParser.advertisement(datagram, from: sender) != nil {
                wholeAnswers += 1
            }
            for length in Self.cuts(of: datagram, after: "\n", below: datagram.count) {
                guard let answer = SSDPParser.advertisement(datagram.prefix(length), from: sender) else { continue }
                #expect(answer.host == sender, "\(length)")
                #expect(answer.location.host == sender, "\(length)")
            }
        }
        #expect(wholeAnswers >= 14)
    }

    @Test func truncatedTXTRecordsKeepOnlyWholeEntries() throws {
        let entries = [
            "md=Example Cast", "fn=Living Room TV", "id=5a2c0011aabb", "bt=02:1A:2B:3C:4D:5E", "flag", "ve=05",
        ]
        var wire = Data()
        for entry in entries {
            wire.append(UInt8(entry.utf8.count))
            wire.append(contentsOf: entry.utf8)
        }
        let whole = try #require(TXTRecord(wireFormat: wire))
        #expect(whole.entries.count == entries.count)
        for length in 0..<wire.count {
            guard let record = TXTRecord(wireFormat: wire.prefix(length)) else { continue }
            #expect(record.entries.count < whole.entries.count, "\(length)")
            #expect(record.entries.allSatisfy { whole.entries[$0.key] == $0.value }, "\(length)")
        }
    }

    @Test func truncatedRokuAnswersGiveNoDetails() throws {
        let body = try Fixtures.data(FixtureFiles.rokuBody("bodies/device-info-tv.xml"))
        let headers = ["server": "Roku/16.1.0 UPnP/1.0 Roku/16.1.0"]
        for length in Self.cuts(of: body, after: ">", below: Self.contentLength(of: body)) {
            let response = HTTPResponse(status: 200, headers: headers, body: body.prefix(length))
            let candidate = BrandProber.rokuCandidate(response, host: "192.168.1.134")
            #expect(candidate?.tvProtocol == .rokuECP, "\(length)")
            #expect(candidate?.hardwareIDs.isEmpty == true, "\(length)")
            #expect(candidate?.name == nil, "\(length)")
        }
    }

    /// The length of `data` without trailing whitespace: every shorter prefix cuts into the content.
    private static func contentLength(of data: Data) -> Int {
        var length = data.count
        while length > 0, [0x09, 0x0A, 0x0D, 0x20].contains(data[data.startIndex + length - 1]) {
            length -= 1
        }
        return length
    }

    /// Where to cut the first `length` bytes of `data`: right after each of the `boundaries`, at
    /// each of the last 32 bytes and at 64 seeded places, never at `length` itself.
    private static func cuts(of data: Data, after boundaries: String, below length: Int) -> [Int] {
        guard length > 0 else { return [] }
        let marks = Set(boundaries.utf8)
        var cuts = Set(max(0, length - 32)..<length)
        for (offset, byte) in data.prefix(length).enumerated() where marks.contains(byte) && offset + 1 < length {
            cuts.insert(offset + 1)
        }
        var generator = SeededGenerator(seed: UInt64(length))
        for _ in 0..<64 {
            cuts.insert(Int.random(in: 0..<length, using: &generator))
        }
        return cuts.sorted()
    }

    /// The cuts, short of the whole content, that the JSON reader or `reads` accepts.
    private static func acceptedPrefixes(of document: Data, reads: (Data) -> Bool) -> [Int] {
        cuts(of: document, after: ",}]\"", below: contentLength(of: document)).filter { length in
            let prefix = document.prefix(length)
            return JSONValue.decode(prefix) != nil || reads(prefix)
        }
    }

    /// Recorded search answers, valid and invalid, with the address each came from.
    private static func recordedDatagrams() throws -> [(datagram: Data, sender: String)] {
        var datagrams: [(datagram: Data, sender: String)] = []
        let roku = try #require(try Fixtures.json(FixtureFiles.roku)["ssdp"]?["responses"]?.arrayValue)
        for response in roku {
            let datagram = try response.bytes(text: "datagram", base64: "datagramBase64")
            let sender = try #require(response["from"]?.stringValue)
            datagrams.append((datagram, sender))
        }
        let lgCases = try #require(try Fixtures.json(FixtureFiles.lgSSDP)["cases"])
        for name in ["response.second-screen", "response.dlna-renderer"] {
            let text = try #require(lgCases.element(where: "name", is: name)?["steps"]?[0]?["text"]?.stringValue)
            datagrams.append((Data(text.utf8), "192.168.1.50"))
        }
        let samsung = try #require(try Fixtures.json(FixtureFiles.samsungDiscovery)["ssdp"]?["responses"]?.arrayValue)
        for response in samsung {
            let raw = try #require(response["raw"]?.stringValue)
            let host = try #require(response["expect"]?["host"]?.stringValue)
            datagrams.append((Data(raw.utf8), host))
        }
        return datagrams
    }
}
