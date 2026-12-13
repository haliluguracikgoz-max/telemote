import Foundation
import OnboardingFeature
import PairingFeature
import RemoteCore
import Testing

@testable import Telemote

/// "Test again" in the troubleshooting center: the VPN check, the local network permission, and
/// the network topics with and without a known TV.
@MainActor
@Suite("Troubleshooting checks")
struct TroubleshootingChecksTests: AppModelTesting {
    private let livingRoom = TVDevice(tvProtocol: .rokuECP, name: "Living room", host: "192.168.1.20")
    private let bedroom = TVDevice(tvProtocol: .rokuECP, name: "Bedroom", host: "192.168.1.21")

    @Test func theVPNCheckPassesOnceTheVPNIsOff() async {
        await withChecks(discovery: StaticTVDiscovery(devices: []), isVPNActive: true) { checks in
            #expect(await checks.run(.vpn, for: nil) == .failed(nil))
        }
        await withChecks(discovery: StaticTVDiscovery(devices: []), isVPNActive: false) { checks in
            #expect(await checks.run(.vpn, for: nil) == .passed)
        }
    }

    @Test func theLocalNetworkCheckPassesWhenIOSAllowsIt() async {
        await withChecks(discovery: StaticTVDiscovery(devices: [])) { checks in
            #expect(await checks.run(.localNetworkPermission, for: nil) == .passed)
        }
    }

    @Test func theLocalNetworkCheckFailsWhileIOSRefuses() async {
        await withChecks(discovery: ScriptedDiscovery(updates: [.access(.undetermined), .access(.denied)])) { checks in
            #expect(await checks.run(.localNetworkPermission, for: nil) == .failed(nil))
        }
    }

    @Test func aSearchThatEndsUnrefusedMeansLocalNetworkAccess() async {
        await withChecks(discovery: ScriptedDiscovery(updates: [.access(.undetermined), .searchFinished])) { checks in
            #expect(await checks.run(.localNetworkPermission, for: livingRoom) == .passed)
        }
    }

    @Test func withoutATVAnyTVThatAnswersPasses() async {
        await withChecks(discovery: StaticTVDiscovery(devices: [livingRoom])) { checks in
            #expect(await checks.run(.sameNetwork, for: nil) == .passed)
        }
    }

    @Test func withoutATVAnEmptySearchFails() async {
        await withChecks(discovery: ScriptedDiscovery(updates: [.devices([]), .searchFinished])) { checks in
            #expect(await checks.run(.clientIsolation, for: nil) == .failed(nil))
        }
    }

    @Test func aSilentScanFailsAfterTheTimeout() async {
        await withChecks(discovery: ScriptedDiscovery(updates: []), scanTimeout: .milliseconds(50)) { checks in
            #expect(await checks.run(.tvPower(nil), for: nil) == .failed(nil))
        }
    }

    @Test func aTVBeingPairedMustAnswerAtItsAddress() async {
        await withChecks(discovery: StaticTVDiscovery(devices: [livingRoom])) { checks in
            #expect(await checks.run(.tvPower(.roku), for: livingRoom) == .passed)
            #expect(await checks.run(.tvPower(.roku), for: bedroom) == .failed(.unreachable))
        }
    }

    @Test func aTVTheAppCanNeverControlFails() async {
        let discovery = ScriptedDiscovery(probeResult: .unsupported(livingRoom))
        await withChecks(discovery: discovery) { checks in
            #expect(await checks.run(.tvSettings(nil), for: livingRoom) == .failed(.unsupported))
        }
    }

    @Test func theRemotesTVIsTriedThroughTheSession() async throws {
        let environment = makeEnvironment()
        defer { remove(environment) }
        let tv = TVDevice(tvProtocol: .demo, name: "Den", host: "demo.invalid")
        try await environment.sessions.connect(to: tv)
        let checks = TroubleshootingChecks(
            sessions: environment.sessions,
            discovery: ScriptedDiscovery(),
            isVPNActive: { false }
        )
        #expect(await checks.run(.sameNetwork, for: tv) == .passed)
        await environment.sessions.disconnect()
    }

    @Test func actionsAreNeverTested() async {
        await withChecks(discovery: StaticTVDiscovery(devices: [livingRoom])) { checks in
            #expect(await checks.run(.findIPAddress(nil), for: livingRoom) == .failed(nil))
            #expect(await checks.run(.pairAgain, for: livingRoom) == .failed(nil))
        }
    }

    private func withChecks(
        discovery: any TVDiscovering,
        isVPNActive: Bool = false,
        scanTimeout: Duration = .seconds(2),
        _ body: (TroubleshootingChecks) async -> Void
    ) async {
        let environment = makeEnvironment()
        defer { remove(environment) }
        let checks = TroubleshootingChecks(
            sessions: environment.sessions,
            discovery: discovery,
            isVPNActive: { isVPNActive },
            scanTimeout: scanTimeout
        )
        await body(checks)
    }
}

@Suite("VPN status")
struct VPNStatusTests {
    @Test func aTunnelInterfaceMeansAVPN() {
        #expect(VPNStatus.containsTunnel(["en0", "utun4"]))
        #expect(VPNStatus.containsTunnel(["ipsec0"]))
        #expect(VPNStatus.containsTunnel(["ppp0"]))
    }

    @Test func wiFiAndCellularAloneMeanNoVPN() {
        #expect(!VPNStatus.containsTunnel(["en0", "pdp_ip0"]))
        #expect(!VPNStatus.containsTunnel([]))
    }
}

/// A scanner that reports `updates`, then keeps the scan open until it is cancelled, and answers
/// every probe with `probeResult`.
struct ScriptedDiscovery: TVDiscovering {
    var updates: [DiscoveryUpdate] = []
    var probeResult: ProbeResult = .notFound

    func scan() -> AsyncStream<DiscoveryUpdate> {
        let updates = updates
        return AsyncStream { continuation in
            for update in updates {
                continuation.yield(update)
            }
        }
    }

    func probe(host: String) async throws -> ProbeResult {
        probeResult
    }
}
