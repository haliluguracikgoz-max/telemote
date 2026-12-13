import Foundation
import Testing
import TransportTesting

@testable import Discovery

@Suite("SSDP")
struct SSDPTests {
    @Test func lgSearchAndAnswersMatchTheFixtures() throws {
        let cases = try #require(try Fixtures.json(FixtureFiles.lgSSDP)["cases"])
        let search = try Self.text(of: "msearch.second-screen", in: cases)
        #expect(SSDP.multicastSearch(for: .lgSecondScreen) == Data(search.utf8))

        let secondScreen = try Self.text(of: "response.second-screen", in: cases)
        let answer = try #require(SSDPParser.searchResponse(Data(secondScreen.utf8), from: "192.168.1.50"))
        #expect(answer.target == SSDP.SearchTarget.lgSecondScreen.rawValue)
        #expect(answer.host == "192.168.1.50")
        #expect(answer.port == 1048)
        #expect(answer.maxAgeSeconds == 1800)
        #expect(answer.deviceUUID == "00000000-0000-4000-8000-0000000000aa")
        #expect(answer.lgDeviceName == nil)

        let renderer = try Self.text(of: "response.dlna-renderer", in: cases)
        let dlna = try #require(SSDPParser.searchResponse(Data(renderer.utf8), from: "192.168.1.50"))
        #expect(dlna.lgDeviceName == "[LG] webOS TV SM8200PLA")
        #expect(dlna.deviceUUID == "00000000-0000-4000-8000-0000000000bb")
        #expect(dlna.port == 1792)
    }

