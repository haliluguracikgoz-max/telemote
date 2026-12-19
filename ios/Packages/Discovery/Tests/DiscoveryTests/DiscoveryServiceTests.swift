import Foundation
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// Whole scans against fake networks: what the onboarding screen sees.
@Suite("Scanning")
struct DiscoveryServiceTests {
    static let rokuHost = "192.168.1.134"

    /// The Roku TV's answer to `ST: roku:ecp` (shared/protocol-fixtures/roku/manifest.json).
    static func rokuAnswer() throws -> ReceivedDatagram {
        let responses = try #require(try Fixtures.json(FixtureFiles.roku)["ssdp"]?["responses"])
        let answer = try #require(responses.element(where: "id", is: "ssdp-answer-tv"))
        let payload = try answer.bytes(text: "datagram", base64: "datagramBase64")
        return ReceivedDatagram(payload: payload, host: rokuHost, port: 1900)
    }

    /// A channel on which the Roku answers searches sent to `searchHost`.
    static func rokuChannel(
        answering searchHost: String,
        failsMulticast: Bool = false
    ) throws -> FakeDatagramChannel {
        let answer = try rokuAnswer()
        return FakeDatagramChannel(failsMulticast: failsMulticast) { sent in
            guard sent.host == searchHost, sent.port == 1900, sent.text.contains("\r\nST: roku:ecp\r\n") else {
                return []
            }
            return [answer]
        }
    }

    /// The sweep finds the TV, and it answers the searches that go to it from then on.
    @Test func findsARokuWithUnicastSearches() async throws {
        var network = TestNetwork()
        network.http = try rokuHTTP(host: Self.rokuHost)
        network.streams = tvStreams(host: Self.rokuHost, port: 8060)
        network.channel = try Self.rokuChannel(answering: Self.rokuHost)
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }

