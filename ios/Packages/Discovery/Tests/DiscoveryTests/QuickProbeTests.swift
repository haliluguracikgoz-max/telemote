import Foundation
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// The sweep's quick look at one host: one connection at a time, and no second one to an address
/// that stays silent.
@Suite("Quick probe")
struct QuickProbeTests {
    private static let host = "192.168.1.20"

    private static func quickProbe(
        _ network: TestNetwork,
        brands: [ProbeBrand] = ProbeBrand.allCases
    ) async -> BrandProber.Report {
        await BrandProber(dependencies: network.dependencies).quickProbe(
            host: host,
            brands: brands,
            connectTimeout: .seconds(3),
            timeout: .seconds(4)
        )
    }

    /// TCP connections succeed on `openPorts`, stay silent on `silentPorts` and are refused
    /// everywhere else. HTTP and WebSocket connections are refused.
    private static func network(openPorts: Set<UInt16>, silentPorts: Set<UInt16> = []) -> TestNetwork {
        var network = TestNetwork()
        network.http = FakeHTTPClient { _ in throw TransportError.connectionRefused }
        network.webSockets = FakeWebSocketConnector { _ in throw TransportError.connectionRefused }
        network.streams = FakeStreamConnector { request in
            if openPorts.contains(request.port) {
                return FakeStreamConnection()
            }
            throw silentPorts.contains(request.port) ? TransportError.timedOut : TransportError.connectionRefused
        }
        return network
    }

    @Test func aSilentHostTakesOneConnection() async {
        let network = Self.network(openPorts: [], silentPorts: [8001])
        let report = await Self.quickProbe(network)
        #expect(!report.hostResponded)
        #expect(network.streams.requestedEndpoints == ["192.168.1.20:8001"])
        #expect(network.streams.requests.first?.connectTimeout == .seconds(3))
        #expect(network.http.requests.isEmpty)
        #expect(network.webSockets.requests.isEmpty)
    }

    /// A refused port shows that the host exists: the other brands' ports, and the second ports of
    /// Samsung and LG, are tried right away.
    @Test func aHostThatRefusesIsAskedForEveryBrand() async {
        let network = Self.network(openPorts: [])
        let report = await Self.quickProbe(network)
        #expect(report.candidates.isEmpty)
        #expect(report.respondedBrands == ProbeBrand.everyBrand)
        #expect(network.streams.requests.map(\.port) == [8001, 3001, 8060, 6466])
        #expect(network.http.requests.map(\.url.absoluteString) == ["https://192.168.1.20:8002/api/v2/"])
        #expect(network.webSockets.requests.map(\.url.absoluteString) == ["ws://192.168.1.20:3000/"])
    }

    /// Once the host is known to exist, a silent port does not end the look; it stays due for the
    /// patient pass.
    @Test func aSilentPortOfAnExistingHostIsLeftToThePatientPass() async {
        let network = Self.network(openPorts: [], silentPorts: [3001])
        let report = await Self.quickProbe(network)
        #expect(report.respondedBrands == [.samsung, .roku, .androidTV])
        #expect(network.streams.requests.map(\.port) == [8001, 3001, 8060, 6466])
    }

    /// The open port gets the brand's probe, with the long timeout, and the TV is reported at once.
    @Test func anOpenPortGetsItsBrandsProbe() async throws {
        let json = try BrandAnswers.samsungJSON()
        var network = Self.network(openPorts: [8001, 6466])
        network.http = FakeHTTPClient { _ in HTTPResponse(status: 200, body: json) }
        let report = await Self.quickProbe(network)
        #expect(report.candidates.map(\.tvProtocol) == [.samsungTizen])
        #expect(report.respondedBrands == [.samsung])
        #expect(network.http.requests.map(\.url.absoluteString) == ["http://192.168.1.20:8001/api/v2/"])
        #expect(network.http.requests.first?.timeout == .seconds(4))
        #expect(network.streams.requests.map(\.port) == [8001])
    }

    /// A TV that accepts the connection but is too slow with its answer stays due.
    @Test func anOpenPortWithoutAnAnswerStaysDue() async {
        var network = Self.network(openPorts: [8001])
        network.http = FakeHTTPClient { _ in throw TransportError.timedOut }
        let report = await Self.quickProbe(network)
        #expect(report.candidates.isEmpty)
        #expect(report.respondedBrands == [.lg, .roku, .androidTV])
    }

    /// The connection itself identifies an Android TV: there is no second one.
    @Test func anAndroidTVTakesOneConnection() async {
        let network = Self.network(openPorts: [6466])
        let report = await Self.quickProbe(network, brands: [.androidTV, .samsung])
        #expect(report.candidates.map(\.tvProtocol) == [.androidTVRemote])
        #expect(network.streams.requests.map(\.port) == [6466])
    }
}