    @Test func samsungSearchAndAnswersMatchTheFixtures() throws {
        let ssdp = try #require(try Fixtures.json(FixtureFiles.samsungDiscovery)["ssdp"])
        let search = try #require(ssdp["msearch"]?.stringValue)
        #expect(SSDP.multicastSearch(for: .samsungRemoteControl) == Data(search.utf8))
        for response in try #require(ssdp["responses"]?.arrayValue) {
            let id = response["id"]?.stringValue ?? "?"
            let raw = try #require(response["raw"]?.stringValue)
            let expect = try #require(response["expect"])
            let host = try #require(expect["host"]?.stringValue)
            let answer = try #require(SSDPParser.searchResponse(Data(raw.utf8), from: host), "\(id)")
            #expect(answer.maxAgeSeconds == expect["maxAgeSeconds"]?.intValue, "\(id)")
            #expect(answer.location.absoluteString == expect["location"]?.stringValue, "\(id)")
            #expect(answer.target == expect["st"]?.stringValue, "\(id)")
            #expect(answer.deviceUUID.map(HardwareID.uuid) == expect["deviceId"]?.stringValue, "\(id)")
        }
    }

    @Test func buildsSearchesForEveryTarget() throws {
        for target in SSDP.SearchTarget.all {
            let multicast = try #require(String(bytes: SSDP.multicastSearch(for: target), encoding: .utf8))
            #expect(multicast.hasPrefix("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n"))
            #expect(multicast.hasSuffix("ST: \(target.rawValue)\r\n\r\n"))
            #expect(multicast.contains("MX: 2\r\n"))
            let unicastData = try #require(SSDP.unicastSearch(for: target, host: "10.0.0.7"))
            let unicast = try #require(String(bytes: unicastData, encoding: .utf8))
            #expect(unicast.contains("HOST: 10.0.0.7:1900\r\n"))
            #expect(!unicast.contains("MX:"))
        }
        #expect(SSDP.unicastSearch(for: .dial, host: "tv.local") == nil)
        #expect(SSDP.unicastSearch(for: .dial, host: "fe80::1") == nil)
        let clampedData = SSDP.multicastSearch(for: .dial, maximumWaitSeconds: 60)
        let clamped = try #require(String(bytes: clampedData, encoding: .utf8))
        #expect(clamped.contains("MX: 5\r\n"))
        #expect(SSDP.SearchTarget("has space") == nil)
        #expect(SSDP.SearchTarget("") == nil)
        #expect(SSDP.SearchTarget("urn:x:y:1")?.rawValue == "urn:x:y:1")
    }

    @Test func acceptsAliveAnnouncements() throws {
        let text =
            "NOTIFY * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nNT: roku:ecp\r\nNTS: ssdp:alive\r\n"
            + "USN: uuid:roku:ecp:P0A070000007\r\nLOCATION: http://192.168.1.134:8060/\r\n\r\n"
        let notify = try #require(SSDPParser.advertisement(Data(text.utf8), from: "192.168.1.134"))
        #expect(notify.kind == .aliveNotification)
        #expect(notify.target == "roku:ecp")
        #expect(notify.rokuSerial == "P0A070000007")
        #expect(SSDPParser.searchResponse(Data(text.utf8), from: "192.168.1.134") == nil)

        let byebye = text.replacingOccurrences(of: "ssdp:alive", with: "ssdp:byebye")
        #expect(SSDPParser.advertisement(Data(byebye.utf8), from: "192.168.1.134") == nil)
        let search = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nST: roku:ecp\r\n\r\n"
        #expect(SSDPParser.advertisement(Data(search.utf8), from: "192.168.1.134") == nil)
    }

    @Test(
        arguments: [
            ("max-age=1800", 1800), ("max-age:1800", 1800), ("no-cache, MAX-AGE = 60", 60), ("max-age=", nil),
            ("max-age=abc", nil), ("max-age=12345678", nil), ("private", nil), ("max-age 30", nil),
        ] as [(String, Int?)])
    func readsTheMaximumAge(_ value: String, _ expected: Int?) {
        #expect(SSDPParser.maxAge(fromCacheControl: value) == expected)
    }

    @Test func readsTheWakeupHeader() {
        let full = SSDPParser.wakeup(from: "MAC=02-1a-2b-3c-4d-5e;Timeout=10")
        #expect(full?.macAddress?.description == "02:1A:2B:3C:4D:5E")
        #expect(full?.timeoutSeconds == 10)
        let macOnly = SSDPParser.wakeup(from: " mac = 02:1A:2B:3C:4D:5E ; Timeout=0")
        #expect(macOnly?.macAddress != nil)
        #expect(macOnly?.timeoutSeconds == nil)
        #expect(SSDPParser.wakeup(from: "MAC=zz-zz-zz;Timeout=ten") == nil)
        #expect(SSDPParser.wakeup(from: "") == nil)
        #expect(SSDPParser.wakeup(from: "Timeout=3601")?.timeoutSeconds == nil)
    }

    @Test(
        arguments: [
            ("http://192.168.1.134:8060/", "192.168.1.134"), ("HTTP://192.168.1.134/desc.xml", "192.168.1.134"),
            ("http://10.0.0.8:49152/description.xml", "10.0.0.8"),
        ] as [(String, String)])
    func acceptsTheSendersOwnHTTPLocation(_ location: String, _ sender: String) throws {
        let accepted = try #require(LocalHTTPLocation(location, sender: sender))
        #expect(accepted.host == sender)
    }

    /// An SSDP answer may only point at the device that sent it, over plain HTTP on a private address.
    @Test(
        arguments: [
            ("http://192.168.1.77:8060/", "192.168.1.134"), ("http://203.0.113.7:8060/", "203.0.113.7"),
            ("https://192.168.1.134:8060/", "192.168.1.134"), ("http://roku.local:8060/", "192.168.1.134"),
            ("http://[fe80::1]:80/", "fe80::1"), ("http://192.168.1.134:0/", "192.168.1.134"),
            ("http://192.168.1.134:70000/", "192.168.1.134"), ("http://user@192.168.1.134:8060/", "192.168.1.134"),
            ("ftp://192.168.1.134/", "192.168.1.134"), ("", "192.168.1.134"),
        ] as [(String, String)])
    func refusesOtherLocations(_ location: String, _ sender: String) {
        #expect(LocalHTTPLocation(location, sender: sender) == nil)
    }

    @Test func parsesMessagesDefensively() {
        #expect(SSDPMessage(Data()) == nil)
        #expect(SSDPMessage(Data("HTTP/1.1 200 OK".utf8))?.kind == .response(status: 200))
        #expect(SSDPMessage(Data("HTTP/1.1 2000 OK\r\n\r\n".utf8)) == nil)
        #expect(SSDPMessage(Data("GET / HTTP/1.1\r\n\r\n".utf8)) == nil)
        #expect(SSDPMessage(Data("HTTP/1.1 200 OK\r\nX: 1\u{0}\r\n\r\n".utf8)) == nil)
        let manyHeaders = "HTTP/1.1 200 OK\r\n" + String(repeating: "X: 1\r\n", count: 65)
        #expect(SSDPMessage(Data(manyHeaders.utf8)) == nil)
        let text = "HTTP/1.1 200 OK\r\nST: first\r\nst: second\r\nBad header\r\n\r\nST: body"
        let repeated = SSDPMessage(Data(text.utf8))
        #expect(repeated?.headers == ["st": "first"])
    }

    private static func text(of name: String, in cases: FixtureJSON) throws -> String {
        try #require(cases.element(where: "name", is: name)?["steps"]?[0]?["text"]?.stringValue)
    }
}
