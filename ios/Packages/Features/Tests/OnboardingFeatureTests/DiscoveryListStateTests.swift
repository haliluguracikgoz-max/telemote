import RemoteCore
import Testing

@testable import OnboardingFeature

@Suite("Discovery list state")
struct DiscoveryListStateTests {
    private func scanning() -> DiscoveryListState {
        var state = DiscoveryListState(supportedProtocols: Samples.phaseOneProtocols)
        state.apply(.scanStarted(clearsList: false))
        return state
    }

    @Test func movesFromSearchingToSlowToEmpty() {
        var state = DiscoveryListState(supportedProtocols: Samples.phaseOneProtocols)
        #expect(state.phase == .idle)
        state.apply(.scanStarted(clearsList: false))
        #expect(state.phase == .searching)
        state.apply(.slowThresholdPassed)
        #expect(state.phase == .slow)
        state.apply(.emptyThresholdPassed)
        #expect(state.phase == .empty)
        #expect(state.status == .finished)
    }

    @Test func aFinishedScanWithoutTVsIsEmpty() {
        var state = scanning()
        state.apply(.scanFinished)
        #expect(state.phase == .empty)
        #expect(state.status == .finished)
    }

    @Test func foundTVsWinOverTimers() {
        var state = scanning()
        state.apply(.received(.devices([Samples.samsung])))
        state.apply(.slowThresholdPassed)
        state.apply(.emptyThresholdPassed)
        #expect(state.phase == .found)
        #expect(state.tvs.map(\.name) == ["Living Room TV"])
    }

    @Test func recoveryAndNoNetworkTakePrecedence() {
        var state = scanning()
        state.apply(.received(.devices([Samples.samsung])))
        state.apply(.received(.network(isAvailable: false)))
        #expect(state.phase == .noNetwork)
        state.apply(.received(.access(.denied)))
        #expect(state.phase == .permissionDenied)
        state.apply(.received(.access(.granted)))
        state.apply(.received(.network(isAvailable: true)))
        #expect(state.phase == .found)
    }

    @Test func aListedTVIsNoProofOfAccess() {
        // Bonjour alone can list an Android TV while iOS blocks the app's connections (#28).
        var state = scanning()
        state.apply(.received(.access(.denied)))
        state.apply(.received(.devices([Samples.tv(.androidTVRemote)])))
        #expect(state.tvs.count == 1)
        #expect(state.phase == .permissionDenied)
        state.apply(.received(.access(.undetermined)))
        #expect(state.phase == .found)
    }

    @Test func mergesOneTVReportedByTwoProtocols() throws {
        var state = scanning()
        let dlna = Samples.tv(.dlna, name: "", host: "192.168.1.50", manufacturer: "Sony", model: "XR-55A80L")
        let android = Samples.tv(.androidTVRemote, name: "Sony TV", host: "192.168.1.50")
        state.apply(.received(.devices([dlna, android])))
        #expect(state.tvs.count == 1)
        let tv = try #require(state.tvs.first)
        #expect(tv.tvProtocol == .androidTVRemote)
        #expect(tv.brand == "Sony")
        #expect(tv.model == "XR-55A80L")
        #expect(state.unsupportedCount == 0)
    }

    @Test func mergesByHardwareIDAndKeepsTVsWithDifferentMACsApart() {
        var state = scanning()
        let first = Samples.tv(.samsungTizen, host: "192.168.1.20", hardwareIDs: ["uuid:1"])
        let sameTV = Samples.tv(.samsungTizen, host: "192.168.1.21", hardwareIDs: ["uuid:1"])
        let otherA = Samples.tv(.lgWebOS, host: "192.168.1.30", mac: "aa:bb:cc:dd:ee:01")
        let otherB = Samples.tv(.lgWebOS, host: "192.168.1.30", mac: "aa:bb:cc:dd:ee:02")
        state.apply(.received(.devices([first, sameTV, otherA, otherB])))
        #expect(state.tvs.count == 3)
    }

