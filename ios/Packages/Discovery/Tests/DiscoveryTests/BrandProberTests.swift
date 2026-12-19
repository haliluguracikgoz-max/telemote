import Foundation
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// The fixture answers each brand endpoint gives.
enum BrandAnswers {
    static func samsungJSON(_ name: String = "2020") throws -> Data {
        let fixture = try Fixtures.json(FixtureFiles.samsungDeviceInfo(name))
        let json = try #require(fixture["exchanges"]?[0]?["response"]?["json"])
        return Data(json.jsonText.utf8)
    }

    /// The info answer of a 2023 CU7100, the set of issue #28 (samsung.md §14.1): its model, model
    /// code, `TokenAuthSupport` and `PowerState`. The name, ids and addresses are invented, and the
    /// other fields are those of the 2022 fixture.
    static let samsungCU7100 = #"""
        {"device":{"FrameTVSupport":"false","GamePadSupport":"true","ImeSyncedSupport":"true","OS":"Tizen",
        "PowerState":"on","TokenAuthSupport":"true","VoiceSupport":"true","countryCode":"GB",
        "description":"Samsung DTV RCR","developerIP":"0.0.0.0","developerMode":"0",
        "duid":"uuid:0f1e2d3c-4b5a-4697-8899-aabbccddeeff","firmwareVersion":"Unknown",
        "id":"uuid:0f1e2d3c-4b5a-4697-8899-aabbccddeeff","ip":"192.168.1.20","model":"23_KSUE_UB_T09",
        "modelName":"UE75CU7100KXXU","name":"Den TV","networkType":"wireless","resolution":"3840x2160",
        "smartHubAgreement":"true","ssid":"02:00:00:aa:bb:01","type":"Samsung SmartTV",
        "udn":"uuid:0f1e2d3c-4b5a-4697-8899-aabbccddeeff","wifiMac":"02:00:00:65:43:21"},
        "id":"uuid:0f1e2d3c-4b5a-4697-8899-aabbccddeeff",
        "isSupport":"{\"TokenAuthSupport\":\"true\",\"remote_available\":\"true\",\"remote_touchPad\":\"true\"}\n",
        "name":"Den TV","remote":"1.0","type":"Samsung SmartTV","uri":"http://192.168.1.20:8001/api/v2/",
        "version":"2.0.25"}

