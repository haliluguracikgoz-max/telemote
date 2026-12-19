import Discovery
import RemoteCore
import Testing

@testable import OnboardingFeature

@Suite("Live discovery bridge")
struct LiveTVDiscoveryTests {
    private let oldSamsung = Samples.tv(.samsungTizen, name: "Bedroom TV", host: "192.168.1.62")

    private func result(_ device: TVDevice, _ support: TVSupport = .supported) -> DiscoveryResult {
        DiscoveryResult(device: device, sources: [.bonjour], support: support, isKnown: false)
    }

    @Test func theFirstSnapshotSendsAccessAndBothLists() {
        var translator = DiscoverySnapshotTranslator()
        let updates = translator.updates(for: DiscoverySnapshot())
        let expected: [DiscoveryUpdate] = [.access(.undetermined), .devices([]), .unsupported([])]
        #expect(updates == expected)
    }

    @Test func listsTVsThatNeedASettingAndCountsTVsTheAppCanNeverControl() {
        var translator = DiscoverySnapshotTranslator()
        let snapshot = DiscoverySnapshot(
            results: [
                result(Samples.samsung),
                result(Samples.roku, .needsSettingChange(.rokuMobileControl)),
                result(oldSamsung, .unsupported(.encryptedPairing)),
            ],
            access: .granted,
            network: .available
        )
        let updates = translator.updates(for: snapshot)
        let expected: [DiscoveryUpdate] = [
            .access(.granted),
            .network(isAvailable: true),
            .devices([Samples.samsung, Samples.roku]),
            .unsupported([oldSamsung]),
        ]
        #expect(updates == expected)
    }

    @Test func sendsOnlyWhatChanged() {
        var translator = DiscoverySnapshotTranslator()
        var snapshot = DiscoverySnapshot(results: [result(Samples.samsung)], access: .granted, network: .available)
        _ = translator.updates(for: snapshot)
        let unchanged = translator.updates(for: snapshot)
        #expect(unchanged.isEmpty)

        snapshot.results.append(result(Samples.lg))
        let grown = translator.updates(for: snapshot)
        let expected: [DiscoveryUpdate] = [.devices([Samples.samsung, Samples.lg])]
        #expect(grown == expected)
    }

    @Test func reportsTheEndOfTheFirstSearchOnce() {
        var translator = DiscoverySnapshotTranslator()
        var snapshot = DiscoverySnapshot(results: [result(Samples.samsung)], access: .granted, isSearching: true)
        let searching = translator.updates(for: snapshot)
        #expect(!searching.contains(.searchFinished))

        snapshot.isSearching = false
        let finished = translator.updates(for: snapshot)
        #expect(finished == [.searchFinished])

        snapshot.isSearching = true
        let sweeping = translator.updates(for: snapshot)
        #expect(sweeping.isEmpty)
        snapshot.isSearching = false
        let swept = translator.updates(for: snapshot)
        #expect(swept.isEmpty)
    }

    @Test func reportsTheNetworkOnlyOnceItIsKnown() {
        var translator = DiscoverySnapshotTranslator()
        var snapshot = DiscoverySnapshot(network: .unknown)
        let first = translator.updates(for: snapshot)
        #expect(!first.contains(.network(isAvailable: true)))
        #expect(!first.contains(.network(isAvailable: false)))

        snapshot.network = .unavailable
        let offline = translator.updates(for: snapshot)
        #expect(offline == [.network(isAvailable: false)])
        snapshot.network = .available
        let online = translator.updates(for: snapshot)
        #expect(online == [.network(isAvailable: true)])
    }