    @Test func keepsRowsStableAsUpdatesArrive() {
        var state = scanning()
        let living = Samples.tv(.samsungTizen, name: "Living Room TV", host: "192.168.1.20")
        let bedroom = Samples.tv(.lgWebOS, name: "Bedroom TV", host: "192.168.1.30")
        state.apply(.received(.devices([living, bedroom])))
        let ids = state.tvs.map(\.id)

        // The scanner may hand out new ids for the same TVs; rows keep their identity and place.
        let kitchen = Samples.tv(.rokuECP, name: "Kitchen", host: "192.168.1.40")
        let bedroomAgain = Samples.tv(.lgWebOS, name: "Bedroom TV", host: "192.168.1.30")
        let livingAgain = Samples.tv(.samsungTizen, name: "Living Room TV", host: "192.168.1.20")
        state.apply(.received(.devices([bedroomAgain, kitchen, livingAgain])))
        #expect(state.tvs.map(\.name) == ["Living Room TV", "Bedroom TV", "Kitchen"])
        #expect(Array(state.tvs.map(\.id).prefix(2)) == ids)

        state.apply(.received(.devices([kitchen])))
        #expect(state.tvs.map(\.name) == ["Kitchen"])
    }

    @Test func countsUnsupportedTVsButNotRenderersOrTheDemo() {
        var state = scanning()
        let fireTV = Samples.tv(.fireTV, name: "Fire TV", host: "192.168.1.60")
        let speaker = Samples.tv(.dlna, name: "Speaker", host: "192.168.1.61")
        let demo = Samples.tv(.demo, name: "Demo", host: "demo")
        state.apply(.received(.devices([fireTV, speaker, demo])))
        #expect(state.tvs.isEmpty)
        #expect(state.unsupportedCount == 1)
        #expect(state.phase == .searching)
    }

    @Test func countsTVsDiscoveryReportsAsUnsupported() {
        var state = scanning()
        let oldSamsung = Samples.tv(.samsungTizen, name: "Bedroom TV", host: "192.168.1.62")
        state.apply(.received(.unsupported([oldSamsung])))
        #expect(state.tvs.isEmpty)
        #expect(state.unsupportedCount == 1)

        state.apply(.received(.devices([Samples.tv(.fireTV, name: "Fire TV", host: "192.168.1.60")])))
        #expect(state.unsupportedCount == 2)
        state.apply(.received(.unsupported([])))
        #expect(state.unsupportedCount == 1)

        state.apply(.received(.unsupported([oldSamsung])))
        state.apply(.scanStarted(clearsList: true))
        #expect(state.unsupportedCount == 0)
    }

    @Test func aFinishedSearchStillListsTVsFoundLater() {
        var state = scanning()
        state.apply(.emptyThresholdPassed)
        #expect(state.status == .finished)
        #expect(state.phase == .empty)

        state.apply(.received(.devices([Samples.samsung])))
        #expect(state.phase == .found)
        #expect(state.tvs.map(\.name) == ["Living Room TV"])
    }

    @Test func theScannersOwnSearchEndDoesNotEndTheSearch() {
        // The search window ends the search: it waits in the background, the scanner's does not.
        var state = scanning()
        state.apply(.slowThresholdPassed)
        state.apply(.received(.searchFinished))
        #expect(state.status == .scanning)
        #expect(state.phase == .slow)
    }

    @Test func theBackgroundPausesASearchAndComingBackGoesOn() {
        var state = scanning()
        state.apply(.slowThresholdPassed)
        let pause = state.apply(.appWentToBackground)
        #expect(pause == .pauseScan)
        #expect(state.status == .paused)
        #expect(state.phase == .slow)

        let resume = state.apply(.appBecameActive)
        #expect(resume == .resumeScan)
        state.apply(.scanResumed)
        #expect(state.status == .scanning)
        #expect(state.waitStage == .slow)
    }

