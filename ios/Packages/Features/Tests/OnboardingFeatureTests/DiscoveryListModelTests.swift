import Foundation
import RemoteCore
import Testing

@testable import OnboardingFeature

/// A discovery screen with a fake scanner and a manual clock. `start()` and `stop()` stand in for
/// the view's `.task` appearing and going away.
@MainActor
final class Harness {
    let discovery: FakeDiscovery
    let clock: TestClock
    let recorder: RouteRecorder
    let model: DiscoveryListModel
    private var running: Task<Void, Never>?

    init(isDemoAvailable: Bool = true) {
        let discovery = FakeDiscovery()
        let clock = TestClock()
        let recorder = RouteRecorder()
        self.discovery = discovery
        self.clock = clock
        self.recorder = recorder
        model = DiscoveryListModel(
            dependencies: .test(discovery, clock: clock, isDemoAvailable: isDemoAvailable),
            routes: recorder.discoveryRoutes
        )
    }

    func start(sourceLocation: SourceLocation = #_sourceLocation) async {
        let model = model
        running = Task {
            await model.run()
        }
        await expectEventually("the first scan starts", sourceLocation: sourceLocation) {
            discovery.scanCount == 1
        }
    }

    func stop() async {
        running?.cancel()
        await running?.value
        running = nil
    }

    /// Waits until `count` timers sleep on the clock, so advancing it wakes them.
    func waitForTimers(_ count: Int, sourceLocation: SourceLocation = #_sourceLocation) async {
        await expectEventually("\(count) timers wait", sourceLocation: sourceLocation) {
            clock.sleeperCount == count
        }
    }
}

private struct ProbeFailure: Error {}

@MainActor
@Suite("Discovery list model")
struct DiscoveryListModelTests {
    @Test func listsTVsAsTheyAreFound() async {
        let harness = Harness()
        await harness.start()
        #expect(harness.model.phase == .searching)
        #expect(harness.model.isScanning)

        harness.discovery.send(.access(.granted))
        harness.discovery.send(.devices([Samples.samsung]))
        await expectEventually { harness.model.tvs.map(\.name) == ["Living Room TV"] }
        #expect(harness.model.phase == .found)

        harness.discovery.send(.devices([Samples.samsung, Samples.lg]))
        await expectEventually { harness.model.tvs.count == 2 }

        await harness.stop()
        #expect(!harness.model.isScanning)
        #expect(harness.model.phase == .found)
        await expectEventually { harness.discovery.endedScanCount == 1 }
    }

    @Test func aTVFoundLateEndsTheEmptyState() async {
        let harness = Harness()
        await harness.start()
        await harness.waitForTimers(1)
        harness.clock.advance(by: .seconds(4))
        await harness.waitForTimers(1)
        harness.clock.advance(by: .seconds(296))
        await expectEventually { harness.model.phase == .empty }

        harness.discovery.send(.devices([Samples.roku]))
        await expectEventually { harness.model.phase == .found }
        await harness.stop()
    }

    @Test func aScanThatEndsIsEmptyAndRestartsWhenTheAppComesBack() async {
        let harness = Harness()
        await harness.start()
        harness.discovery.finishScan()
        await expectEventually { harness.model.phase == .empty && !harness.model.isScanning }
        await harness.waitForTimers(0)

        harness.model.appBecameActive()
        #expect(harness.model.phase == .searching)
        await expectEventually { harness.discovery.scanCount == 2 }
        await harness.stop()
    }

    @Test func comingBackDuringAScanKeepsIt() async {
        let harness = Harness()
        await harness.start()
        harness.discovery.send(.devices([Samples.samsung]))
        await expectEventually { harness.model.phase == .found }

        harness.model.appBecameActive()
        #expect(!harness.model.state.isListFromEarlierScan)
        #expect(harness.discovery.scanCount == 1)
        await harness.stop()
    }

    @Test func searchAgainClearsTheListAndScansAgain() async {
        let harness = Harness()
        await harness.start()
        harness.discovery.send(.devices([Samples.samsung]))
        await expectEventually { harness.model.phase == .found }

        harness.model.searchAgain()
        #expect(harness.model.tvs.isEmpty)
        #expect(harness.model.phase == .searching)
        await expectEventually { harness.discovery.scanCount == 2 }
        await expectEventually { harness.discovery.endedScanCount == 1 }

        harness.discovery.send(.devices([Samples.lg]))
        await expectEventually { harness.model.tvs.map(\.name) == ["Bedroom TV"] }
        await harness.stop()
    }

