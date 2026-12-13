import Foundation
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// The Roku session's recorded answers (shared/protocol-fixtures/roku/manifest.json).
@Suite("Roku fixtures")
struct RokuFixtureTests {
    @Test func searchRequestsAreByteExact() throws {
        let requests = try #require(try Fixtures.json(FixtureFiles.roku)["ssdp"]?["requests"])
        let multicast = try #require(requests.element(where: "id", is: "msearch-multicast")?["datagram"]?.stringValue)
        #expect(SSDP.multicastSearch(for: .rokuECP) == Data(multicast.utf8))
        let unicast = try #require(requests.element(where: "id", is: "msearch-unicast")?["datagram"]?.stringValue)
        #expect(SSDP.unicastSearch(for: .rokuECP, host: "192.168.1.134") == Data(unicast.utf8))
    }

    /// An answer counts as a Roku when the generic SSDP parser accepts it and its ST is `roku:ecp`.
    @Test func searchAnswersMatchTheFixtures() throws {
        let responses = try #require(try Fixtures.json(FixtureFiles.roku)["ssdp"]?["responses"]?.arrayValue)
        #expect(responses.count >= 20)
        for response in responses {
            let id = response["id"]?.stringValue ?? "?"
            let datagram = try response.bytes(text: "datagram", base64: "datagramBase64")
            let sender = try #require(response["from"]?.stringValue)
            let answer = SSDPParser.searchResponse(datagram, from: sender).flatMap {
                $0.target == SSDP.SearchTarget.rokuECP.rawValue ? $0 : nil
            }
            guard response["expect"]?["result"]?.stringValue == "accept" else {
                #expect(answer == nil, "\(id) must be rejected")
                continue
            }
            let advertisement = try #require(answer, "\(id) must be accepted")
            let fields = try #require(response["expect"]?["ssdp"])
            #expect(advertisement.rokuSerial == fields["serialNumber"]?.stringValue, "\(id)")
            #expect(advertisement.host == fields["host"]?.stringValue, "\(id)")
            #expect(advertisement.port == fields["port"]?.intValue, "\(id)")
            #expect(advertisement.wakeup?.macAddress?.description.lowercased() == fields["wakeupMAC"]?.stringValue)
            #expect(advertisement.wakeup?.timeoutSeconds == fields["wakeupTimeoutSeconds"]?.intValue, "\(id)")
            #expect(advertisement.maxAgeSeconds == fields["maxAgeSeconds"]?.intValue, "\(id)")
        }
    }

    @Test func deviceInfoParsingCases() throws {
        let cases = try #require(try Fixtures.json(FixtureFiles.roku)["parsing"]?.arrayValue)
        var checked = 0
        for item in cases where item["parser"]?.stringValue == "deviceInfo" {
            let id = item["id"]?.stringValue ?? "?"
            let info = RokuDeviceInfo(xml: try item.bytes(text: "body", base64: "bodyBase64"))
            if item["expect"]?["result"]?.stringValue == "accept" {
                let parsed = try #require(info, "\(id) must be accepted")
                try Self.check(parsed, against: #require(item["expect"]?["deviceInfo"]), id: id)
            } else {
                #expect(info == nil, "\(id) must be rejected")
            }
            checked += 1
        }
        #expect(checked >= 30)
    }

    /// Every body the Roku session accepts is well-formed XML for this parser too, and the XML-level
    /// rejections are refused.
    @Test func otherParsingCasesAtTheXMLLevel() throws {
        let cases = try #require(try Fixtures.json(FixtureFiles.roku)["parsing"]?.arrayValue)
        let xmlRejections: Set = ["lt-in-attribute", "duplicate-attribute", "oversized-body"]
        for item in cases {
            let id = item["id"]?.stringValue ?? "?"
            let body = try item.bytes(text: "body", base64: "bodyBase64")
            if xmlRejections.contains(id) {
                #expect(throws: XMLParseError.self, "\(id)") {
                    try XMLTree.parse(body)
                }
            } else if item["expect"]?["result"]?.stringValue == "accept" {
                #expect((try? XMLTree.parse(body)) != nil, "\(id)")
            }
        }
    }

