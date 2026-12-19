import Foundation
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// The sweep's look for one brand at one host: one connection, and no second one to an address that
/// stays silent.
@Suite("Sweep probe")
struct SweepProbeTests {
    private static let host = "192.168.1.20"

    private static func look(for brand: ProbeBrand, in network: TestNetwork) async -> BrandProber.Report {
        await BrandProber(dependencies: network.dependencies)
            .look(for: brand, at: host, connectTimeout: .seconds(3), timeout: .seconds(4))
    }

    /// The host accepts TCP connections on `openPorts`, and refuses every other connection.
    private static func network(openPorts: Set<UInt16> = []) -> TestNetwork {
        var network = TestNetwork()
        network.http = FakeHTTPClient { _ in throw TransportError.connectionRefused }
        network.webSockets = FakeWebSocketConnector { _ in throw TransportError.connectionRefused }
        network.streams = FakeStreamConnector { request in
            guard openPorts.contains(request.port) else { throw TransportError.connectionRefused }
            return FakeStreamConnection()
        }
        return network
    }

    /// Nobody answered, or the connection did not get out: only the second one may be iOS's doing.
    @Test(arguments: [
        (TransportError.timedOut, ConnectionResult.silent),
        (TransportError.connectionFailed, ConnectionResult.failed),
    ])
    func aSilentHostTakesOneConnection(_ error: TransportError, result: ConnectionResult) async {
        var network = TestNetwork()
        network.streams = FakeStreamConnector(failingWith: error)
        let report = await Self.look(for: .samsung, in: network)
        #expect(!report.hostResponded)
        #expect(report.connections == [result])
        #expect(network.streams.requestedEndpoints == ["192.168.1.20:8001"])
        #expect(network.streams.requests.first?.connectTimeout == .seconds(3))
        #expect(network.http.requests.isEmpty)
    }

    /// A refusal shows that the host exists, so the second ports of Samsung and LG are tried at once.
    @Test func aRefusedPortLeadsToTheSecondOne() async {
        let network = Self.network()
        for brand in ProbeBrand.allCases {
            let report = await Self.look(for: brand, in: network)
            #expect(report.candidates.isEmpty)
            #expect(report.respondedBrands == [brand])
            #expect(report.refusedBrands == [brand])
            #expect(report.connections == [.refused])
        }
        #expect(network.streams.requests.map(\.port) == [8001, 3001, 8060, 6466])
        #expect(network.http.requests.map(\.url.absoluteString) == ["https://192.168.1.20:8002/api/v2/"])
        #expect(network.webSockets.requests.map(\.url.absoluteString) == ["ws://192.168.1.20:3000/"])
    }

    /// The open port gets the brand's probe, with the long timeout.
    @Test func anOpenPortGetsItsBrandsProbe() async throws {
        let json = try BrandAnswers.samsungJSON()
        var network = Self.network(openPorts: [8001])
        network.http = FakeHTTPClient { _ in HTTPResponse(status: 200, body: json) }
        let report = await Self.look(for: .samsung, in: network)
        #expect(report.candidates.map(\.tvProtocol) == [.samsungTizen])
        #expect(report.respondedBrands == [.samsung])
        #expect(report.refusedBrands.isEmpty)
        #expect(network.http.requests.map(\.url.absoluteString) == ["http://192.168.1.20:8001/api/v2/"])
        #expect(network.http.requests.first?.timeout == .seconds(4))
        #expect(network.streams.requests.map(\.port) == [8001])
    }

    /// A TV that accepts the connection but is too slow with its answer exists, and its brand stays due.
    @Test func anOpenPortWithoutAnAnswerStaysDue() async {
        var network = Self.network(openPorts: [8001])
        network.http = FakeHTTPClient { _ in throw TransportError.timedOut }
        let report = await Self.look(for: .samsung, in: network)
        #expect(report.hostResponded)
        #expect(report.candidates.isEmpty)
        #expect(report.respondedBrands.isEmpty)
    }

    /// The connection itself identifies an Android TV: there is no second one.
    @Test func anAndroidTVTakesOneConnection() async {
        let network = Self.network(openPorts: [6466])
        let report = await Self.look(for: .androidTV, in: network)
        #expect(report.candidates.map(\.tvProtocol) == [.androidTVRemote])
        #expect(network.streams.requests.map(\.port) == [6466])
    }
}