    @Test func recoversAfterTheUserAllowsAccessInSettings() async {
        let harness = Harness()
        await harness.start()
        harness.discovery.send(.access(.denied))
        await expectEventually { harness.model.phase == .permissionDenied }

        harness.model.openSettingsTapped()
        harness.model.appBecameActive()
        #expect(harness.model.isRecheckingAccess)
        #expect(harness.model.phase == .permissionDenied)
        await expectEventually { harness.discovery.scanCount == 2 }

        harness.discovery.send(.access(.granted))
        harness.discovery.send(.devices([Samples.samsung]))
        await expectEventually { harness.model.phase == .found }
        #expect(!harness.model.isRecheckingAccess)
        await harness.stop()
    }

    @Test func aRecheckWithoutARefusalGoesBackToSearching() async {
        let harness = Harness()
        await harness.start()
        harness.discovery.send(.access(.denied))
        await expectEventually { harness.model.phase == .permissionDenied }

        harness.model.checkAgainTapped()
        await expectEventually { harness.discovery.scanCount == 2 }
        await harness.waitForTimers(2)
        harness.clock.advance(by: .seconds(2))
        await expectEventually { harness.model.phase == .searching }
        #expect(!harness.model.isRecheckingAccess)
        await harness.stop()
    }

    @Test func aRecheckThatIsRefusedAgainStaysOnRecovery() async {
        let harness = Harness()
        await harness.start()
        harness.discovery.send(.access(.denied))
        await expectEventually { harness.model.phase == .permissionDenied }

        harness.model.checkAgainTapped()
        await expectEventually { harness.discovery.scanCount == 2 }
        harness.discovery.send(.access(.denied))
        await expectEventually { !harness.model.isRecheckingAccess }
        #expect(harness.model.phase == .permissionDenied)
        await harness.stop()
    }

    @Test func showsWhenThereIsNoNetwork() async {
        let harness = Harness()
        await harness.start()
        harness.discovery.send(.network(isAvailable: false))
        await expectEventually { harness.model.phase == .noNetwork }

        harness.model.needHelpTapped()
        #expect(harness.recorder.helpRequests == [DiscoveryHelpRequest(reason: .noNetwork)])
        await harness.stop()
    }

    @Test func helpExplainsWhyItWasAskedFor() async {
        let harness = Harness()
        await harness.start()
        harness.model.needHelpTapped()
        harness.discovery.send(.access(.denied))
        await expectEventually { harness.model.phase == .permissionDenied }
        harness.model.needHelpTapped()
        #expect(harness.recorder.helpRequests.map(\.reason) == [.tvNotFound, .localNetworkDenied])
        let withoutDetails = harness.recorder.helpRequests.allSatisfy { $0.tvProtocol == nil && $0.issue == nil }
        #expect(withoutDetails)
        await harness.stop()
    }

    @Test func selectingATVStartsPairing() async {
        let harness = Harness()
        await harness.start()
        harness.discovery.send(.devices([Samples.samsung]))
        await expectEventually { harness.model.tvs.count == 1 }
        if let tv = harness.model.tvs.first {
            harness.model.select(tv)
        }
        #expect(harness.recorder.selected.map(\.host) == ["192.168.1.20"])
        await harness.stop()
    }

    @Test func offersTheDemoOnlyWhenItIsAvailable() {
        let available = Harness(isDemoAvailable: true)
        #expect(available.model.isDemoAvailable)
        available.model.tryDemoTapped()
        #expect(available.recorder.demoCount == 1)

        let hidden = Harness(isDemoAvailable: false)
        #expect(!hidden.model.isDemoAvailable)
        hidden.model.tryDemoTapped()
        #expect(hidden.recorder.demoCount == 0)
    }

    @Test func stopsTimersAndTheScanWhenTheScreenGoesAway() async {
        let harness = Harness()
        await harness.start()
        await harness.waitForTimers(1)
        await harness.stop()
        #expect(harness.model.phase == .idle)
        await harness.waitForTimers(0)
        await expectEventually { harness.discovery.endedScanCount == 1 }
    }

