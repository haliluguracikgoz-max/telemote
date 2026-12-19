import RemoteCore
import Testing

@testable import OnboardingFeature

/// A TV that announces itself on the network but does not respond (#28), by itself.
@Suite("TVs that do not respond")
struct UnresponsiveTVTests {
    @Test func aSavedTVGoesByItsName() {
        var saved = Samples.tv(.samsungTizen, name: "Samsung Q80 Series", model: "QN65Q80C")
        let named = unresponsive(saved)
        #expect(named.savedName == "Samsung Q80 Series")
        #expect(named.name == "Samsung Q80 Series")

        saved.customName = "Den"
        let renamed = unresponsive(saved)
        #expect(renamed.name == "Den")
        #expect(renamed.brand == "Samsung")
    }

    @Test func aNewTVGoesByItsBrandLikeTheRows() {
        #expect(Samples.unresponsiveSamsung.savedName == nil)
        #expect(Samples.unresponsiveSamsung.brand == DiscoveredTV(Samples.samsung).brand)
        #expect(Samples.unresponsiveSamsung.name == "Samsung")

        let unknown = UnresponsiveTV(id: "uuid:1", tvProtocol: .dlna, host: "192.168.1.20")
        #expect(unknown.brand == nil)
        #expect(unknown.name == "192.168.1.20")
    }

    @Test func anEmptySavedNameCountsAsNone() {
        let tv = unresponsive(Samples.tv(.samsungTizen, name: "\u{202E} "))
        #expect(tv.savedName == nil)
        #expect(tv.name == "Samsung")
    }

    @Test func checksAskTheSavedTVAtTheAnnouncedAddress() {
        let saved = Samples.tv(.samsungTizen, host: "192.168.1.20", mac: "aa:bb:cc:dd:ee:01")
        let tv = unresponsive(saved, at: "192.168.1.99")
        #expect(tv.device.id == saved.id)
        #expect(tv.device.macAddress == saved.macAddress)
        #expect(tv.device.host == "192.168.1.99")
        #expect(tv.device.hardwareIDs == ["uuid:1"])
    }

    @Test func checksCanAskANewTVToo() {
        let device = Samples.unresponsiveSamsung.device
        #expect(device.tvProtocol == .samsungTizen)
        #expect(device.host == Samples.unresponsiveSamsung.host)
        #expect(device.hardwareIDs == [Samples.unresponsiveSamsung.id])
        // No random id: the same TV stays equal to itself.
        #expect(device == Samples.unresponsiveSamsung.device)
    }

    @Test func aHelpRequestNamesTheTV() {
        let request = DiscoveryHelpRequest(Samples.unresponsiveSamsung)
        #expect(request.reason == .tvNotResponding)
        #expect(request.issue == .unreachable)
        #expect(request.tvProtocol == .samsungTizen)
        #expect(request.device == Samples.unresponsiveSamsung.device)
    }

    /// The saved TV `device`, which announces itself from `host` but does not respond.
    private func unresponsive(_ device: TVDevice, at host: String = "192.168.1.20") -> UnresponsiveTV {
        UnresponsiveTV(id: "uuid:1", tvProtocol: device.tvProtocol, host: host, knownDevice: device)
    }
}

/// The steps to restart the TV: when they show, and that they stay while it restarts.
@Suite("Discovery list state, a TV that does not respond")
struct UnresponsiveTVStateTests {
    private let tv = Samples.unresponsiveSamsung

    @Test func theStepsReplaceEveryLookOfASearch() {
        var state = scanning()
        state.apply(.received(.unresponsive([tv])))
        #expect(state.phase == .notResponding)
        #expect(state.unresponsiveTVs == [tv])
        #expect(state.status == .scanning)

        state.apply(.slowThresholdPassed)
        #expect(state.phase == .notResponding)
        state.apply(.emptyThresholdPassed)
        #expect(state.phase == .notResponding)
        #expect(state.status == .finished)
    }

    @Test func aTVReportedAfterTheSearchEndedShowsTheStepsToo() {
        var state = scanning()
        state.apply(.emptyThresholdPassed)
        #expect(state.phase == .empty)
        state.apply(.received(.unresponsive([tv])))
        #expect(state.phase == .notResponding)
    }

