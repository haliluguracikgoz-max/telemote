import Foundation
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// Why nothing answered at a typed address (issue #28). The phone is 192.168.1.10 on a /24.
@Suite("Reachability of a typed address")
struct ReachabilityTests {
    private static let tvHost = "192.168.1.20"
    /// On another subnet, behind the router.
    private static let distantHost = "192.168.2.20"

    // MARK: - Networks

    @Test func withoutWiFiOrEthernetThereIsNoNetwork() async {
        let cellular = NetworkInterface(name: "pdp_ip0", address: "10.20.30.40", netmask: "255.255.255.255")
        for interfaces in [[], [cellular]] {
            var network = TestNetwork()
            network.interfaces = TestInterfaces(interfaces)
            let problem = await network.service().reachabilityProblem(host: Self.tvHost)
            #expect(problem == .noNetwork)
        }
    }

    @Test func anAddressOutsideTheSubnetIsOnAnotherNetwork() async {
        let problem = await TestNetwork().service().reachabilityProblem(host: Self.distantHost)
        #expect(problem == .otherNetwork(deviceAddress: "192.168.1.10"))
    }

    /// A TV of this network that is off, an IPv6 address, and input that is no TV's address.
    @Test(arguments: ["192.168.1.20", "fe80::1%en0", "127.0.0.1", "203.0.113.9", "tv.local", ""])
    func nothingHereExplainsTheRest(_ input: String) async {
        let problem = await TestNetwork().service().reachabilityProblem(host: input)
        #expect(problem == nil)
    }

    /// A TV can use this phone's own hotspot, which is not a Wi-Fi interface.
    @Test func aTVOnThePhonesHotspotIsOnItsNetwork() async {
        var network = TestNetwork()
        network.interfaces = TestInterfaces([
            NetworkInterface(name: "bridge100", address: "172.20.10.1", netmask: "255.255.255.240")
        ])
        let onTheHotspot = await network.service().reachabilityProblem(host: "172.20.10.2")
        #expect(onTheHotspot == nil)
        let elsewhere = await network.service().reachabilityProblem(host: Self.tvHost)
        #expect(elsewhere == .noNetwork)
    }

    // MARK: - Blocked connections

    /// The typed address itself is checked, or the nearest host when the address is on another
    /// network: iOS does not block what leaves through the router.
    @Test func blockedConnectionsMeanDenied() async {
        for (input, checkedHost) in [(Self.tvHost, Self.tvHost), (Self.distantHost, "192.168.1.9")] {
            let checker = FakeConnectionChecker { _ in .blocked }
            var network = TestNetwork()
            network.connectionChecker = checker
            let problem = await network.service().reachabilityProblem(host: input)
            #expect(problem == .localNetworkDenied)
            #expect(checker.hosts == [checkedHost, checkedHost])
        }
    }

    /// iOS may block a connection for a moment: one blocked check proves nothing.
    @Test func aBlockThatEndsIsNoProblem() async {
        let checks = TestCounter()
        var network = TestNetwork()
        network.connectionChecker = FakeConnectionChecker { _ in checks.next() == 1 ? .blocked : .silent }
        let problem = await network.service().reachabilityProblem(host: Self.tvHost)
        #expect(problem == nil)
    }

    /// Never a block while anything on the local network answers, whatever the checks say.
    @Test func anAnswerInTheRunningScanRulesABlockOut() async throws {
        var network = TestNetwork()
        network.interfaces = .small
        network.http = try rokuHTTP(host: "192.168.1.21")
        network.streams = tvStreams(host: "192.168.1.21", port: 8060)
        network.connectionChecker = FakeConnectionChecker { _ in .blocked }
        let service = network.service()
        let recorder = SnapshotRecorder(service.discover())
        defer { recorder.stop() }

        #expect(await recorder.wait { $0.access == .granted } != nil)
        let problem = await service.reachabilityProblem(host: Self.tvHost)
        #expect(problem == nil)
    }

    /// A refusal that the running scan knows of needs no check. Once the scan is over, only checks
    /// can tell.
    @Test func aRefusalInTheRunningScanIsKnownAtOnce() async {
        let checker = FakeConnectionChecker { _ in .unknown }
        var network = TestNetwork()
        network.interfaces = .small
        network.connectionChecker = checker
        network.bonjour = FakeBonjourBrowser(events: [.permissionDenied])
        let service = network.service()
        let recorder = SnapshotRecorder(service.discover())
        defer { recorder.stop() }

        #expect(await recorder.wait { $0.access == .denied } != nil)
        let duringTheScan = await service.reachabilityProblem(host: Self.tvHost)
        #expect(duringTheScan == .localNetworkDenied)
        #expect(!checker.hosts.contains(Self.tvHost))
        recorder.stop()
        #expect(await eventually { service.scanAccess.value == nil })
        let afterwards = await service.reachabilityProblem(host: Self.tvHost)
        #expect(afterwards == nil)
        #expect(checker.hosts.contains(Self.tvHost))
    }

    @Test func returnsAtOnceWhenTheCallerIsCancelled() async {
        var network = TestNetwork()
        network.connectionChecker = FakeConnectionChecker { _ in .blocked }
        var configuration = DiscoveryService.Configuration.fast
        configuration.blockedAfter = .seconds(30)
        let service = network.service(configuration)
        let clock = ContinuousClock()
        let started = clock.now
        let caller = Task { await service.reachabilityProblem(host: Self.tvHost) }
        try? await Task.sleep(for: .milliseconds(50))
        caller.cancel()
        let problem = await caller.value
        #expect(problem == nil)
        #expect(clock.now - started < .seconds(5))
    }
}