    @Test func aNewRunTakesOverFromTheOldOne() async {
        let harness = Harness()
        await harness.start()
        let model = harness.model
        let second = Task {
            await model.run()
        }
        await expectEventually { harness.discovery.scanCount == 2 }
        await expectEventually { harness.discovery.endedScanCount == 1 }
        #expect(model.isScanning)

        harness.discovery.send(.devices([Samples.lg]))
        await expectEventually { model.tvs.map(\.name) == ["Bedroom TV"] }
        second.cancel()
        await second.value
        #expect(!model.isScanning)
        await harness.stop()
    }
}

/// The search goes on for 5 minutes of foreground time (#28).
@MainActor
@Suite("Discovery list search window")
struct DiscoveryListSearchWindowTests {
    @Test func theEmptyStateComesAtFiveMinutesNotBefore() async {
        let harness = Harness()
        await harness.start()
        await harness.waitForTimers(1)
        harness.clock.advance(by: .seconds(4))
        await expectEventually { harness.model.phase == .slow }

        await harness.waitForTimers(1)
        harness.clock.advance(by: .seconds(295))
        #expect(harness.clock.sleeperCount == 1)
        #expect(harness.model.phase == .slow)
        #expect(harness.model.isScanning)

        harness.clock.advance(by: .seconds(1))
        await expectEventually { harness.model.phase == .empty }
        #expect(!harness.model.isScanning)
        await harness.stop()
    }

    @Test func aTVFoundAtFourFiftyNineIsListed() async {
        let harness = Harness()
        await harness.start()
        await harness.waitForTimers(1)
        harness.clock.advance(by: .seconds(4))
        await harness.waitForTimers(1)
        harness.clock.advance(by: .seconds(295))
        harness.discovery.send(.devices([Samples.samsung]))
        await expectEventually { harness.model.phase == .found }

        // The window ends: the list stays, and the search is over.
        harness.clock.advance(by: .seconds(1))
        await expectEventually { !harness.model.isScanning }
        #expect(harness.model.phase == .found)
        #expect(harness.model.tvs.map(\.name) == ["Living Room TV"])
        await harness.stop()
    }

    @Test func searchAgainStartsAFreshFiveMinutes() async {
        let harness = Harness()
        await harness.start()
        await harness.waitForTimers(1)
        harness.clock.advance(by: .seconds(4))
        await harness.waitForTimers(1)
        harness.clock.advance(by: .seconds(236))
        #expect(harness.model.phase == .slow)

        harness.model.searchAgain()
        #expect(harness.model.phase == .searching)
        await expectEventually { harness.discovery.scanCount == 2 }
        await harness.waitForTimers(1)
        harness.clock.advance(by: .seconds(4))
        await harness.waitForTimers(1)
        harness.clock.advance(by: .seconds(295))
        #expect(harness.clock.sleeperCount == 1)
        #expect(harness.model.phase == .slow)

        harness.clock.advance(by: .seconds(1))
        await expectEventually { harness.model.phase == .empty }
        await harness.stop()
    }

    @Test func theWindowWaitsWhileTheAppIsInTheBackground() async {
        let harness = Harness()
        await harness.start()
        await harness.waitForTimers(1)
        harness.clock.advance(by: .seconds(4))
        await harness.waitForTimers(1)
        harness.clock.advance(by: .seconds(116))

        // Two minutes in, the app goes to the background for ten minutes: the scan stops.
        harness.model.appWentToBackground()
        await expectEventually { harness.discovery.endedScanCount == 1 }
        await harness.waitForTimers(0)
        harness.clock.advance(by: .seconds(600))
        #expect(harness.model.phase == .slow)

        // Back in the foreground, a new scan runs for the three minutes left. The second timer is
        // the grace after the activation.
        harness.model.appBecameActive()
        await expectEventually { harness.discovery.scanCount == 2 }
        await harness.waitForTimers(2)
        harness.clock.advance(by: .seconds(179))
        #expect(harness.clock.sleeperCount == 1)
        #expect(harness.model.phase == .slow)

        harness.clock.advance(by: .seconds(1))
        await expectEventually { harness.model.phase == .empty }
        await harness.stop()
    }

    @Test func theScannersOwnSearchEndDoesNotEmptyTheList() async {
        let harness = Harness()
        await harness.start()
        harness.discovery.send(.searchFinished)
        // Updates arrive in order: once access shows as granted, the end of the search came in too.
        harness.discovery.send(.access(.granted))
        await expectEventually { harness.model.state.permission.status == .granted }
        #expect(harness.model.phase == .searching)
        #expect(harness.model.isScanning)
        await harness.stop()
    }
}

