import Foundation
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import Discovery

/// What a scan tells about local network access, and what it does once connections get out (issue
/// #28).
@Suite("Local network access")
struct AccessTests {
    // MARK: - Blocked connections

    /// Bonjour reports the TV, but iOS blocks every connection. The scan says so, and finds the TV
    /// by itself once the block ends.
    @Test func aTVThatOnlyBonjourReachesIsFoundOnceTheBlockEnds() async throws {
        let isOpen = TestFlag()
        let tvHost = FreshInstallTests.tvHost
        let airPlay = try FreshInstallTests.samsungAirPlay()
        var network = TestNetwork()
        network.interfaces = .small
        network.bonjour = FakeBonjourBrowser(events: [.found(airPlay)], addresses: [airPlay.name: [tvHost]])
        network.http = try FreshInstallTests.samsungHTTP { isOpen.isSet }
        network.streams = tvStreams(host: tvHost, port: 8001) { isOpen.isSet }
        network.connectionChecker = FakeConnectionChecker { _ in isOpen.isSet ? .silent : .blocked }
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }

        let blocked = await recorder.wait { $0.access == .denied }
        #expect(blocked?.results.isEmpty == true)
        // The first sweep asked everybody in vain, and the next one is a minute away.
        let streams = network.streams
        #expect(await eventually { streams.requests.count >= TestInterfaces.connectionsOfASmallSweep })
        isOpen.set()
        let found = await recorder.wait(timeout: .seconds(20)) { !$0.devices.isEmpty }
        #expect(found?.devices.map(\.host) == [tvHost])
        #expect(found?.access == .granted)
    }

    /// While iOS's prompt is up, every multicast search fails. That must not turn multicast off for
    /// the rest of the scan.
    @Test func multicastIsTriedAgainOnceConnectionsGetOut() async throws {
        let prompt = TestFlag()
        let bonjour = ScriptedBonjourBrowser()
        var network = TestNetwork()
        network.interfaces = .small
        network.isMulticastEntitled = true
        network.bonjour = bonjour
        network.channel = FakeDatagramChannel(failsMulticast: !prompt.isSet)
        let saved = TVDevice(tvProtocol: .rokuECP, name: "Den", host: "192.168.1.20")
        let recorder = SnapshotRecorder(network.service().discover(knownDevices: [saved]))
        defer { recorder.stop() }

        // The first round fell back to unicast searches, which go to the saved TV.
        let channel = network.channel
        #expect(await eventually { !channel.sent.isEmpty && bonjour.isBrowsing })
        prompt.set()
        bonjour.report(.found(FreshInstallTests.appleTV))
        let active = await recorder.wait(timeout: .seconds(20)) { $0.isMulticastActive }
        #expect(active != nil)
    }

    /// A check can be wrong. The scan goes on while the checks say blocked, and one answer outweighs
    /// them for good: no more checks run.
    @Test func anAnswerOutweighsBlockedChecks() async throws {
        let isAwake = TestFlag()
        let checker = FakeConnectionChecker { _ in .blocked }
        var network = TestNetwork()
        network.interfaces = .small
        network.http = try FreshInstallTests.samsungHTTP { isAwake.isSet }
        network.streams = tvStreams(host: FreshInstallTests.tvHost, port: 8001) { isAwake.isSet }
        network.connectionChecker = checker
        var configuration = DiscoveryService.Configuration.fast
        configuration.sweepSchedule = [.zero, .milliseconds(500)]
        configuration.resweepInterval = .milliseconds(500)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        #expect(await recorder.wait { $0.access == .denied } != nil)
        isAwake.set()
        let found = await recorder.wait(timeout: .seconds(20)) { !$0.devices.isEmpty }
        #expect(found?.access == .granted)

        let checks = checker.hosts.count
        try await Task.sleep(for: .milliseconds(500))
        #expect(checker.hosts.count <= checks + 1)  // one may have been on its way
        let settled = await recorder.wait { _ in true }
        #expect(settled?.access == .granted)
    }

    /// The app's own timings. Its troubleshooting check gives a refusal 2 s to show, and after the
    /// user answered iOS's prompt its list waits 1 s for connections to get out.
    @Test func theDefaultsReportABlockAndItsEndInTime() async {
        let configuration = DiscoveryService.Configuration()
        // iOS names a block at once; a check that gets out may take its whole timeout.
        #expect(configuration.blockedAfter + configuration.blockedCheckInterval <= .milliseconds(1_300))
        #expect(configuration.blockedCheckInterval + configuration.connectionCheckTimeout <= .milliseconds(700))
        // Two checks of a typed address.
        #expect(configuration.blockedAfter + configuration.connectionCheckTimeout <= .milliseconds(1_500))

        var network = TestNetwork()
        network.interfaces = .small
        network.connectionChecker = FakeConnectionChecker { _ in .blocked }
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }
        #expect(await recorder.wait(timeout: .seconds(20)) { $0.access == .denied } != nil)
    }

    // MARK: - Other signs

    @Test func aHostThatAnswersACheckProvesAccess() async {
        var network = TestNetwork()
        network.interfaces = .small
        network.connectionChecker = FakeConnectionChecker { _ in .answered }
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }
        #expect(await recorder.wait { $0.access == .granted } != nil)
    }

    /// The checks go to the nearest host, at once on every network: the next one on the same network
    /// is a minute away here.
    @Test func everyNetworkIsCheckedAtOnce() async {
        let checker = FakeConnectionChecker { _ in .silent }
        let interfaces = TestInterfaces.small
        var network = TestNetwork()
        network.interfaces = interfaces
        network.connectionChecker = checker
        var configuration = DiscoveryService.Configuration.fast
        configuration.connectionCheckInterval = .seconds(60)
        let recorder = SnapshotRecorder(network.service(configuration).discover())
        defer { recorder.stop() }

        #expect(await eventually { checker.hosts == ["192.168.1.9"] })
        interfaces.set([NetworkInterface(name: "en0", address: "10.0.0.2", netmask: "255.255.255.224")])
        #expect(await eventually { checker.hosts == ["192.168.1.9", "10.0.0.1"] })
    }

    /// iOS can let Bonjour in and still block the app's connections, so a TV that only announces
    /// itself proves nothing.
    @Test func aBonjourServiceAloneIsNoProofOfAccess() async throws {
        var network = TestNetwork()
        network.interfaces = .small
        network.bonjour = FakeBonjourBrowser(
            events: [.found(BonjourService(name: "Den TV", type: BonjourServiceType.androidTVRemote))],
            addresses: ["Den TV": ["192.168.1.20"]]
        )
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }

        let snapshot = try #require(await recorder.wait { !$0.devices.isEmpty })
        #expect(snapshot.access == .undetermined)
    }

    /// iOS does not block the way through the router, so a saved TV on another subnet says nothing
    /// about this one when it answers.
    @Test func anAnswerFromAnotherNetworkIsNoProofOfAccess() async throws {
        let tvHost = "192.168.2.134"
        var network = TestNetwork()
        network.interfaces = .small
        network.http = try rokuHTTP(host: tvHost)
        let saved = TVDevice(tvProtocol: .rokuECP, name: "Den", host: tvHost)
        let recorder = SnapshotRecorder(network.service().discover(knownDevices: [saved]))
        defer { recorder.stop() }

        let snapshot = try #require(await recorder.wait { !$0.devices.isEmpty })
        #expect(snapshot.devices.map(\.host) == [tvHost])
        #expect(snapshot.access == .undetermined)
    }

    /// iOS refuses browses too while its prompt is up. After Allow a service shows up, which ends the
    /// refusal even where connection checks tell nothing.
    @Test func aServiceEndsARefusedBrowse() async {
        let bonjour = ScriptedBonjourBrowser()
        var network = TestNetwork()
        network.interfaces = .small
        network.bonjour = bonjour
        let recorder = SnapshotRecorder(network.service().discover())
        defer { recorder.stop() }

        #expect(await eventually { bonjour.isBrowsing })
        bonjour.report(.permissionDenied)
        #expect(await recorder.wait { $0.access == .denied } != nil)
        bonjour.report(.found(FreshInstallTests.appleTV))
        #expect(await recorder.wait { $0.access == .undetermined } != nil)
    }
}