    @Test func theStepsStayWhileTheTVRestarts() {
        var state = reported()
        #expect(state.silentTVIDs.isEmpty)
        state.apply(.received(.unresponsive([])))
        #expect(state.silentTVIDs == [tv.id])
        #expect(state.phase == .notResponding)

        state.apply(.slowThresholdPassed)
        state.apply(.emptyThresholdPassed)
        #expect(state.phase == .notResponding)
        #expect(state.unresponsiveTVs == [tv])

        // Back on the network, but still without an answer.
        state.apply(.received(.unresponsive([tv])))
        #expect(state.silentTVIDs.isEmpty)
        #expect(state.phase == .notResponding)
    }

    @Test func theListComesOnceTheTVAnswers() {
        var state = reported()
        state.apply(.received(.unresponsive([])))
        state.apply(.received(.devices([Samples.samsung])))
        #expect(state.phase == .found)
        #expect(state.tvs.map(\.name) == ["Living Room TV"])
        #expect(state.unresponsiveTVs.isEmpty)
        #expect(state.silentTVIDs.isEmpty)
    }

    @Test func aTVThatComesBackAtAnotherAddressIsTheSameTV() {
        var state = reported()
        let answered = Samples.tv(.samsungTizen, host: "192.168.1.21", hardwareIDs: [tv.id])
        state.apply(.received(.devices([answered])))
        #expect(state.phase == .found)
        #expect(state.unresponsiveTVs.isEmpty)
    }

    @Test func anotherTVLeavesItBelowTheList() {
        var state = reported()
        state.apply(.received(.devices([Samples.lg])))
        #expect(state.phase == .found)
        #expect(state.tvs.map(\.name) == ["Bedroom TV"])
        #expect(state.unresponsiveTVs == [tv])

        state.apply(.received(.unresponsive([])))
        #expect(state.unresponsiveTVs == [tv])
        state.apply(.received(.devices([Samples.lg, Samples.samsung])))
        #expect(state.tvs.count == 2)
        #expect(state.unresponsiveTVs.isEmpty)
    }

    @Test func aTVThatAnsweredInThisScanStaysInTheList() {
        var state = scanning()
        state.apply(.received(.devices([Samples.samsung])))
        state.apply(.received(.unresponsive([tv])))
        #expect(state.tvs.map(\.name) == ["Living Room TV"])
        #expect(state.unresponsiveTVs.isEmpty)
    }

    @Test func theReportReplacesARowFromAnEarlierScan() {
        var state = scanning()
        state.apply(.received(.devices([Samples.samsung, Samples.lg])))
        state.apply(.scanStarted(clearsList: false))
        state.apply(.received(.unresponsive([tv])))
        #expect(state.tvs.map(\.name) == ["Bedroom TV"])
        #expect(state.isListFromEarlierScan)
        #expect(state.unresponsiveTVs == [tv])

        var onlyTV = scanning()
        onlyTV.apply(.received(.devices([Samples.samsung])))
        onlyTV.apply(.scanStarted(clearsList: false))
        #expect(onlyTV.phase == .found)
        onlyTV.apply(.received(.unresponsive([tv])))
        #expect(onlyTV.phase == .notResponding)
        #expect(!onlyTV.isListFromEarlierScan)
    }

    @Test(arguments: [
        DiscoveryEvent.scanStarted(clearsList: false),
        .scanResumed,
        .scanStopped,
        .scanFinished,
        .appWentToBackground,
    ])
    func theStepsStayWhenNothingListensAnyMore(_ event: DiscoveryEvent) {
        var state = reported()
        state.apply(event)
        #expect(state.phase == .notResponding)
        #expect(state.silentTVIDs == [tv.id])
    }

    @Test func searchAgainForgetsTheTV() {
        var state = reported()
        state.apply(.scanStarted(clearsList: true))
        #expect(state.phase == .searching)
        #expect(state.unresponsiveTVs.isEmpty)
        #expect(state.silentTVIDs.isEmpty)
    }

