import Foundation
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// The subnet sweep (issue #28). A TV that answers no search and no mDNS question, like a 2023
/// Samsung CU7100 (samsung.md §14.1), is found by its address alone: the sweep must reach it soon,
/// wherever its address is and whatever else was found.
@Suite("Subnet sweep")
struct SweepTests {
    /// How long a TV that answers only unicast HTTP may take to be listed on a /24.
    private static let limit: Duration = .seconds(5)

    /// One TV answers the multicast search, the other one only a request to its own address.
    @Test func aSecondTVThatAnswersNoSearchIsFoundToo() async throws {
        let rokuHost = DiscoveryServiceTests.rokuHost
        var network = try Self.network(withSamsungAt: "192.168.1.42")
        let samsung = network.http
        let roku = try rokuHTTP(host: rokuHost)
        network.http = FakeHTTPClient { request in
            let tv = request.url.host == rokuHost ? roku : samsung
            return try await tv.send(request)
        }
        network.channel = try DiscoveryServiceTests.rokuChannel(answering: SSDP.multicastAddress)
        var configuration = DiscoveryService.Configuration.fast
        // Time for the search's answer, however busy the test pool is.
        configuration.multicastSweepDelay = .seconds(2)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        #expect(await recorder.wait { $0.isMulticastActive && !$0.devices.isEmpty } != nil)
        await withKnownIssue("#28: no sweep runs once a multicast search found a TV") {
            let both = await recorder.wait(timeout: Self.limit) { $0.devices.count == 2 }
            #expect(both != nil)
        }
    }

    /// The app's own timings. Every other host of the /24 stays silent until its probe times out.
    @Test(arguments: [64, 253])
    func aTVIsListedInTimeWhereverItsAddressIs(_ position: Int) async throws {
        let hosts = SubnetPlanner.sweepHosts(around: TestInterfaces.homeWiFi)
        try #require(hosts.count == 253)
        let tvHost = hosts[position - 1]
        let network = try Self.network(withSamsungAt: tvHost)
        let recorder = SnapshotRecorder(network.service(DiscoveryService.Configuration()).discover())
        defer { recorder.stop() }

        await withKnownIssue("#28: the sweep waits 6 s, then takes 2.7 s for every 16 silent hosts") {
            let found = await recorder.wait(timeout: Self.limit) { !$0.devices.isEmpty }
            #expect(found?.devices.map(\.host) == [tvHost])
        }
    }

    // MARK: - Networks

    /// A network with the multicast entitlement and one TV: a Samsung at `tvHost` that answers its
    /// info on 8001 and refuses every other port at once. No other address answers anything.
    private static func network(withSamsungAt tvHost: String) throws -> TestNetwork {
        let json = try BrandAnswers.samsungJSON()
        var network = TestNetwork()
        network.isMulticastEntitled = true
        network.http = FakeHTTPClient { request in
            guard request.url.host == tvHost else { throw await silence(for: request.timeout) }
            guard request.url.port == 8001 else { throw TransportError.connectionRefused }
            return HTTPResponse(status: 200, body: json)
        }
        network.webSockets = FakeWebSocketConnector { request in
            guard request.url.host == tvHost else { throw await silence(for: request.connectTimeout) }
            throw TransportError.connectionRefused
        }
        network.streams = FakeStreamConnector { request in
            guard request.host == tvHost else { throw await silence(for: request.connectTimeout) }
            guard request.port == 8001 else { throw TransportError.connectionRefused }
            return FakeStreamConnection()
        }
        return network
    }

    /// How a connection to an address that nobody uses ends.
    private static func silence(for timeout: Duration) async -> TransportError {
        try? await Task.sleep(for: timeout)
        return .timedOut
    }
}