    @Test func reportsTVsThatDoNotRespond() {
        var translator = DiscoverySnapshotTranslator()
        var snapshot = DiscoverySnapshot(access: .granted, network: .available)
        _ = translator.updates(for: snapshot)

        let device = Samples.samsung
        snapshot.unreachableTVs = [
            UnreachableTV(id: "uuid:1", tvProtocol: .samsungTizen, host: "192.168.1.20", knownDevice: device),
            UnreachableTV(id: "uuid:2", tvProtocol: .samsungTizen, host: "192.168.1.21"),
        ]
        let reported = translator.updates(for: snapshot)
        let expected = [
            UnresponsiveTV(id: "uuid:1", tvProtocol: .samsungTizen, host: "192.168.1.20", knownDevice: device),
            UnresponsiveTV(id: "uuid:2", tvProtocol: .samsungTizen, host: "192.168.1.21"),
        ]
        #expect(reported == [.unresponsive(expected)])
        let unchanged = translator.updates(for: snapshot)
        #expect(unchanged.isEmpty)

        snapshot.unreachableTVs = []
        let silent = translator.updates(for: snapshot)
        #expect(silent == [.unresponsive([])])
    }

    @Test func theAnswerOfSuchATVComesFirst() {
        // The list takes the TV over at once: nothing in between says that it only fell silent.
        var translator = DiscoverySnapshotTranslator()
        var snapshot = DiscoverySnapshot(access: .granted)
        snapshot.unreachableTVs = [UnreachableTV(id: "uuid:1", tvProtocol: .samsungTizen, host: "192.168.1.20")]
        _ = translator.updates(for: snapshot)

        snapshot.unreachableTVs = []
        snapshot.results = [result(Samples.samsung)]
        let answered = translator.updates(for: snapshot)
        let expected: [DiscoveryUpdate] = [.devices([Samples.samsung]), .unresponsive([])]
        #expect(answered == expected)
    }

    @Test func theStaticScannerReportsThemToo() async {
        let tv = Samples.unresponsiveSamsung
        var updates: [DiscoveryUpdate] = []
        for await update in StaticTVDiscovery(devices: [Samples.lg], unresponsiveTVs: [tv]).scan().prefix(3) {
            updates.append(update)
        }
        let expected: [DiscoveryUpdate] = [.access(.granted), .devices([Samples.lg]), .unresponsive([tv])]
        #expect(updates == expected)
    }

    @Test func mapsLocalNetworkAccess() {
        #expect(LocalNetworkAccess(DiscoverySnapshot.Access.undetermined) == .undetermined)
        #expect(LocalNetworkAccess(DiscoverySnapshot.Access.granted) == .granted)
        #expect(LocalNetworkAccess(DiscoverySnapshot.Access.denied) == .denied)
    }

    @Test func mapsWhatIsInTheWayOfAnAddress() {
        #expect(UnreachableReason(ReachabilityProblem.noNetwork) == .noNetwork)
        #expect(UnreachableReason(ReachabilityProblem.localNetworkDenied) == .localNetworkDenied)
        let otherNetwork = ReachabilityProblem.otherNetwork(deviceAddress: "10.0.0.5")
        #expect(UnreachableReason(otherNetwork) == .otherNetwork(deviceAddress: "10.0.0.5"))
    }

    @Test func identificationBecomesAProbeResult() {
        let found = LiveTVDiscovery.probeResult(for: .found(result(Samples.samsung)))
        #expect(found == .found(Samples.samsung))

        let rokuResult = result(Samples.roku, .needsSettingChange(.rokuMobileControl))
        let needsSetting = LiveTVDiscovery.probeResult(for: .found(rokuResult))
        #expect(needsSetting == .found(Samples.roku))

        let oldSamsungResult = result(oldSamsung, .unsupported(.encryptedPairing))
        let unsupported = LiveTVDiscovery.probeResult(for: .found(oldSamsungResult))
        #expect(unsupported == .unsupported(oldSamsung))

        #expect(LiveTVDiscovery.probeResult(for: .unrecognizedDevice) == .notFound)
        #expect(LiveTVDiscovery.probeResult(for: .noResponse) == .notFound)
    }
}
