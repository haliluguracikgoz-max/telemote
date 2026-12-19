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

    @Test func aListedTVDoesNotProveLocalNetworkAccess() async {
        // Bonjour alone can list a TV while iOS blocks the app's own connections (#28).
        let blocked = ScriptedDiscovery(updates: [.access(.undetermined), .devices([livingRoom]), .access(.denied)])
        await withChecks(discovery: blocked) { checks in
            #expect(await checks.run(.localNetworkPermission, for: nil) == .failed(nil))
        }
    }

    @Test func grantedAccessWithoutATVIsNoLocalNetworkProblem() async {
        // The search goes on for minutes (#28): no TV answering within the scan's limit is no
        // local network problem, but it fails the checks that need a TV to answer.
        let quiet = ScriptedDiscovery(updates: [.access(.granted), .devices([])])
        await withChecks(discovery: quiet, scanTimeout: .milliseconds(50)) { checks in
            #expect(await checks.run(.localNetworkPermission, for: nil) == .passed)
            #expect(await checks.run(.sameNetwork, for: nil) == .failed(nil))
        }
    }

    @Test func aScanThatIOSDoesNotRefuseMeansLocalNetworkAccess() async {
        // iOS refuses a browse at once; the access stays undetermined until something answers.
        let searching = ScriptedDiscovery(updates: [.access(.undetermined), .devices([])])
        await withChecks(discovery: searching, accessGrace: .milliseconds(50)) { checks in
            #expect(await checks.run(.localNetworkPermission, for: livingRoom) == .passed)
        }
    }

    @Test func aFinishedSearchDoesNotDecideLocalNetworkAccess() async {
        let ended = ScriptedDiscovery(updates: [.access(.undetermined), .searchFinished, .access(.denied)])
        await withChecks(discovery: ended) { checks in
            #expect(await checks.run(.localNetworkPermission, for: nil) == .failed(nil))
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

    @Test func aTVThatDoesNotRespondDecidesNothing() async {
        // It announces itself but answers nothing (#28): no TV was found, and access stays open.
        let tv = UnresponsiveTV(id: "uuid:tv-1", tvProtocol: .samsungTizen, host: livingRoom.host)
        let search = ScriptedDiscovery(updates: [.unresponsive([tv]), .searchFinished])
        await withChecks(discovery: search) { checks in
            #expect(await checks.run(.sameNetwork, for: nil) == .failed(nil))
        }
        let blocked = ScriptedDiscovery(updates: [.unresponsive([tv]), .access(.denied)])
        await withChecks(discovery: blocked) { checks in
            #expect(await checks.run(.localNetworkPermission, for: nil) == .failed(nil))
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
            #expect(await checks.run(.restartTV(.roku), for: livingRoom) == .passed)
            #expect(await checks.run(.restartTV(.roku), for: bedroom) == .failed(.unreachable))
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

    @Test func aTVBeingPairedWhoseSettingsRefuseTheAppFailsTheSettingsCheck() async {
        // A Roku with "Control by mobile apps" off answers a probe but refuses a connection.
        let discovery = StaticTVDiscovery(devices: [livingRoom])
        let refuse: @Sendable () async throws -> Void = { throw TVError.limitedMode }
        await withChecks(discovery: discovery, connectWithoutPairing: refuse) { checks in
            #expect(await checks.run(.tvSettings(.roku), for: livingRoom) == .failed(.limitedMode))
            // The TV is on and on the network: those topics pass.
            #expect(await checks.run(.tvPower(.roku), for: livingRoom) == .passed)
            #expect(await checks.run(.sameNetwork, for: livingRoom) == .passed)
        }
    }

    @Test func aTVBeingPairedThatAcceptsAConnectionPassesTheSettingsCheck() async {
        let accept: @Sendable () async throws -> Void = {}
        await withChecks(discovery: StaticTVDiscovery(devices: [livingRoom]), connectWithoutPairing: accept) { checks in
            #expect(await checks.run(.tvSettings(.roku), for: livingRoom) == .passed)
        }
    }

    @Test func aTVThatAsksForPairingPassesTheSettingsCheck() async {
        let discovery = StaticTVDiscovery(devices: [livingRoom])
        let askForPairing: @Sendable () async throws -> Void = { throw TVError.pairingRequired }
        await withChecks(discovery: discovery, connectWithoutPairing: askForPairing) { checks in
            #expect(await checks.run(.tvSettings(.samsung), for: livingRoom) == .passed)
        }
    }

    @Test func theSettingsCheckConnectsOnlyToATVThatAnswers() async {
        let attempts = CallCounter()
        let connect: @Sendable () async throws -> Void = { await attempts.record() }
        await withChecks(discovery: StaticTVDiscovery(devices: []), connectWithoutPairing: connect) { checks in
            #expect(await checks.run(.tvSettings(.roku), for: livingRoom) == .failed(.unreachable))
        }
        #expect(await attempts.calls == 0)
    }

    @Test func thePairingControllerConnectsWithoutPairingUI() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let tv = TVDevice(tvProtocol: .demo, name: "Lounge", host: "lounge.demo.invalid")
        let attempt = PairingAttempt(device: tv, sessions: environment.sessions, credentials: environment.credentials)

        try await attempt.connectWithoutPairing()
        let controller = try #require(await attempt.controller())
        #expect(await controller.state.connection == .connected)
        await controller.disconnect()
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
        accessGrace: Duration = .seconds(2),
        connectWithoutPairing: (@Sendable () async throws -> Void)? = nil,
        _ body: (TroubleshootingChecks) async -> Void
    ) async {
        let environment = makeEnvironment()
        defer { remove(environment) }
        let checks = TroubleshootingChecks(
            sessions: environment.sessions,
            discovery: discovery,
            isVPNActive: { isVPNActive },
            scanTimeout: scanTimeout,
            accessGrace: accessGrace,
            connectWithoutPairing: connectWithoutPairing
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

/// Counts calls made from any task.
actor CallCounter {
    private(set) var calls = 0

    func record() {
        calls += 1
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