        """#

    /// The TV's message in step `index` of an LG handshake case, as text.
    static func lgMessage(_ name: String, index: Int = 1) throws -> String {
        let cases = try #require(try Fixtures.json(FixtureFiles.lgHandshake)["cases"])
        let json = try #require(cases.element(where: "name", is: name)?["steps"]?[index]?["json"])
        return json.jsonText
    }

    /// An LG TV: answers `hello`, and `getSystemInfo` unless `answersSystemInfo` is false.
    static func lgConnection(answersSystemInfo: Bool = true) throws -> FakeWebSocketConnection {
        let hello = try lgMessage("hello.webos26")
        let systemInfo = try lgMessage("getSystemInfo.before-register")
            .replacingOccurrences(of: "get_sys_info", with: LGHandshake.systemInfoID)
        return FakeWebSocketConnection { message in
            guard case .text(let text) = message else { return [] }
            if text == LGHandshake.hello {
                return [.text(#"{"type":"registered","id":"other"}"#), .text(hello)]
            }
            if text == LGHandshake.systemInfoRequest, answersSystemInfo {
                return [.text(systemInfo)]
            }
            return []
        }
    }
}

@Suite("Brand probes")
struct BrandProberTests {
    static let host = "192.168.1.20"

    private static func probe(_ network: TestNetwork, brands: Set<ProbeBrand>) async -> BrandProber.Report {
        await BrandProber(dependencies: network.dependencies)
            .probe(host: host, brands: brands, timeout: .milliseconds(400))
    }

    @Test func identifiesSamsungFromItsDeviceInfo() async throws {
        let json = try BrandAnswers.samsungJSON()
        var network = TestNetwork()
        network.http = FakeHTTPClient { request in
            guard request.url.absoluteString == "http://192.168.1.20:8001/api/v2/" else {
                throw TransportError.connectionRefused
            }
            return HTTPResponse(status: 200, headers: ["content-type": "application/json"], body: json)
        }
        let report = await Self.probe(network, brands: [.samsung])
        let candidate = try #require(report.candidates.first)
        #expect(report.hostResponded)
        #expect(candidate.tvProtocol == .samsungTizen)
        #expect(candidate.name?.text == "[TV] Samsung Q80 Series (55)")
        #expect(candidate.hardwareIDs == ["uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee"])
        #expect(candidate.support == .supported)
        #expect(network.http.requests.count == 1)
    }

    /// The set of issue #28 sends only these two headers, and a newline after the JSON.
    @Test func identifiesA2023CU7100() async throws {
        let body = Data(BrandAnswers.samsungCU7100.utf8)
        #expect(body.last == UInt8(ascii: "\n"))
        let headers = [
            "content-type": "application/json; charset=utf-8",
            "content-length": String(body.count),
        ]
        var network = TestNetwork()
        network.http = FakeHTTPClient { _ in HTTPResponse(status: 200, headers: headers, body: body) }
        let report = await Self.probe(network, brands: [.samsung])
        let candidate = try #require(report.candidates.first)
        #expect(candidate.tvProtocol == .samsungTizen)
        #expect(candidate.model == "UE75CU7100KXXU")
        #expect(candidate.name?.text == "Den TV")
        #expect(candidate.support == .supported)
        #expect(candidate.macAddress == MACAddress("02:00:00:65:43:21"))
        #expect(candidate.hardwareIDs == ["uuid:0f1e2d3c-4b5a-4697-8899-aabbccddeeff"])
        let info = try #require(SamsungDeviceInfo(json: body))
        #expect(info.modelCode == "23_KSUE_UB_T09")
        #expect(info.modelYear == 2023)
        #expect(info.supportsTokenAuth)
        #expect(info.powerState == "on")
    }

    /// Every probe, the sweep's too, tries the TLS port when 8001 refuses (samsung.md §2, #28).
    @Test func triesTLSOnPort8002When8001Refuses() async throws {
        let json = try BrandAnswers.samsungJSON("frame-2022")
        var network = TestNetwork()
        network.http = FakeHTTPClient { request in
            guard request.url.port == 8002 else { throw TransportError.connectionRefused }
            return HTTPResponse(status: 200, body: json)
        }
        let report = await Self.probe(network, brands: [.samsung])
        #expect(report.candidates.first?.name?.text == "[TV] Samsung The Frame (55)")
        #expect(report.respondedBrands == [.samsung])
        let urls = network.http.requests.map(\.url.absoluteString)
        #expect(urls == ["http://192.168.1.20:8001/api/v2/", "https://192.168.1.20:8002/api/v2/"])
        #expect(network.http.requests.last?.trust == .trustOnFirstUse(pinnedSHA256: nil))
    }

    /// A silent 8001 (no such host, or iOS still asking for local network access) is not a refusal:
    /// nothing is tried on 8002 and the brand did not answer.
    @Test func aSilentPort8001IsNotRetriedOnTLS() async {
        var network = TestNetwork()
        network.http = FakeHTTPClient { _ in throw TransportError.connectionFailed }
        let report = await Self.probe(network, brands: [.samsung])
        #expect(report.candidates.isEmpty)
        #expect(report.respondedBrands.isEmpty)
        #expect(network.http.requests.count == 1)
    }

    @Test func refusesOtherHTTPServersOnSamsungsPort() async {
        var network = TestNetwork()
        network.http = FakeHTTPClient { _ in HTTPResponse(status: 200, body: Data(#"{"name":"router"}"#.utf8)) }
        let report = await Self.probe(network, brands: [.samsung])
        #expect(report.candidates.isEmpty)
        #expect(report.hostResponded)
    }

    @Test func identifiesRoku() async throws {
        var network = TestNetwork()
        network.http = try rokuHTTP(host: Self.host)
        let report = await Self.probe(network, brands: [.roku])
        let candidate = try #require(report.candidates.first)
        #expect(candidate.tvProtocol == .rokuECP)
        #expect(candidate.name?.text == "Living Room & Den")
        #expect(network.http.requests.first?.url.absoluteString == "http://192.168.1.20:8060/query/device-info")
    }

    @Test func identifiesLGWithHelloAndSystemInfo() async throws {
        let connection = try BrandAnswers.lgConnection()
        var network = TestNetwork()
        network.webSockets = FakeWebSocketConnector { request in
            guard request.url.absoluteString == "wss://192.168.1.20:3001/" else {
                throw TransportError.connectionRefused
            }
            return connection
        }
        let report = await Self.probe(network, brands: [.lg])
        let candidate = try #require(report.candidates.first)
        #expect(candidate.tvProtocol == .lgWebOS)
        #expect(candidate.model == "OLED65C25LB")
        #expect(candidate.name?.text == "OLED65C25LB")
        #expect(candidate.hardwareIDs == ["uuid:c0ffee00-0000-4000-8000-000000000001"])
        #expect(connection.sentText == [LGHandshake.hello, LGHandshake.systemInfoRequest])
        #expect(connection.closed)
        #expect(network.webSockets.requests.first?.trust == .trustOnFirstUse(pinnedSHA256: nil))
    }

    @Test func fallsBackToPlainWebSocketAndKeepsTheHelloWhenSystemInfoIsSilent() async throws {
        let connection = try BrandAnswers.lgConnection(answersSystemInfo: false)
        var network = TestNetwork()
        network.webSockets = FakeWebSocketConnector { request in
            guard request.url.absoluteString == "ws://192.168.1.20:3000/" else {
                throw TransportError.connectionRefused
            }
            return connection
        }
        let report = await Self.probe(network, brands: [.lg])
        let candidate = try #require(report.candidates.first)
        #expect(candidate.model == nil)
        #expect(candidate.name == nil)
        #expect(candidate.hardwareIDs == ["uuid:c0ffee00-0000-4000-8000-000000000001"])
        let urls = network.webSockets.requests.map(\.url.absoluteString)
        #expect(urls == ["wss://192.168.1.20:3001/", "ws://192.168.1.20:3000/"])
        #expect(network.webSockets.requests.last?.trust == .system)
    }

    @Test func aSilentWebSocketIsNotATV() async {
        var network = TestNetwork()
        network.webSockets = FakeWebSocketConnector(connection: FakeWebSocketConnection())
        let report = await Self.probe(network, brands: [.lg])
        #expect(report.candidates.isEmpty)
        #expect(report.hostResponded)
    }

    @Test func identifiesAndroidTVByItsRemotePort() async throws {
        var network = TestNetwork()
        network.streams = FakeStreamConnector { request in
            guard request.host == Self.host, request.port == 6466 else { throw TransportError.connectionRefused }
            return FakeStreamConnection()
        }
        let report = await Self.probe(network, brands: [.androidTV])
        #expect(report.candidates.first?.tvProtocol == .androidTVRemote)
        #expect(network.streams.requestedEndpoints == ["192.168.1.20:6466"])
    }

    @Test func silentHostsAreNotReported() async {
        let report = await Self.probe(TestNetwork(), brands: ProbeBrand.everyBrand)
        #expect(report.candidates.isEmpty)
        #expect(!report.hostResponded)
    }

    @Test func refusedPortsShowTheHostExists() async {
        var network = TestNetwork()
        network.http = FakeHTTPClient { _ in throw TransportError.connectionRefused }
        network.webSockets = FakeWebSocketConnector(failingWith: TransportError.connectionRefused)
        network.streams = FakeStreamConnector(failingWith: TransportError.connectionRefused)
        let report = await Self.probe(network, brands: ProbeBrand.everyBrand)
        #expect(report.candidates.isEmpty)
        #expect(report.hostResponded)
        #expect(report.respondedBrands == ProbeBrand.everyBrand)
    }

    @Test func slowAnswersStopAtTheDeadline() async {
        var network = TestNetwork()
        network.http = FakeHTTPClient { _ in
            try await Task.sleep(for: .seconds(30))
            return HTTPResponse(status: 200)
        }
        let clock = ContinuousClock()
        let started = clock.now
        let report = await Self.probe(network, brands: [.samsung, .roku])
        #expect(clock.now - started < .seconds(5))
        #expect(report.candidates.isEmpty)
        #expect(!report.hostResponded)
    }
}

@Suite("Typed address")
struct IdentifyTests {
    @Test func refusesInvalidAddressesBeforeSendingAnything() async {
        let network = TestNetwork()
        let service = network.service()
        await #expect(throws: ManualAddressError.invalidFormat) {
            try await service.identify(host: "tv.local")
        }
        await #expect(throws: ManualAddressError.notLocal) {
            try await service.identify(host: "8.8.8.8")
        }
        #expect(network.http.requests.isEmpty)
        #expect(network.webSockets.requests.isEmpty)
        #expect(network.streams.requests.isEmpty)
    }

    @Test func findsARokuAtATypedAddress() async throws {
        var network = TestNetwork()
        network.http = try rokuHTTP(host: "192.168.1.134")
        let result = try await network.service().identify(host: " 192.168.1.134 ")
        guard case .found(let found) = result else {
            Issue.record("Expected a TV, got \(result)")
            return
        }
        #expect(found.device.tvProtocol == .rokuECP)
        #expect(found.device.name == "Living Room & Den")
        #expect(found.sources == [.manualEntry])
        #expect(found.support == .supported)
        #expect(!found.isKnown)
    }

    @Test func tellsSilenceFromAnUnknownDevice() async throws {
        #expect(try await TestNetwork().service().identify(host: "192.168.1.50") == .noResponse)
        var refusing = TestNetwork()
        refusing.http = FakeHTTPClient { _ in throw TransportError.connectionRefused }
        #expect(try await refusing.service().identify(host: "192.168.1.50") == .unrecognizedDevice)
    }

    @Test func prefersTheBrandProtocolOverAndroidTV() async throws {
        let json = try BrandAnswers.samsungJSON()
        var network = TestNetwork()
        network.http = FakeHTTPClient { request in
            guard request.url.port == 8001 else { throw TransportError.connectionRefused }
            return HTTPResponse(status: 200, body: json)
        }
        network.streams = FakeStreamConnector { _ in FakeStreamConnection() }
        let result = try await network.service().identify(host: "192.168.1.20")
        guard case .found(let found) = result else {
            Issue.record("Expected a TV, got \(result)")
            return
        }
        #expect(found.device.tvProtocol == .samsungTizen)
    }

    @Test func aKnownTVKeepsItsIdentity() async throws {
        var network = TestNetwork()
        network.http = try rokuHTTP(host: "192.168.1.134")
        let known = TVDevice(
            id: DeviceID(rawValue: "saved-roku"),
            tvProtocol: .rokuECP,
            name: "Salon",
            host: "192.168.1.99",
            hardwareIDs: ["serial:x01900abc123"]
        )
        let result = try await network.service().identify(host: "192.168.1.134", knownDevices: [known])
        guard case .found(let found) = result else {
            Issue.record("Expected a TV, got \(result)")
            return
        }
        #expect(found.id == known.id)
        #expect(found.isKnown)
        #expect(found.sources == [.manualEntry, .knownDevice])
        #expect(found.device.host == "192.168.1.134")
    }

    @Test func loopbackOnlyWhenAllowed() async throws {
        var network = TestNetwork()
        network.http = try rokuHTTP(host: "127.0.0.1")
        let service = network.service()
        await #expect(throws: ManualAddressError.reserved) {
            try await service.identify(host: "127.0.0.1")
        }
        let result = try await service.identify(host: "127.0.0.1", allowsLoopback: true)
        guard case .found(let found) = result else {
            Issue.record("Expected a TV, got \(result)")
            return
        }
        #expect(found.device.host == "127.0.0.1")
    }
}