    @Test func aResumedScanKeepsTheTVsFoundBefore() {
        var state = scanning()
        state.apply(.received(.devices([Samples.samsung])))
        state.apply(.appWentToBackground)
        state.apply(.scanResumed)
        #expect(state.isListFromEarlierScan)
        state.apply(.received(.devices([])))
        #expect(state.tvs.map(\.name) == ["Living Room TV"])
        #expect(state.phase == .found)
    }

    @Test func theBackgroundLeavesAFinishedSearchAlone() {
        var state = scanning()
        state.apply(.emptyThresholdPassed)
        let pause = state.apply(.appWentToBackground)
        #expect(pause == nil)
        #expect(state.status == .finished)
        let effect = state.apply(.appBecameActive)
        #expect(effect == .restartScan)
    }

    @Test func ignoresDevicesWithoutAnAddress() {
        var state = scanning()
        state.apply(.received(.devices([Samples.tv(.samsungTizen, host: "")])))
        #expect(state.tvs.isEmpty)
    }

    @Test func keepsTheEarlierListUntilARestartedScanFindsTVs() {
        var state = scanning()
        state.apply(.received(.devices([Samples.samsung])))
        state.apply(.scanStarted(clearsList: false))
        #expect(state.isListFromEarlierScan)
        state.apply(.received(.devices([])))
        #expect(state.tvs.map(\.name) == ["Living Room TV"])
        state.apply(.received(.devices([Samples.lg])))
        #expect(state.tvs.map(\.name) == ["Bedroom TV"])
        #expect(!state.isListFromEarlierScan)
    }

    @Test func dropsTheEarlierListWhenTheRestartedScanGivesUp() {
        var state = scanning()
        state.apply(.received(.devices([Samples.samsung])))
        state.apply(.scanStarted(clearsList: false))
        state.apply(.emptyThresholdPassed)
        #expect(state.tvs.isEmpty)
        #expect(state.phase == .empty)
    }

    @Test func searchAgainClearsTheList() {
        var state = scanning()
        state.apply(.received(.devices([Samples.samsung, Samples.tv(.fireTV, host: "192.168.1.60")])))
        state.apply(.scanStarted(clearsList: true))
        #expect(state.tvs.isEmpty)
        #expect(state.unsupportedCount == 0)
        #expect(state.phase == .searching)
    }

    @Test func comingBackRestartsAFinishedScan() {
        var finished = scanning()
        finished.apply(.scanFinished)
        let effect = finished.apply(.appBecameActive)
        #expect(effect == .restartScan)

        var running = scanning()
        let noEffect = running.apply(.appBecameActive)
        #expect(noEffect == nil)
    }

    @Test func comingBackFromSettingsChecksAccessAgain() {
        var state = scanning()
        state.apply(.received(.access(.denied)))
        state.apply(.openSettingsTapped)
        #expect(state.permission.status == .inSettings)
        let effect = state.apply(.appBecameActive)
        #expect(effect == .restartScan)
        #expect(state.permission.status == .rechecking)
        #expect(state.phase == .permissionDenied)
        state.apply(.recheckGracePassed)
        #expect(state.phase == .searching)
    }

    @Test func checkAgainRestartsOnlyWhenDenied() {
        var state = scanning()
        let ignored = state.apply(.checkAgainTapped)
        #expect(ignored == nil)
        state.apply(.received(.access(.denied)))
        let effect = state.apply(.checkAgainTapped)
        #expect(effect == .restartScan)
    }

    @Test func stoppingKeepsTheList() {
        var state = scanning()
        state.apply(.received(.devices([Samples.samsung])))
        state.apply(.scanStopped)
        #expect(state.status == .idle)
        #expect(state.phase == .found)
    }

    @Test func neverListsTheDemoOrDLNAAsSupported() {
        let state = DiscoveryListState(supportedProtocols: [.samsungTizen, .demo, .dlna])
        #expect(state.supportedProtocols == [.samsungTizen])
    }
}
