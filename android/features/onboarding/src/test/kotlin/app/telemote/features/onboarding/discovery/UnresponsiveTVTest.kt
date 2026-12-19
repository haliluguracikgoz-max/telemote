@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.features.onboarding.discovery

import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.features.onboarding.MainDispatcherRule
import app.telemote.features.onboarding.Samples
import kotlin.time.AbstractLongTimeSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** A TV that announces itself on the network but does not respond (#48). Port of the iOS suite "TVs that do not respond". */
class UnresponsiveTVTest {
    /** The saved TV [device], which announces itself from [host] but does not respond. */
    private fun unresponsive(device: TVDevice, host: String = "192.168.1.20") =
        UnresponsiveTV(id = "uuid:1", tvProtocol = device.tvProtocol, host = host, knownDevice = device)

    @Test
    fun aSavedTVGoesByItsName() {
        val saved = Samples.tv(TVProtocol.SamsungTizen, name = "Samsung Q80 Series", model = "QN65Q80C")
        val named = unresponsive(saved)
        assertEquals("Samsung Q80 Series", named.savedName)
        assertEquals("Samsung Q80 Series", named.name)

        val renamed = unresponsive(saved.copy(customName = "Den"))
        assertEquals("Den", renamed.name)
        assertEquals("Samsung", renamed.brand)
    }

    @Test
    fun aNewTVGoesByItsBrandLikeTheRows() {
        assertNull(Samples.unresponsiveSamsung.savedName)
        assertEquals(DiscoveredTV(Samples.samsung).brand, Samples.unresponsiveSamsung.brand)
        assertEquals("Samsung", Samples.unresponsiveSamsung.name)

        val unknown = UnresponsiveTV(id = "uuid:1", tvProtocol = TVProtocol.Dlna, host = "192.168.1.20")
        assertNull(unknown.brand)
        assertEquals("192.168.1.20", unknown.name)
    }

    @Test
    fun anEmptySavedNameCountsAsNone() {
        val tv = unresponsive(Samples.tv(TVProtocol.SamsungTizen, name = "\u202E "))
        assertNull(tv.savedName)
        assertEquals("Samsung", tv.name)
    }

    @Test
    fun checksAskTheSavedTVAtTheAnnouncedAddress() {
        val saved = Samples.tv(TVProtocol.SamsungTizen, host = "192.168.1.20", mac = "aa:bb:cc:dd:ee:01")
        val device = unresponsive(saved, host = "192.168.1.99").device
        assertEquals(saved.id, device.id)
        assertEquals(saved.macAddress, device.macAddress)
        assertEquals("192.168.1.99", device.host)
        assertEquals(setOf("uuid:1"), device.hardwareIds)
    }

    @Test
    fun checksCanAskANewTVToo() {
        val device = Samples.unresponsiveSamsung.device
        assertEquals(TVProtocol.SamsungTizen, device.tvProtocol)
        assertEquals(Samples.unresponsiveSamsung.host, device.host)
        assertEquals(setOf(Samples.unresponsiveSamsung.id), device.hardwareIds)
        // No random id: the same TV stays equal to itself.
        assertEquals(device, Samples.unresponsiveSamsung.device)
    }

    @Test
    fun aHelpRequestNamesTheTV() {
        val request = DiscoveryHelpRequest(Samples.unresponsiveSamsung)
        assertEquals(DiscoveryHelpRequest.Reason.TvNotResponding, request.reason)
        assertEquals(TVError.Unreachable, request.issue)
        assertEquals(TVProtocol.SamsungTizen, request.tvProtocol)
        assertEquals(Samples.unresponsiveSamsung.device, request.device)
    }
}

/**
 * The steps to restart the TV: when they show, and that they stay while it restarts. Port of "Discovery
 * list state, a TV that does not respond".
 */
class UnresponsiveTVStateTest {
    private val tv = Samples.unresponsiveSamsung

    private fun DiscoveryListState.after(vararg events: DiscoveryEvent): DiscoveryListState =
        events.fold(this) { state, event -> state.reduce(event).state }

    private fun DiscoveryListState.receiving(vararg updates: DiscoveryUpdate): DiscoveryListState =
        after(*updates.map { DiscoveryEvent.Received(it) }.toTypedArray())

    private fun unresponsive(vararg tvs: UnresponsiveTV) = DiscoveryUpdate.Unresponsive(tvs.toList())

    private fun devices(vararg tvs: TVDevice) = DiscoveryUpdate.Devices(tvs.toList())

    private fun scanning() =
        DiscoveryListState(Samples.phaseOneProtocols).after(DiscoveryEvent.ScanStarted(clearsList = false))

    /** A scan that found nothing but [tv]. */
    private fun reported() = scanning().receiving(unresponsive(tv))

    @Test
    fun theStepsReplaceEveryLookOfASearch() {
        val reported = reported()
        assertEquals(DiscoveryPhase.NotResponding, reported.phase)
        assertEquals(listOf(tv), reported.unresponsiveTVs)
        assertEquals(ScanStatus.Scanning, reported.status)

        val slow = reported.after(DiscoveryEvent.SlowThresholdPassed)
        assertEquals(DiscoveryPhase.NotResponding, slow.phase)
        val ended = slow.after(DiscoveryEvent.EmptyThresholdPassed)
        assertEquals(DiscoveryPhase.NotResponding, ended.phase)
        assertEquals(ScanStatus.Finished, ended.status)
    }

    @Test
    fun aTVReportedAfterTheSearchEndedShowsTheStepsToo() {
        val ended = scanning().after(DiscoveryEvent.EmptyThresholdPassed)
        assertEquals(DiscoveryPhase.Empty, ended.phase)
        assertEquals(DiscoveryPhase.NotResponding, ended.receiving(unresponsive(tv)).phase)
    }

    @Test
    fun theStepsStayWhileTheTVRestarts() {
        val reported = reported()
        assertTrue(reported.silentTVIds.isEmpty())
        val silent = reported.receiving(unresponsive())
        assertEquals(setOf(tv.id), silent.silentTVIds)
        assertEquals(DiscoveryPhase.NotResponding, silent.phase)

        val ended = silent.after(DiscoveryEvent.SlowThresholdPassed, DiscoveryEvent.EmptyThresholdPassed)
        assertEquals(DiscoveryPhase.NotResponding, ended.phase)
        assertEquals(listOf(tv), ended.unresponsiveTVs)

        // Back on the network, but still without an answer.
        val back = ended.receiving(unresponsive(tv))
        assertTrue(back.silentTVIds.isEmpty())
        assertEquals(DiscoveryPhase.NotResponding, back.phase)
    }

    @Test
    fun theListComesOnceTheTVAnswers() {
        val state = reported().receiving(unresponsive(), devices(Samples.samsung))
        assertEquals(DiscoveryPhase.Found, state.phase)
        assertEquals(listOf("Living Room TV"), state.tvs.map { it.name })
        assertTrue(state.unresponsiveTVs.isEmpty())
        assertTrue(state.silentTVIds.isEmpty())
    }

    @Test
    fun aTVThatComesBackAtAnotherAddressIsTheSameTV() {
        val answered = Samples.tv(TVProtocol.SamsungTizen, host = "192.168.1.21", hardwareIds = setOf(tv.id))
        val state = reported().receiving(devices(answered))
        assertEquals(DiscoveryPhase.Found, state.phase)
        assertTrue(state.unresponsiveTVs.isEmpty())
    }

    @Test
    fun anotherTVLeavesItBelowTheList() {
        val state = reported().receiving(devices(Samples.lg))
        assertEquals(DiscoveryPhase.Found, state.phase)
        assertEquals(listOf("Bedroom TV"), state.tvs.map { it.name })
        assertEquals(listOf(tv), state.unresponsiveTVs)

        val silent = state.receiving(unresponsive())
        assertEquals(listOf(tv), silent.unresponsiveTVs)
        val answered = silent.receiving(devices(Samples.lg, Samples.samsung))
        assertEquals(2, answered.tvs.size)
        assertTrue(answered.unresponsiveTVs.isEmpty())
    }

    @Test
    fun aTVThatAnsweredInThisScanStaysInTheList() {
        val state = scanning().receiving(devices(Samples.samsung), unresponsive(tv))
        assertEquals(listOf("Living Room TV"), state.tvs.map { it.name })
        assertTrue(state.unresponsiveTVs.isEmpty())
    }

    @Test
    fun theReportReplacesARowFromAnEarlierScan() {
        val state = scanning()
            .receiving(devices(Samples.samsung, Samples.lg))
            .after(DiscoveryEvent.ScanStarted(clearsList = false))
            .receiving(unresponsive(tv))
        assertEquals(listOf("Bedroom TV"), state.tvs.map { it.name })
        assertTrue(state.isListFromEarlierScan)
        assertEquals(listOf(tv), state.unresponsiveTVs)

        val onlyTV = scanning()
            .receiving(devices(Samples.samsung))
            .after(DiscoveryEvent.ScanStarted(clearsList = false))
        assertEquals(DiscoveryPhase.Found, onlyTV.phase)
        val replaced = onlyTV.receiving(unresponsive(tv))
        assertEquals(DiscoveryPhase.NotResponding, replaced.phase)
        assertFalse(replaced.isListFromEarlierScan)
    }

    @Test
    fun theStepsStayWhenNothingListensAnyMore() {
        val events = listOf(
            DiscoveryEvent.ScanStarted(clearsList = false),
            DiscoveryEvent.ScanResumed,
            DiscoveryEvent.ScanStopped,
            DiscoveryEvent.ScanFinished,
            DiscoveryEvent.AppWentToBackground,
        )
        for (event in events) {
            val state = reported().after(event)
            assertEquals("$event", DiscoveryPhase.NotResponding, state.phase)
            assertEquals("$event", setOf(tv.id), state.silentTVIds)
        }
    }

    /** Android: a scan that still watches after the search is over stops in the background as well. */
    @Test
    fun theBackgroundSilencesATVAfterTheSearchToo() {
        val watching = reported().after(DiscoveryEvent.EmptyThresholdPassed)
        val transition = watching.reduce(DiscoveryEvent.AppWentToBackground)
        assertEquals(DiscoveryEffect.StopScan, transition.effect)
        assertEquals(DiscoveryPhase.NotResponding, transition.state.phase)
        assertEquals(setOf(tv.id), transition.state.silentTVIds)
    }

    @Test
    fun searchAgainForgetsTheTV() {
        val state = reported().after(DiscoveryEvent.ScanStarted(clearsList = true))
        assertEquals(DiscoveryPhase.Searching, state.phase)
        assertTrue(state.unresponsiveTVs.isEmpty())
        assertTrue(state.silentTVIds.isEmpty())
    }

    @Test
    fun theRestartGraceEndsTheStepsOfASilentTV() {
        val silent = reported().receiving(unresponsive())
        assertEquals(DiscoveryPhase.Searching, silent.after(DiscoveryEvent.RestartGracePassed(tv.id)).phase)

        val ended = silent.after(DiscoveryEvent.EmptyThresholdPassed, DiscoveryEvent.RestartGracePassed(tv.id))
        assertEquals(DiscoveryPhase.Empty, ended.phase)
    }

    @Test
    fun theRestartGraceLeavesATVThatAnnouncesItself() {
        val state = reported().after(DiscoveryEvent.RestartGracePassed(tv.id))
        assertEquals(DiscoveryPhase.NotResponding, state.phase)
        assertEquals(listOf(tv), state.unresponsiveTVs)
    }

    @Test
    fun tellsTwoTVsApart() {
        val other = UnresponsiveTV(id = "uuid:samsung-2", tvProtocol = TVProtocol.SamsungTizen, host = "192.168.1.22")
        val state = scanning().receiving(unresponsive(tv, other), unresponsive(other))
        assertEquals(listOf(tv, other), state.unresponsiveTVs)
        assertEquals(setOf(tv.id), state.silentTVIds)

        val left = state.after(DiscoveryEvent.RestartGracePassed(tv.id))
        assertEquals(listOf(other), left.unresponsiveTVs)
        assertEquals(DiscoveryPhase.NotResponding, left.phase)
    }

    @Test
    fun aTVKeepsItsPlaceWithWhatTheLastReportSays() {
        val other = UnresponsiveTV(id = "uuid:samsung-2", tvProtocol = TVProtocol.SamsungTizen, host = "192.168.1.22")
        val moved = tv.copy(host = "192.168.1.99")
        val state = scanning().receiving(unresponsive(tv, other), unresponsive(other, moved))
        assertEquals(listOf(moved, other), state.unresponsiveTVs)
    }

    @Test
    fun permissionAndNetworkScreensComeFirst() {
        val offline = reported().receiving(DiscoveryUpdate.Network(isAvailable = false))
        assertEquals(DiscoveryPhase.NoNetwork, offline.phase)
        val denied = offline.receiving(DiscoveryUpdate.Access(LocalNetworkAccess.Denied))
        assertEquals(DiscoveryPhase.PermissionDenied, denied.phase)

        val back = denied.receiving(
            DiscoveryUpdate.Access(LocalNetworkAccess.Granted),
            DiscoveryUpdate.Network(isAvailable = true),
        )
        assertEquals(DiscoveryPhase.NotResponding, back.phase)
    }

    @Test
    fun aTVTheAppCannotControlNeedsNoRestart() {
        val lgOnly = DiscoveryListState(setOf(TVProtocol.LgWebOs))
            .after(DiscoveryEvent.ScanStarted(clearsList = false))
            .receiving(unresponsive(tv))
        assertEquals(DiscoveryPhase.Searching, lgOnly.phase)

        // It answered, and turned out to be one of the sets that only pair with an encrypted PIN.
        val answered = reported().receiving(DiscoveryUpdate.Unsupported(listOf(Samples.samsung)))
        assertEquals(DiscoveryPhase.Searching, answered.phase)
        assertEquals(1, answered.unsupportedCount)
    }

    @Test
    fun aTVWithoutAnAddressIsNotListed() {
        assertEquals(DiscoveryPhase.Searching, scanning().receiving(unresponsive(tv.copy(host = ""))).phase)
    }
}

/**
 * The same with the view model: its timers, the background, help and the typed address. Port of
 * "Discovery list model, a TV that does not respond".
 */
class UnresponsiveTVViewModelTest {
    @get:Rule val mainDispatcher = MainDispatcherRule()

    private val tv = Samples.unresponsiveSamsung

    /** A running scan that found nothing but [tv]. */
    private fun TestScope.reported(harness: Harness = Harness(this)): Harness {
        harness.start()
        harness.send(DiscoveryUpdate.Unresponsive(listOf(tv)))
        assertEquals(DiscoveryPhase.NotResponding, harness.phase)
        return harness
    }

    /** The TV restarts: it no longer announces itself. */
    private fun Harness.fallSilent() {
        send(DiscoveryUpdate.Unresponsive(emptyList()))
        assertEquals(setOf(tv.id), state.silentTVIds)
    }

    @Test
    fun theStepsStayForThreeMinutesOfSilence() = runTest {
        val harness = reported()
        harness.fallSilent()
        harness.advance(179.seconds)
        assertEquals(DiscoveryPhase.NotResponding, harness.phase)
        assertTrue(harness.state.isScanning)

        harness.advance(1.seconds)
        assertEquals(DiscoveryPhase.Slow, harness.phase)
        assertTrue(harness.state.unresponsiveTVs.isEmpty())
        harness.clear()
    }

    @Test
    fun theTVAppearsByItselfAfterTheRestart() = runTest {
        val harness = reported()
        harness.fallSilent()
        harness.advance(120.seconds)
        assertEquals(DiscoveryPhase.NotResponding, harness.phase)

        harness.send(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        assertEquals(DiscoveryPhase.Found, harness.phase)
        assertEquals(listOf("Living Room TV"), harness.names)
        assertEquals(1, harness.discovery.scanCount)

        // Nothing ends the list when the three minutes are over.
        harness.advance(60.seconds)
        assertEquals(DiscoveryPhase.Found, harness.phase)
        harness.clear()
    }

    @Test
    fun aTVThatAnnouncesItselfAgainHasThreeNewMinutes() = runTest {
        val harness = reported()
        harness.fallSilent()
        harness.advance(120.seconds)
        harness.send(DiscoveryUpdate.Unresponsive(listOf(tv)))
        assertTrue(harness.state.silentTVIds.isEmpty())

        harness.fallSilent()
        harness.advance(179.seconds)
        assertEquals(DiscoveryPhase.NotResponding, harness.phase)
        harness.advance(1.seconds)
        assertTrue(harness.state.unresponsiveTVs.isEmpty())
        harness.clear()
    }

    @Test
    fun theStepsAreStillThereAfterAMomentInTheBackground() = runTest {
        val harness = reported()
        harness.foreground.value = false
        runCurrent()
        assertEquals(1, harness.discovery.endedScanCount)
        harness.advance(100.seconds)
        harness.foreground.value = true
        runCurrent()
        assertEquals(2, harness.discovery.scanCount)
        assertEquals(DiscoveryPhase.NotResponding, harness.phase)

        harness.send(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        assertEquals(DiscoveryPhase.Found, harness.phase)
        harness.clear()
    }

    @Test
    fun theStepsAreGoneAfterALongTimeInTheBackground() = runTest {
        val harness = reported()
        harness.foreground.value = false
        harness.advance(600.seconds)
        assertTrue(harness.state.unresponsiveTVs.isEmpty())

        harness.foreground.value = true
        runCurrent()
        assertEquals(DiscoveryPhase.Searching, harness.phase)
        harness.clear()
    }

    /** Android: timers stand still while the phone sleeps, and the TV's three minutes do not. */
    @Test
    fun theStepsAreGoneAfterThePhoneSlept() = runTest {
        val clock = SleepingClock(testScheduler)
        val harness = reported(Harness(this, timeSource = clock))
        harness.foreground.value = false
        runCurrent()
        clock.slept += 3.minutes
        assertEquals("no timer ran in the meantime", listOf(tv), harness.state.unresponsiveTVs)

        harness.foreground.value = true
        runCurrent()
        assertTrue(harness.state.unresponsiveTVs.isEmpty())
        assertEquals(DiscoveryPhase.Searching, harness.phase)
        harness.clear()
    }

    @Test
    fun theSleepOfThePhoneCountsAsSilence() = runTest {
        val clock = SleepingClock(testScheduler)
        val harness = reported(Harness(this, timeSource = clock))
        // Help covers the list while the phone sleeps for two of the three minutes.
        harness.stop()
        clock.slept += 2.minutes
        harness.model.screenShown()
        runCurrent()
        assertEquals(DiscoveryPhase.NotResponding, harness.phase)

        harness.advance(59.seconds)
        assertEquals(DiscoveryPhase.NotResponding, harness.phase)
        harness.advance(1.seconds)
        assertTrue(harness.state.unresponsiveTVs.isEmpty())
        harness.clear()
    }

    @Test
    fun comingBackToTheScreenShowsTheStepsAtOnce() = runTest {
        // Help covers the list, so its scan stops, and the user restarts the TV meanwhile.
        val harness = reported()
        harness.stop()
        assertEquals(DiscoveryPhase.NotResponding, harness.phase)

        harness.model.screenShown()
        runCurrent()
        assertEquals(2, harness.discovery.scanCount)
        assertEquals(DiscoveryPhase.NotResponding, harness.phase)
        harness.clear()
    }

    @Test
    fun searchAgainStartsOver() = runTest {
        val harness = reported()
        harness.fallSilent()
        harness.model.searchAgain()
        assertEquals(DiscoveryPhase.Searching, harness.phase)
        runCurrent()
        assertEquals(2, harness.discovery.scanCount)

        harness.send(DiscoveryUpdate.Unresponsive(listOf(tv)))
        assertEquals(DiscoveryPhase.NotResponding, harness.phase)
        // The silence before the new search does not count.
        harness.advance(3.minutes)
        assertEquals(DiscoveryPhase.NotResponding, harness.phase)
        harness.clear()
    }

    @Test
    fun helpIsAboutThatTV() = runTest {
        val harness = reported()
        harness.model.needHelpTapped()
        assertEquals(listOf(DiscoveryHelpRequest(tv)), harness.helpRequests)
        harness.clear()
    }

    @Test
    fun helpBelowTheListIsAboutTheTVThatIsMissing() = runTest {
        val harness = reported()
        harness.send(DiscoveryUpdate.Devices(listOf(Samples.lg)))
        assertEquals(DiscoveryPhase.Found, harness.phase)
        harness.model.needHelpTapped()
        harness.model.needHelpTapped(tv)
        val expected = listOf(DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.TvNotFound), DiscoveryHelpRequest(tv))
        assertEquals(expected, harness.helpRequests)
        harness.clear()
    }

    @Test
    fun theTypedAddressIsExplainedOnceTheTVIsReported() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.model.showManualEntry()
        harness.model.manualEntry.text = tv.host
        harness.model.manualEntry.submit()?.join()
        assertEquals(ManualEntryStatus.NotFound(tv.host), harness.model.manualEntry.status)

        harness.send(DiscoveryUpdate.Unresponsive(listOf(tv)))
        assertEquals(ManualEntryStatus.NotResponding(tv.host, tv), harness.model.manualEntry.status)

        // Help is about the TV, once the sheet is gone.
        harness.model.manualEntry.needHelpTapped()
        harness.model.manualEntryDismissed()
        runCurrent()
        assertEquals(listOf(DiscoveryHelpRequest(tv)), harness.helpRequests)
        harness.clear()
    }
}

/** Virtual time plus the time the phone [slept], which no timer sees. */
private class SleepingClock(private val scheduler: TestCoroutineScheduler) :
    AbstractLongTimeSource(DurationUnit.MILLISECONDS) {
    var slept = Duration.ZERO

    override fun read(): Long = scheduler.currentTime + slept.inWholeMilliseconds
}