    @Test func theRestartGraceEndsTheStepsOfASilentTV() {
        var state = reported()
        state.apply(.received(.unresponsive([])))
        state.apply(.restartGracePassed(tv.id))
        #expect(state.phase == .searching)

        var ended = reported()
        ended.apply(.received(.unresponsive([])))
        ended.apply(.emptyThresholdPassed)
        ended.apply(.restartGracePassed(tv.id))
        #expect(ended.phase == .empty)
    }

    @Test func theRestartGraceLeavesATVThatAnnouncesItself() {
        var state = reported()
        state.apply(.restartGracePassed(tv.id))
        #expect(state.phase == .notResponding)
        #expect(state.unresponsiveTVs == [tv])
    }

    @Test func tellsTwoTVsApart() {
        let other = UnresponsiveTV(id: "uuid:samsung-2", tvProtocol: .samsungTizen, host: "192.168.1.22")
        var state = scanning()
        state.apply(.received(.unresponsive([tv, other])))
        state.apply(.received(.unresponsive([other])))
        #expect(state.unresponsiveTVs == [tv, other])
        #expect(state.silentTVIDs == [tv.id])

        state.apply(.restartGracePassed(tv.id))
        #expect(state.unresponsiveTVs == [other])
        #expect(state.phase == .notResponding)
    }

    @Test func permissionAndNetworkScreensComeFirst() {
        var state = reported()
        state.apply(.received(.network(isAvailable: false)))
        #expect(state.phase == .noNetwork)
        state.apply(.received(.access(.denied)))
        #expect(state.phase == .permissionDenied)

        state.apply(.received(.access(.granted)))
        state.apply(.received(.network(isAvailable: true)))
        #expect(state.phase == .notResponding)
    }

    @Test func aTVTheAppCannotControlNeedsNoRestart() {
        var state = DiscoveryListState(supportedProtocols: [.lgWebOS])
        state.apply(.scanStarted(clearsList: false))
        state.apply(.received(.unresponsive([tv])))
        #expect(state.phase == .searching)

        // It answered, and turned out to be one of the sets that only pair with an encrypted PIN.
        var answered = reported()
        answered.apply(.received(.unsupported([Samples.samsung])))
        #expect(answered.phase == .searching)
        #expect(answered.unsupportedCount == 1)
    }

    private func scanning() -> DiscoveryListState {
        var state = DiscoveryListState(supportedProtocols: Samples.phaseOneProtocols)
        state.apply(.scanStarted(clearsList: false))
        return state
    }

    /// A scan that found nothing but `tv`.
    private func reported() -> DiscoveryListState {
        var state = scanning()
        state.apply(.received(.unresponsive([tv])))
        return state
    }
}

/// The same with the model: its timers, the background, help and the typed address.
@MainActor
@Suite("Discovery list model, a TV that does not respond")
struct UnresponsiveTVModelTests {
    private let tv = Samples.unresponsiveSamsung

    @Test func theStepsStayForThreeMinutesOfSilence() async {
        let harness = await reported()
        await fallSilent(harness)
        harness.clock.advance(by: .seconds(4))
        await harness.waitForTimers(2)
        harness.clock.advance(by: .seconds(175))
        #expect(harness.clock.sleeperCount == 2)
        #expect(harness.model.phase == .notResponding)
        #expect(harness.model.isScanning)

        harness.clock.advance(by: .seconds(1))
        await expectEventually { harness.model.phase == .slow }
        #expect(harness.model.unresponsiveTVs.isEmpty)
        await harness.stop()
    }

    @Test func theTVAppearsByItselfAfterTheRestart() async {
        let harness = await reported()
        await fallSilent(harness)
        harness.clock.advance(by: .seconds(120))
        #expect(harness.model.phase == .notResponding)

        harness.discovery.send(.devices([Samples.samsung]))
        await expectEventually { harness.model.phase == .found }
        #expect(harness.model.tvs.map(\.name) == ["Living Room TV"])
        #expect(harness.discovery.scanCount == 1)
        // Only the search window's timer is left.
        await harness.waitForTimers(1)
        await harness.stop()
    }

    @Test func aTVThatAnnouncesItselfAgainHasThreeNewMinutes() async {
        let harness = await reported()
        await fallSilent(harness)
        harness.clock.advance(by: .seconds(120))
        harness.discovery.send(.unresponsive([tv]))
        await expectEventually { harness.model.state.silentTVIDs.isEmpty }
        await harness.waitForTimers(1)

        await fallSilent(harness)
        harness.clock.advance(by: .seconds(120))
        #expect(harness.clock.sleeperCount == 2)
        #expect(harness.model.phase == .notResponding)
        await harness.stop()
    }