/// The rules themselves, at given times.
@Suite("Access tracker")
struct AccessTrackerTests {
    /// A tracker after `checks` (milliseconds after the start, and the result), and which of them
    /// started the scan over.
    private static func play(
        _ checks: KeyValuePairs<Int, ConnectionCheckResult>,
        on tracker: AccessTracker = AccessTracker(blockedAfter: .seconds(1))
    ) -> (tracker: AccessTracker, startsOver: [Bool]) {
        let start = ContinuousClock.now
        var tracker = tracker
        let startsOver = checks.map { tracker.record($0.value, at: start + .milliseconds($0.key)) }
        return (tracker, startsOver)
    }

    @Test func aBlockCountsOnceNoCheckGotOutForASecond() {
        let first = Self.play([0: .blocked]).tracker
        #expect(first.access == .undetermined)
        #expect(first.isBlocked)
        #expect(Self.play([0: .blocked, 900: .blocked]).tracker.access == .undetermined)
        #expect(Self.play([0: .blocked, 400: .blocked, 1_000: .blocked]).tracker.access == .denied)
    }

    @Test func aCheckThatGetsOutStartsTheCountAgain() {
        let out = Self.play([0: .blocked, 500: .silent]).tracker
        #expect(!out.isBlocked)
        let blockedAgain = Self.play([0: .blocked, 500: .silent, 800: .blocked, 1_700: .blocked]).tracker
        #expect(blockedAgain.access == .undetermined)
        let denied = Self.play([0: .blocked, 500: .silent, 800: .blocked, 1_800: .blocked]).tracker
        #expect(denied.access == .denied)
    }