        let snapshot = try #require(
            await recorder.wait { $0.results.first?.sources.isSuperset(of: [.ssdp, .unicastProbe]) == true }
        )
        #expect(snapshot.results.count == 1)
        let result = try #require(snapshot.results.first)
        #expect(result.device.tvProtocol == .rokuECP)
        #expect(result.device.name == "Living Room & Den")
        #expect(result.device.room == "Oturma odası")
        #expect(result.device.capabilities.contains(.powerOn))
        #expect(result.support == .supported)
        #expect(snapshot.devices.map(\.host) == [Self.rokuHost])
        #expect(snapshot.access == .granted)
        #expect(snapshot.network == .available)
        #expect(!snapshot.isMulticastActive)
        #expect(network.channel.sent.allSatisfy { $0.host != SSDP.multicastAddress })

        let settled = await recorder.wait { !$0.isSearching }
        #expect(settled?.results.count == 1)
    }

    @Test func searchesByMulticastWithTheEntitlement() async throws {
        var network = TestNetwork()
        network.isMulticastEntitled = true
        network.http = try rokuHTTP(host: Self.rokuHost)
        network.channel = try Self.rokuChannel(answering: SSDP.multicastAddress)
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }

        let snapshot = try #require(await recorder.wait { $0.isMulticastActive && !$0.devices.isEmpty })
        #expect(snapshot.devices.first?.tvProtocol == .rokuECP)
        let searches = network.channel.sent
        #expect(!searches.isEmpty)
        #expect(searches.allSatisfy { $0.host == SSDP.multicastAddress && $0.port == 1900 })
        #expect(searches.allSatisfy { $0.text.contains("\r\nMX: 2\r\n") })
    }

    @Test func fallsBackToUnicastWhenMulticastFails() async throws {
        var network = TestNetwork()
        network.isMulticastEntitled = true
        network.http = try rokuHTTP(host: Self.rokuHost)
        network.streams = tvStreams(host: Self.rokuHost, port: 8060)
        network.channel = try Self.rokuChannel(answering: Self.rokuHost, failsMulticast: true)
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }

        let snapshot = try #require(await recorder.wait { !$0.devices.isEmpty })
        #expect(!snapshot.isMulticastActive)
        // The sweep found the TV, and then its search goes out.
        let channel = network.channel
        #expect(await eventually { channel.sent.contains { $0.host == Self.rokuHost } })
        #expect(channel.sent.allSatisfy { $0.host != SSDP.multicastAddress })
    }

    /// A search for a host that may not exist costs a broadcast, like a connection (issue #28). So
    /// unicast searches go to the known TVs and to whatever answered, and to nobody else.
    @Test func unicastSearchesGoOnlyToKnownTVsAndHostsThatAnswered() async throws {
        let computer = "192.168.1.5"
        let saved = TVDevice(tvProtocol: .rokuECP, name: "Den", host: "192.168.1.20")
        var network = TestNetwork()
        network.interfaces = .small
        network.streams = FakeStreamConnector { request in
            throw request.host == computer ? TransportError.connectionRefused : TransportError.timedOut
        }
        var configuration = DiscoveryService.Configuration.fast
        configuration.unicastSearchInterval = .milliseconds(100)
        let recorder = SnapshotRecorder(network.service(configuration).discover(knownDevices: [saved]))
        defer { recorder.stop() }

        let channel = network.channel
        let searched = { Set(channel.sent.map(\.host)) }
        #expect(await eventually { searched() == [computer, saved.host] })
        // The sweep asked everybody, and several search rounds later there is still nobody else.
        let streams = network.streams
        #expect(await eventually { streams.requests.count > TestInterfaces.connectionsOfASmallSweep / 2 })
        try await Task.sleep(for: .milliseconds(300))
        #expect(searched() == [computer, saved.host])
    }

    @Test func findsAndroidTVOverBonjour() async throws {
        var network = TestNetwork()
        let service = BonjourService(
            name: "Living Room TV",
            type: BonjourServiceType.androidTVRemote,
            txt: TXTRecord(["bt": "02:11:22:33:44:55"])
        )
        network.bonjour = FakeBonjourBrowser(
            events: [.found(service)],
            addresses: ["Living Room TV": ["fe80::1", "192.168.1.40"]]
        )
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }

        let snapshot = try #require(await recorder.wait { !$0.devices.isEmpty })
        let device = try #require(snapshot.devices.first)
        #expect(device.tvProtocol == .androidTVRemote)
        #expect(device.host == "192.168.1.40")
        #expect(device.name == "Living Room TV")
        #expect(device.hardwareIDs.contains("bt:02:11:22:33:44:55"))
        #expect(snapshot.results.first?.sources == [.bonjour])
    }

    @Test func findsSamsungThroughItsBonjourInfoURL() async throws {
        let json = try BrandAnswers.samsungJSON()
        var network = TestNetwork()
        network.http = FakeHTTPClient { request in
            guard request.url.absoluteString == "http://192.168.1.20:8001/api/v2/" else {
                throw TransportError.connectionFailed
            }
            return HTTPResponse(status: 200, body: json)
        }
        let service = BonjourService(
            name: "uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee",
            type: BonjourServiceType.samsungMultiscreen,
            txt: TXTRecord(["se": "http://192.168.1.20:8001/api/v2/"])
        )
        network.bonjour = FakeBonjourBrowser(events: [.found(service)])
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }

        let snapshot = try #require(await recorder.wait { !$0.devices.isEmpty })
        let device = try #require(snapshot.devices.first)
        #expect(device.tvProtocol == .samsungTizen)
        #expect(device.name == "[TV] Samsung Q80 Series (55)")
        #expect(device.macAddress == MACAddress("02:00:00:12:34:56"))
        #expect(device.hardwareIDs.contains("uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee"))
        #expect(device.capabilities.isSuperset(of: [.powerOn, .touchpad]))
    }

    @Test func reportsDeniedLocalNetworkAccess() async throws {
        var network = TestNetwork()
        network.bonjour = FakeBonjourBrowser(events: [.permissionDenied])
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }

        let snapshot = try #require(await recorder.wait { $0.access == .denied })
        #expect(snapshot.results.isEmpty)
    }

    /// Wi-Fi comes on after the scan started: the new network is searched at once.
    @Test func searchesANetworkThatAppearsLater() async throws {
        let interfaces = TestInterfaces([])
        var network = TestNetwork()
        network.interfaces = interfaces
        network.http = try rokuHTTP(host: Self.rokuHost)
        network.streams = tvStreams(host: Self.rokuHost, port: 8060)
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }

        let offline = await recorder.wait { $0.network == .unavailable }
        #expect(offline?.results.isEmpty == true)
        interfaces.set([TestInterfaces.homeWiFi])
        let online = await recorder.wait { $0.network == .available && !$0.devices.isEmpty }
        #expect(online?.devices.first?.tvProtocol == .rokuECP)
    }

    @Test func aKnownTVIsProbedFirstAndKeepsItsIdentity() async throws {
        var network = TestNetwork()
        network.interfaces = TestInterfaces([])
        network.http = try rokuHTTP(host: Self.rokuHost)
        let known = TVDevice(
            id: DeviceID(rawValue: "saved-roku"),
            tvProtocol: .rokuECP,
            name: "Salon",
            customName: "My TV",
            host: Self.rokuHost,
            room: "Salon",
            capabilities: [.dpad]
        )
        let recorder = SnapshotRecorder(network.service().discover(knownDevices: [known]))
        defer { recorder.stop() }

        let snapshot = try #require(await recorder.wait { !$0.results.isEmpty })
        let result = try #require(snapshot.results.first)
        #expect(result.id == known.id)
        #expect(result.isKnown)
        #expect(result.sources == [.unicastProbe, .knownDevice])
        #expect(result.device.customName == "My TV")
        #expect(result.device.name == "Living Room & Den")
        #expect(result.device.room == "Salon")
        #expect(result.device.capabilities == [.dpad])
    }

    @Test func stopsWhenTheConsumerStops() async throws {
        let network = TestNetwork()
        let recorder = SnapshotRecorder(network.service().discover())
        let first = await recorder.wait { _ in true }
        #expect(first != nil)
        recorder.stop()
        let channel = network.channel
        #expect(await eventually { channel.isClosed })
    }
}