    @Test func theStepsAreStillThereAfterAMomentInTheBackground() async {
        let harness = await reported()
        harness.model.appWentToBackground()
        await expectEventually { harness.discovery.endedScanCount == 1 }
        await harness.waitForTimers(1)
        harness.clock.advance(by: .seconds(100))
        harness.model.appBecameActive()
        await expectEventually { harness.discovery.scanCount == 2 }
        #expect(harness.model.phase == .notResponding)

        harness.discovery.send(.devices([Samples.samsung]))
        await expectEventually { harness.model.phase == .found }
        await harness.stop()
    }

    @Test func theStepsAreGoneAfterALongTimeInTheBackground() async {
        let harness = await reported()
        harness.model.appWentToBackground()
        await expectEventually { harness.discovery.endedScanCount == 1 }
        await harness.waitForTimers(1)
        harness.clock.advance(by: .seconds(600))
        await expectEventually { harness.model.unresponsiveTVs.isEmpty }

        harness.model.appBecameActive()
        #expect(harness.model.phase == .searching)
        await harness.stop()
    }

    @Test func comingBackToTheScreenShowsTheStepsAtOnce() async {
        // Help covers the list, so its scan stops, and the user restarts the TV meanwhile.
        let harness = await reported()
        await harness.stop()
        #expect(harness.model.phase == .notResponding)

        let model = harness.model
        let secondRun = Task {
            await model.run()
        }
        await expectEventually { harness.discovery.scanCount == 2 }
        #expect(model.phase == .notResponding)
        secondRun.cancel()
        await secondRun.value
    }

    @Test func searchAgainStartsOver() async {
        let harness = await reported()
        await fallSilent(harness)
        harness.model.searchAgain()
        #expect(harness.model.phase == .searching)
        await expectEventually { harness.discovery.scanCount == 2 }
        await harness.waitForTimers(1)

        harness.discovery.send(.unresponsive([tv]))
        await expectEventually { harness.model.phase == .notResponding }
        await harness.stop()
    }

    @Test func helpIsAboutThatTV() async {
        let harness = await reported()
        harness.model.needHelpTapped()
        #expect(harness.recorder.helpRequests == [DiscoveryHelpRequest(tv)])
        await harness.stop()
    }

    @Test func helpBelowTheListIsAboutTheTVThatIsMissing() async {
        let harness = await reported()
        harness.discovery.send(.devices([Samples.lg]))
        await expectEventually { harness.model.phase == .found }
        harness.model.needHelpTapped()
        harness.model.needHelpTapped(for: tv)
        let expected = [DiscoveryHelpRequest(reason: .tvNotFound), DiscoveryHelpRequest(tv)]
        #expect(harness.recorder.helpRequests == expected)
        await harness.stop()
    }

    @Test func theTypedAddressIsExplainedOnceTheTVIsReported() async {
        let harness = Harness()
        await harness.start()
        harness.model.showManualEntry()
        harness.model.manualEntry.text = tv.host
        await harness.model.manualEntry.submit()?.value
        #expect(harness.model.manualEntry.status == .notFound(address: tv.host))

        harness.discovery.send(.unresponsive([tv]))
        let explained = ManualEntryModel.Status.notResponding(address: tv.host, tv: tv)
        await expectEventually { harness.model.manualEntry.status == explained }
        await harness.stop()
    }

    /// The TV restarts: it no longer announces itself. Its timer waits next to the search window's.
    private func fallSilent(_ harness: Harness) async {
        harness.discovery.send(.unresponsive([]))
        await expectEventually { harness.model.state.silentTVIDs == [tv.id] }
        await harness.waitForTimers(2)
    }

    /// A running scan that found nothing but `tv`.
    private func reported() async -> Harness {
        let harness = Harness()
        await harness.start()
        harness.discovery.send(.unresponsive([tv]))
        await expectEventually { harness.model.phase == .notResponding }
        await harness.waitForTimers(1)
        return harness
    }
}