    /// Without a network, for example: that ends no block, and starts none.
    @Test func aCheckThatTellsNothingChangesNothing() {
        #expect(!Self.play([0: .unknown, 1_000: .unknown]).tracker.isBlocked)
        let blocked = Self.play([0: .blocked, 500: .unknown, 1_000: .blocked, 1_500: .unknown])
        #expect(blocked.tracker.access == .denied)
        #expect(blocked.startsOver == [false, false, false, false])
    }

    /// Whatever the scan sent during a block is lost, so it starts over. Connections that get out
    /// every now and then must not cut every sweep short: short blocks do that only once.
    @Test func theScanStartsOverAfterABlock() {
        #expect(Self.play([0: .silent, 500: .silent]).startsOver == [false, false])
        let short = Self.play([0: .blocked, 500: .silent, 1_000: .blocked, 1_500: .silent])
        #expect(short.startsOver == [false, true, false, false])
        // A block that counted as denied does it every time.
        var tracker = short.tracker
        for _ in 0..<2 {
            let denied = Self.play([0: .blocked, 1_000: .blocked, 1_500: .silent], on: tracker)
            #expect(denied.startsOver == [false, false, true])
            tracker = denied.tracker
            #expect(tracker.access == .undetermined)
        }
    }

    @Test func anAnswerSettlesIt() {
        var tracker = Self.play([0: .blocked, 1_000: .blocked]).tracker
        tracker.browseRefused()
        let startsOver = tracker.hostAnswered()
        #expect(startsOver)
        #expect(tracker.access == .granted)

        let later = Self.play([0: .blocked, 60_000: .blocked, 61_000: .silent], on: tracker)
        #expect(later.startsOver == [false, false, false])
        tracker = later.tracker
        tracker.browseRefused()
        #expect(tracker.access == .granted)
        #expect(!tracker.isBlocked)
        let startsOverAgain = tracker.hostAnswered()
        #expect(!startsOverAgain)
    }

    /// Checks that never saw a block do not outweigh a refusal.
    @Test func aRefusedBrowseStandsUntilBrowsingWorks() {
        var tracker = AccessTracker(blockedAfter: .seconds(1))
        tracker.browseRefused()
        #expect(tracker.access == .denied)
        #expect(tracker.isBlocked)
        tracker = Self.play([0: .silent, 1_000: .unknown], on: tracker).tracker
        #expect(tracker.access == .denied)
        tracker.serviceFound()
        #expect(tracker.access == .undetermined)
        #expect(!tracker.isBlocked)
    }

    @Test func aServiceEndsNoBlockButAConnectionEndsARefusal() {
        var tracker = Self.play([0: .blocked, 1_000: .blocked]).tracker
        tracker.serviceFound()
        #expect(tracker.access == .denied)
        tracker.browseRefused()
        tracker = Self.play([0: .silent], on: tracker).tracker
        #expect(tracker.access == .undetermined)
    }
}
