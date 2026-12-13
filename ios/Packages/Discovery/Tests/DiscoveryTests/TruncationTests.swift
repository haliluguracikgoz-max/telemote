import Foundation
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// Every prefix of every recorded answer. A cut-off answer never crashes a parser, a cut-off XML or
/// JSON document is never taken for a whole one, and what a cut-off datagram or TXT record still
/// yields is part of what the whole one says.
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

    @Test func truncatedXMLIsNeverAWholeDocument() throws {
        for file in Self.xmlBodies {
            let document = try Fixtures.data(FixtureFiles.rokuBody(file))
            #expect((try? XMLTree.parse(document)) != nil, "\(file)")
            let accepted = (0..<Self.contentLength(of: document)).filter { length in
                (try? XMLTree.parse(document.prefix(length))) != nil
            }
            #expect(accepted.isEmpty, "\(file): \(accepted.prefix(3))")
        }
    }

    @Test func truncatedJSONIsNeverAWholeAnswer() throws {
        for name in Self.samsungAnswers {
            let document = try BrandAnswers.samsungJSON(name)
            #expect(SamsungDeviceInfo(json: document) != nil, "\(name)")
            let accepted = Self.acceptedPrefixes(of: document) { SamsungDeviceInfo(json: $0) != nil }
            #expect(accepted.isEmpty, "\(name): \(accepted.prefix(3))")
        }
        for name in Self.lgAnswers {
            let document = Data(try BrandAnswers.lgMessage(name).utf8)
            #expect(JSONValue.decode(document) != nil, "\(name)")
            let accepted = Self.acceptedPrefixes(of: document) { prefix in
                let text = String(bytes: prefix, encoding: .utf8) ?? ""
                return LGHandshake.parseHello(text) != nil || LGHandshake.isSystemInfoReply(text)
            }
            #expect(accepted.isEmpty, "\(name): \(accepted.prefix(3))")
        }
    }

    @Test func truncatedDatagramsStillPointAtTheirSender() throws {
        var wholeAnswers = 0
        for (datagram, sender) in try Self.recordedDatagrams() {
            if SSDPParser.advertisement(datagram, from: sender) != nil {
                wholeAnswers += 1
            }
            for length in 0..<datagram.count {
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
        for length in 0..<Self.contentLength(of: body) {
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

    /// The prefix lengths, short of the whole content, that the JSON reader or `reads` accepts.
    private static func acceptedPrefixes(of document: Data, reads: (Data) -> Bool) -> [Int] {
        (0..<contentLength(of: document)).filter { length in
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
