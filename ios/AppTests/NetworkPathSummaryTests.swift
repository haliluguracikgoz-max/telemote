import Testing

@testable import Telemote

/// Which network changes make the session try a TV that did not answer at once (#21). The
/// addresses are test data.
@Suite("Network path changes")
struct NetworkPathSummaryTests {
    private let wifi = NetworkPathSummary(isSatisfied: true, interface: "wifi:en0", gateways: ["192.168.1.1"])
    private let otherWiFi = NetworkPathSummary(isSatisfied: true, interface: "wifi:en0", gateways: ["10.0.0.1"])
    private let cellular = NetworkPathSummary(isSatisfied: true, interface: "cellular:pdp_ip0", gateways: [])
    private let offline = NetworkPathSummary(isSatisfied: false, interface: nil, gateways: [])

    @Test func theFirstUpdateOnlyDescribesTheNetwork() {
        #expect(!NetworkPathSummary.isWorthRetrying(from: nil, to: wifi))
        #expect(!NetworkPathSummary.isWorthRetrying(from: nil, to: offline))
    }

    @Test func aNetworkThatComesBackCounts() {
        #expect(NetworkPathSummary.isWorthRetrying(from: offline, to: wifi))
        #expect(NetworkPathSummary.isWorthRetrying(from: offline, to: cellular))
    }

    @Test func anotherInterfaceOrNetworkCounts() {
        #expect(NetworkPathSummary.isWorthRetrying(from: cellular, to: wifi))
        #expect(NetworkPathSummary.isWorthRetrying(from: wifi, to: cellular))
        #expect(NetworkPathSummary.isWorthRetrying(from: wifi, to: otherWiFi))
    }

    @Test func updatesThatChangeNothingDoNotCount() {
        #expect(!NetworkPathSummary.isWorthRetrying(from: wifi, to: wifi))
        #expect(!NetworkPathSummary.isWorthRetrying(from: cellular, to: cellular))
    }

    @Test func aLostNetworkLeavesNothingToTry() {
        #expect(!NetworkPathSummary.isWorthRetrying(from: wifi, to: offline))
        #expect(!NetworkPathSummary.isWorthRetrying(from: offline, to: offline))
    }
}