@MainActor
@Suite("Discovery list manual entry")
struct DiscoveryListManualEntryTests {
    @Test func manualEntryStartsPairingOnceTheSheetCloses() async {
        let harness = Harness()
        harness.discovery.setProbe { _ in .found(Samples.samsung) }
        harness.model.showManualEntry()
        #expect(harness.model.isManualEntryPresented)

        harness.model.manualEntry.text = "192.168.1.20"
        await harness.model.manualEntry.submit()?.value
        #expect(!harness.model.isManualEntryPresented)
        #expect(harness.recorder.selected.isEmpty)

        harness.model.manualEntryDismissed()
        #expect(harness.recorder.selected == [Samples.samsung])
        harness.model.manualEntryDismissed()
        #expect(harness.recorder.selected.count == 1)
    }

    @Test func manualEntryHelpOpensOnceTheSheetCloses() async {
        let harness = Harness()
        harness.discovery.setProbe { _ in .notFound }
        harness.model.showManualEntry()
        harness.model.manualEntry.text = "192.168.1.77"
        await harness.model.manualEntry.submit()?.value
        harness.model.manualEntry.needHelpTapped()
        #expect(!harness.model.isManualEntryPresented)
        #expect(harness.recorder.helpRequests.isEmpty)

        harness.model.manualEntryDismissed()
        #expect(harness.recorder.helpRequests == [DiscoveryHelpRequest(reason: .addressNotAnswering)])
        #expect(harness.recorder.helpRequests.first?.issue == .unreachable)
    }

    @Test func closingTheSheetWithoutAResultHandsOffNothing() async {
        let harness = Harness()
        harness.discovery.setProbe { _ in
            try await Task.sleep(for: .seconds(60))
            return .found(Samples.samsung)
        }
        harness.model.showManualEntry()
        harness.model.manualEntry.text = "192.168.1.20"
        let check = harness.model.manualEntry.submit()
        #expect(harness.model.manualEntry.isChecking)

        harness.model.manualEntryDismissed()
        #expect(!harness.model.manualEntry.isChecking)
        await check?.value
        #expect(harness.recorder.selected.isEmpty)
        #expect(harness.recorder.helpRequests.isEmpty)
    }

    @Test func comingBackChecksAnAddressThisDeviceCouldNotReach() async {
        let harness = Harness()
        harness.discovery.setExplanation { _ in .localNetworkDenied }
        harness.model.showManualEntry()
        harness.model.manualEntry.text = "192.168.1.20"
        await harness.model.manualEntry.submit()?.value
        let blocked = ManualEntryModel.Status.unreachable(address: "192.168.1.20", reason: .localNetworkDenied)
        #expect(harness.model.manualEntry.status == blocked)

        // The user turned Local Network on in Settings.
        harness.discovery.setProbe { _ in .found(Samples.samsung) }
        harness.model.appWentToBackground()
        harness.model.appBecameActive()
        #expect(harness.model.manualEntry.isChecking)
        await expectEventually { !harness.model.isManualEntryPresented }
        harness.model.manualEntryDismissed()
        #expect(harness.recorder.selected == [Samples.samsung])
    }

    @Test func comingBackAfterTheSheetClosedChecksNothing() async {
        let harness = Harness()
        harness.discovery.setExplanation { _ in .localNetworkDenied }
        harness.model.showManualEntry()
        harness.model.manualEntry.text = "192.168.1.20"
        await harness.model.manualEntry.submit()?.value
        harness.model.manualEntryDismissed()

        harness.model.appBecameActive()
        #expect(!harness.model.manualEntry.isChecking)
        #expect(harness.discovery.probedHosts.count == 1)
    }

    @Test func reopeningTheSheetKeepsTheAddressButNotTheResult() async {
        let harness = Harness()
        harness.discovery.setProbe { _ in throw ProbeFailure() }
        harness.model.showManualEntry()
        harness.model.manualEntry.text = "192.168.1.77"
        await harness.model.manualEntry.submit()?.value
        #expect(harness.model.manualEntry.status == .notFound(address: "192.168.1.77"))
        harness.model.manualEntryDismissed()

        harness.model.showManualEntry()
        #expect(harness.model.manualEntry.text == "192.168.1.77")
        #expect(harness.model.manualEntry.status == .editing)
        #expect(harness.model.manualEntry.checkedText == nil)
    }
}