    @Test func rootDescriptions() throws {
        let manifest = try Fixtures.json(FixtureFiles.roku)
        let parsing = try #require(manifest["parsing"]?.element(where: "id", is: "root-description-other-device"))
        let other = try #require(DeviceDescription(xml: try parsing.bytes(text: "body", base64: "bodyBase64")))
        try Self.check(other, against: #require(parsing["expect"]?["rootDescription"]), id: "other-device")

        let exchange = try #require(manifest["http"]?.element(where: "id", is: "root-description"))
        let bodyFile = try #require(exchange["response"]?["bodyFile"]?.stringValue)
        let roku = try #require(DeviceDescription(xml: try Fixtures.data(FixtureFiles.rokuBody(bodyFile))))
        try Self.check(roku, against: #require(exchange["expect"]?["rootDescription"]), id: "root-description")
    }

    @Test func recordedDeviceInfoAnswers() throws {
        let exchanges = try #require(try Fixtures.json(FixtureFiles.roku)["http"]?.arrayValue)
        var checked = 0
        for exchange in exchanges where exchange["parser"]?.stringValue == "deviceInfo" {
            let id = exchange["id"]?.stringValue ?? "?"
            guard let bodyFile = exchange["response"]?["bodyFile"]?.stringValue else { continue }
            let info = try #require(RokuDeviceInfo(xml: try Fixtures.data(FixtureFiles.rokuBody(bodyFile))), "\(id)")
            try Self.check(info, against: #require(exchange["expect"]?["deviceInfo"]), id: id)
            checked += 1
        }
        #expect(checked >= 5)
    }

    /// 401 from a Roku: "Control by mobile apps" is disabled; 403: a Roku that refused the request.
    @Test func refusedDeviceInfoAnswers() throws {
        let exchanges = try #require(try Fixtures.json(FixtureFiles.roku)["http"])
        let cases: [(id: String, support: TVSupport?)] = [
            ("device-info-disabled", .needsSettingChange(.rokuMobileControl)),
            ("device-info-hostname-host-header", nil),
        ]
        for (id, expected) in cases {
            let exchange = try #require(exchanges.element(where: "id", is: id))
            let response = try Self.response(exchange)
            let candidate = try #require(BrandProber.rokuCandidate(response, host: "192.168.1.134"), "\(id)")
            #expect(candidate.tvProtocol == .rokuECP)
            #expect(candidate.support == expected, "\(id)")
        }
        let notRoku = HTTPResponse(status: 401, headers: ["server": "nginx"], body: Data())
        #expect(BrandProber.rokuCandidate(notRoku, host: "192.168.1.134") == nil)
    }

    @Test func deviceInfoBecomesACandidate() throws {
        let body = try Fixtures.data(FixtureFiles.rokuBody("bodies/device-info-tv.xml"))
        let response = HTTPResponse(status: 200, headers: ["server": "Roku/16.1.0"], body: body)
        let candidate = try #require(BrandProber.rokuCandidate(response, host: "192.168.1.134"))
        #expect(candidate.name?.text == "Living Room & Den")
        #expect(candidate.name?.rank == .deviceAPI)
        #expect(candidate.room == "Oturma odası")
        #expect(candidate.manufacturer == "Roku")
        #expect(candidate.model == "Roku TV")
        #expect(candidate.macAddress?.description.lowercased() == "02:1a:2b:3c:4d:5e")
        #expect(candidate.hardwareIDs.contains("serial:x01900abc123"))
        #expect(candidate.hardwareIDs.contains("uuid:28000000-0000-1000-8008-021a2b3c4d5e"))
        #expect(candidate.capabilities.isSuperset(of: [.dpad, .volume, .power, .powerOn, .inputSwitch]))
        #expect(candidate.support == .supported)

        let stick = try Fixtures.data(FixtureFiles.rokuBody("bodies/device-info-stick.xml"))
        let stickCandidate = try #require(
            BrandProber.rokuCandidate(HTTPResponse(status: 200, body: stick), host: "192.168.1.135")
        )
        #expect(stickCandidate.name?.text == "Bedroom Stick")
        #expect(!stickCandidate.capabilities.contains(.volume))
        #expect(!stickCandidate.capabilities.contains(.power))
    }

    // MARK: - Helpers

    static func response(_ exchange: FixtureJSON) throws -> HTTPResponse {
        let response = try #require(exchange["response"])
        var headers: [String: String] = [:]
        for pair in response["headers"]?.arrayValue ?? [] {
            if let name = pair[0]?.stringValue, let value = pair[1]?.stringValue {
                headers[name.lowercased()] = value
            }
        }
        var body = Data(response["body"]?.stringValue?.utf8 ?? "".utf8)
        if let bodyFile = response["bodyFile"]?.stringValue {
            body = try Fixtures.data(FixtureFiles.rokuBody(bodyFile))
        }
        return HTTPResponse(status: try #require(response["status"]?.intValue), headers: headers, body: body)
    }

    static func check(_ info: RokuDeviceInfo, against expected: FixtureJSON, id: String) throws {
        #expect(info.serialNumber == expected["serialNumber"]?.stringValue, "\(id) serialNumber")
        #expect(info.deviceID == expected["deviceId"]?.stringValue, "\(id) deviceId")
        #expect(info.udn == expected["udn"]?.stringValue, "\(id) udn")
        #expect(info.vendorName == expected["vendorName"]?.stringValue, "\(id) vendorName")
        #expect(info.modelName == expected["modelName"]?.stringValue, "\(id) modelName")
        #expect(info.modelNumber == expected["modelNumber"]?.stringValue, "\(id) modelNumber")
        #expect(info.displayName == expected["displayName"]?.stringValue, "\(id) displayName")
        #expect(info.userDeviceLocation == expected["userDeviceLocation"]?.stringValue, "\(id) location")
        #expect(info.isTV == expected["isTV"]?.boolValue, "\(id) isTV")
        #expect(info.softwareVersion == expected["softwareVersion"]?.stringValue, "\(id) softwareVersion")
        #expect(info.networkType == expected["networkType"]?.stringValue, "\(id) networkType")
        #expect(info.wifiMAC?.description.lowercased() == expected["wifiMAC"]?.stringValue, "\(id) wifiMAC")
        #expect(info.ethernetMAC?.description.lowercased() == expected["ethernetMAC"]?.stringValue, "\(id)")
        #expect(info.powerMode == expected["powerMode"]?.stringValue, "\(id) powerMode")
        #expect(info.isPoweredOn == expected["isPoweredOn"]?.boolValue, "\(id) isPoweredOn")
        #expect(info.ecpSettingMode == expected["ecpSettingMode"]?.stringValue, "\(id) ecpSettingMode")
        #expect(info.supportsWakeOnWLAN == expected["supportsWakeOnWLAN"]?.boolValue, "\(id) wake on WLAN")
        #expect(info.supportsTVPowerControl == expected["supportsTVPowerControl"]?.boolValue, "\(id)")
    }

    static func check(_ description: DeviceDescription, against expected: FixtureJSON, id: String) throws {
        #expect(description.isRokuECP == expected["isRokuECP"]?.boolValue, "\(id) isRokuECP")
        #expect(description.friendlyName == expected["friendlyName"]?.stringValue, "\(id) friendlyName")
        #expect(description.manufacturer == expected["manufacturer"]?.stringValue, "\(id) manufacturer")
        #expect(description.modelName == expected["modelName"]?.stringValue, "\(id) modelName")
        #expect(description.serialNumber == expected["serialNumber"]?.stringValue, "\(id) serialNumber")
        #expect(description.udn == expected["udn"]?.stringValue, "\(id) udn")
    }
}
