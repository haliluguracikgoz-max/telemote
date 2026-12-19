@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.features.onboarding.discovery

import androidx.lifecycle.ViewModelStore
import app.cash.turbine.test
import app.telemote.core.TVError
import app.telemote.features.onboarding.FakeDiscovery
import app.telemote.features.onboarding.MainDispatcherRule
import app.telemote.features.onboarding.ProbeFailure
import app.telemote.features.onboarding.Samples
import app.telemote.features.onboarding.make
import app.telemote.features.onboarding.testDependencies
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * A discovery screen with a fake scanner on virtual time. [start] and [stop] stand in for the
 * screen appearing and going away; [routes] records every hand-off.
 */
internal class Harness(
    private val scope: TestScope,
    isDemoAvailable: Boolean = true,
    timeSource: TimeSource = scope.testScheduler.timeSource,
) {
    val discovery = FakeDiscovery()
    val foreground = MutableStateFlow(true)
    val store = ViewModelStore()
    val model = store.make(DiscoveryListViewModel::class) {
        DiscoveryListViewModel(
            testDependencies(
                discovery,
                timeSource,
                isDemoAvailable = isDemoAvailable,
                isInForeground = foreground,
            ),
        )
    }
    val routes = mutableListOf<DiscoveryRoute>()

    init {
        scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
            model.routes.collect { routes += it }
        }
    }

    val state: DiscoveryListState get() = model.state.value
    val phase: DiscoveryPhase get() = state.phase
    val names: List<String> get() = state.tvs.map { it.name }

    val helpRequests: List<DiscoveryHelpRequest>
        get() = routes.filterIsInstance<DiscoveryRoute.NeedHelp>().map { it.request }

    val selected get() = routes.filterIsInstance<DiscoveryRoute.SelectTV>().map { it.device }

    fun start() {
        model.screenShown()
        scope.runCurrent()
        assertEquals("the first scan starts", 1, discovery.scanCount)
    }

    fun stop() {
        model.screenHidden()
        scope.runCurrent()
    }

    fun send(update: DiscoveryUpdate) {
        discovery.send(update)
        scope.runCurrent()
    }

    /** Moves virtual time on by [duration] and runs everything that is due. */
    fun advance(duration: Duration) {
        scope.advanceTimeBy(duration)
        scope.runCurrent()
    }

    fun clear() {
        store.clear()
        scope.runCurrent()
    }
}

/** Port of the iOS suite "Discovery list model". */
class DiscoveryListViewModelTest {
    @get:Rule val mainDispatcher = MainDispatcherRule()

    @Test
    fun listsTVsAsTheyAreFound() = runTest {
        val harness = Harness(this)
        harness.start()
        assertEquals(DiscoveryPhase.Searching, harness.phase)
        assertTrue(harness.state.isScanning)

        harness.send(DiscoveryUpdate.Access(LocalNetworkAccess.Granted))
        harness.send(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        assertEquals(listOf("Living Room TV"), harness.names)
        assertEquals(DiscoveryPhase.Found, harness.phase)

        harness.send(DiscoveryUpdate.Devices(listOf(Samples.samsung, Samples.lg)))
        assertEquals(2, harness.state.tvs.size)

        harness.stop()
        assertFalse(harness.state.isScanning)
        assertEquals(DiscoveryPhase.Found, harness.phase)
        assertEquals(1, harness.discovery.endedScanCount)
        harness.clear()
    }

    @Test
    fun publishesTheListAsItChanges() = runTest {
        val harness = Harness(this)
        harness.model.state.test {
            assertEquals(DiscoveryPhase.Idle, awaitItem().phase)
            harness.start()
            assertEquals(DiscoveryPhase.Searching, awaitItem().phase)
            harness.send(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
            val found = awaitItem()
            assertEquals(DiscoveryPhase.Found, found.phase)
            assertEquals(listOf("Living Room TV"), found.tvs.map { it.name })
            cancelAndIgnoreRemainingEvents()
        }
        harness.clear()
    }

    @Test
    fun aTVFoundLateEndsTheEmptyState() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.advance(4.seconds)
        harness.advance(296.seconds)
        assertEquals(DiscoveryPhase.Empty, harness.phase)

        harness.send(DiscoveryUpdate.Devices(listOf(Samples.roku)))
        assertEquals(DiscoveryPhase.Found, harness.phase)
        harness.clear()
    }

    @Test
    fun aScanThatEndsIsEmptyAndRestartsWhenTheAppComesBack() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.discovery.finishScan()
        runCurrent()
        assertEquals(DiscoveryPhase.Empty, harness.phase)
        assertFalse(harness.state.isScanning)

        harness.model.appBecameActive()
        assertEquals(DiscoveryPhase.Searching, harness.phase)
        runCurrent()
        assertEquals(2, harness.discovery.scanCount)
        harness.clear()
    }

    @Test
    fun comingBackDuringAScanKeepsIt() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.send(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        assertEquals(DiscoveryPhase.Found, harness.phase)

        harness.model.appBecameActive()
        runCurrent()
        assertFalse(harness.state.isListFromEarlierScan)
        assertEquals(1, harness.discovery.scanCount)
        harness.clear()
    }

    @Test
    fun searchAgainClearsTheListAndScansAgain() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.send(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        assertEquals(DiscoveryPhase.Found, harness.phase)

        harness.model.searchAgain()
        assertTrue(harness.state.tvs.isEmpty())
        assertEquals(DiscoveryPhase.Searching, harness.phase)
        runCurrent()
        assertEquals(2, harness.discovery.scanCount)
        assertEquals(1, harness.discovery.endedScanCount)

        harness.send(DiscoveryUpdate.Devices(listOf(Samples.lg)))
        assertEquals(listOf("Bedroom TV"), harness.names)
        harness.clear()
    }

    @Test
    fun recoversAfterTheUserAllowsAccessInSettings() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.send(DiscoveryUpdate.Access(LocalNetworkAccess.Denied))
        assertEquals(DiscoveryPhase.PermissionDenied, harness.phase)

        harness.model.openSettingsTapped()
        harness.model.appBecameActive()
        assertTrue(harness.state.isRecheckingAccess)
        assertEquals(DiscoveryPhase.PermissionDenied, harness.phase)
        runCurrent()
        assertEquals(2, harness.discovery.scanCount)

        harness.send(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        assertEquals(DiscoveryPhase.Found, harness.phase)
        assertFalse(harness.state.isRecheckingAccess)
        harness.clear()
    }

    @Test
    fun aVisitToSettingsIsNoticedWhenTheAppComesBack() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.send(DiscoveryUpdate.Access(LocalNetworkAccess.Denied))
        harness.model.openSettingsTapped()

        // Settings is another app: this one goes to the background, then comes back.
        harness.foreground.value = false
        runCurrent()
        harness.foreground.value = true
        runCurrent()
        assertTrue(harness.state.isRecheckingAccess)
        assertEquals(2, harness.discovery.scanCount)

        harness.send(DiscoveryUpdate.Access(LocalNetworkAccess.Granted))
        assertEquals(DiscoveryPhase.Searching, harness.phase)
        harness.clear()
    }

    @Test
    fun aRecheckWithoutARefusalGoesBackToSearching() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.send(DiscoveryUpdate.Access(LocalNetworkAccess.Denied))
        assertEquals(DiscoveryPhase.PermissionDenied, harness.phase)

        harness.model.checkAgainTapped()
        runCurrent()
        assertEquals(2, harness.discovery.scanCount)
        harness.advance(2.seconds)
        assertEquals(DiscoveryPhase.Searching, harness.phase)
        assertFalse(harness.state.isRecheckingAccess)
        harness.clear()
    }

    @Test
    fun aRecheckThatIsRefusedAgainStaysOnRecovery() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.send(DiscoveryUpdate.Access(LocalNetworkAccess.Denied))
        assertEquals(DiscoveryPhase.PermissionDenied, harness.phase)

        harness.model.checkAgainTapped()
        runCurrent()
        assertEquals(2, harness.discovery.scanCount)
        harness.send(DiscoveryUpdate.Access(LocalNetworkAccess.Denied))
        assertFalse(harness.state.isRecheckingAccess)
        assertEquals(DiscoveryPhase.PermissionDenied, harness.phase)
        harness.clear()
    }

    @Test
    fun showsWhenThereIsNoNetwork() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.send(DiscoveryUpdate.Network(isAvailable = false))
        assertEquals(DiscoveryPhase.NoNetwork, harness.phase)

        harness.model.needHelpTapped()
        assertEquals(listOf(DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.NoNetwork)), harness.helpRequests)
        harness.clear()
    }

    @Test
    fun helpExplainsWhyItWasAskedFor() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.model.needHelpTapped()
        harness.send(DiscoveryUpdate.Access(LocalNetworkAccess.Denied))
        assertEquals(DiscoveryPhase.PermissionDenied, harness.phase)
        harness.model.needHelpTapped()
        assertEquals(
            listOf(DiscoveryHelpRequest.Reason.TvNotFound, DiscoveryHelpRequest.Reason.LocalNetworkDenied),
            harness.helpRequests.map { it.reason },
        )
        assertTrue(harness.helpRequests.all { it.tvProtocol == null && it.issue == null })
        harness.clear()
    }

    @Test
    fun selectingATVStartsPairing() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.send(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        harness.model.select(harness.state.tvs.single())
        assertEquals(listOf("192.168.1.20"), harness.selected.map { it.host })
        harness.clear()
    }

    @Test
    fun deliversEachRouteOnce() = runTest {
        val discovery = FakeDiscovery()
        val store = ViewModelStore()
        val model = store.make(DiscoveryListViewModel::class) {
            DiscoveryListViewModel(testDependencies(discovery, testScheduler.timeSource))
        }
        model.tryDemoTapped()
        model.needHelpTapped()
        model.routes.test {
            assertEquals(DiscoveryRoute.TryDemo, awaitItem())
            assertEquals(
                DiscoveryRoute.NeedHelp(DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.TvNotFound)),
                awaitItem(),
            )
            expectNoEvents()
        }
        store.clear()
    }

    @Test
    fun offersTheDemoOnlyWhenItIsAvailable() = runTest {
        val available = Harness(this, isDemoAvailable = true)
        assertTrue(available.model.isDemoAvailable)
        available.model.tryDemoTapped()
        assertEquals(listOf<DiscoveryRoute>(DiscoveryRoute.TryDemo), available.routes)

        val hidden = Harness(this, isDemoAvailable = false)
        assertFalse(hidden.model.isDemoAvailable)
        hidden.model.tryDemoTapped()
        assertTrue(hidden.routes.isEmpty())
        available.clear()
        hidden.clear()
    }

    @Test
    fun stopsTimersAndTheScanWhenTheScreenGoesAway() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.stop()
        assertEquals(DiscoveryPhase.Idle, harness.phase)
        assertEquals(1, harness.discovery.endedScanCount)

        // No timer is left to end a search that is not running.
        harness.advance(10.minutes)
        assertEquals(DiscoveryPhase.Idle, harness.phase)
        harness.clear()
    }

    @Test
    fun comingBackToTheScreenScansAgainAndKeepsTheList() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.send(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        harness.stop()

        harness.model.screenShown()
        runCurrent()
        assertEquals(2, harness.discovery.scanCount)
        assertTrue(harness.state.isListFromEarlierScan)
        assertEquals(DiscoveryPhase.Found, harness.phase)
        harness.clear()
    }

    @Test
    fun showingTheScreenAgainKeepsTheRunningScan() = runTest {
        // A configuration change draws the screen again; the scan and its window go on.
        val harness = Harness(this)
        harness.start()
        harness.advance(4.seconds)
        harness.model.screenShown()
        runCurrent()
        assertEquals(1, harness.discovery.scanCount)
        assertEquals(DiscoveryPhase.Slow, harness.phase)
        harness.clear()
    }

    @Test
    fun clearingTheViewModelStopsTheScan() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.clear()
        assertEquals(1, harness.discovery.endedScanCount)
    }

    @Test
    fun aFailingScannerEndsTheSearch() = runTest {
        val store = ViewModelStore()
        val failing = object : TVDiscovering {
            override fun scan() = kotlinx.coroutines.flow.flow<DiscoveryUpdate> { throw IllegalStateException("scanner failed") }

            override suspend fun probe(host: String): ProbeResult = ProbeResult.NotFound
        }
        val model = store.make(DiscoveryListViewModel::class) {
            DiscoveryListViewModel(testDependencies(failing, testScheduler.timeSource))
        }
        model.screenShown()
        runCurrent()
        assertEquals(DiscoveryPhase.Empty, model.state.value.phase)
        store.clear()
    }
}

/** The search goes on for 5 minutes of foreground time (#28). Port of "Discovery list search window". */
class DiscoveryListSearchWindowTest {
    @get:Rule val mainDispatcher = MainDispatcherRule()

    @Test
    fun theEmptyStateComesAtFiveMinutesNotBefore() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.advance(4.seconds)
        assertEquals(DiscoveryPhase.Slow, harness.phase)

        harness.advance(295.seconds)
        assertEquals(DiscoveryPhase.Slow, harness.phase)
        assertTrue(harness.state.isScanning)

        harness.advance(1.seconds)
        assertEquals(DiscoveryPhase.Empty, harness.phase)
        assertFalse(harness.state.isScanning)
        harness.clear()
    }

    @Test
    fun aTVFoundAtFourFiftyNineIsListed() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.advance(4.seconds)
        harness.advance(295.seconds)
        harness.send(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        assertEquals(DiscoveryPhase.Found, harness.phase)

        // The window ends: the list stays, and the search is over.
        harness.advance(1.seconds)
        assertFalse(harness.state.isScanning)
        assertEquals(DiscoveryPhase.Found, harness.phase)
        assertEquals(listOf("Living Room TV"), harness.names)
        harness.clear()
    }

    @Test
    fun aTVFoundAfterTheWindowIsListed() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.advance(5.minutes)
        assertEquals(DiscoveryPhase.Empty, harness.phase)

        // The scan goes on watching after the window.
        harness.advance(3.minutes)
        harness.send(DiscoveryUpdate.Devices(listOf(Samples.lg)))
        assertEquals(DiscoveryPhase.Found, harness.phase)
        harness.clear()
    }

    @Test
    fun searchAgainStartsAFreshFiveMinutes() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.advance(4.seconds)
        harness.advance(236.seconds)
        assertEquals(DiscoveryPhase.Slow, harness.phase)

        harness.model.searchAgain()
        assertEquals(DiscoveryPhase.Searching, harness.phase)
        runCurrent()
        assertEquals(2, harness.discovery.scanCount)
        harness.advance(4.seconds)
        harness.advance(295.seconds)
        assertEquals(DiscoveryPhase.Slow, harness.phase)

        harness.advance(1.seconds)
        assertEquals(DiscoveryPhase.Empty, harness.phase)
        harness.clear()
    }

    @Test
    fun theWindowWaitsWhileTheAppIsInTheBackground() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.advance(4.seconds)
        harness.advance(116.seconds)

        // Two minutes in, the app goes to the background for ten minutes: the scan stops.
        harness.foreground.value = false
        runCurrent()
        assertEquals(1, harness.discovery.endedScanCount)
        harness.advance(600.seconds)
        assertEquals(DiscoveryPhase.Slow, harness.phase)

        // Back in the foreground, a new scan runs for the three minutes left.
        harness.foreground.value = true
        runCurrent()
        assertEquals(2, harness.discovery.scanCount)
        harness.advance(179.seconds)
        assertEquals(DiscoveryPhase.Slow, harness.phase)

        harness.advance(1.seconds)
        assertEquals(DiscoveryPhase.Empty, harness.phase)
        harness.clear()
    }

    @Test
    fun theWindowWaitsAcrossSeveralTripsToTheBackground() = runTest {
        val harness = Harness(this)
        harness.start()
        repeat(3) {
            harness.advance(1.minutes)
            harness.model.appWentToBackground()
            runCurrent()
            harness.advance(30.minutes)
            harness.model.appBecameActive()
            runCurrent()
        }
        // Three minutes of foreground time are used; two are left.
        harness.advance(119.seconds)
        assertEquals(DiscoveryPhase.Slow, harness.phase)
        harness.advance(1.seconds)
        assertEquals(DiscoveryPhase.Empty, harness.phase)
        harness.clear()
    }

    /** Android: the app keeps running in the background, where a scan that watches after the window stops. */
    @Test
    fun theBackgroundStopsAScanThatWatchesAfterTheWindow() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.advance(5.minutes)
        assertEquals(DiscoveryPhase.Empty, harness.phase)

        harness.foreground.value = false
        runCurrent()
        assertEquals(1, harness.discovery.endedScanCount)
        assertEquals(DiscoveryPhase.Empty, harness.phase)

        // Back in the foreground, a new search starts.
        harness.foreground.value = true
        runCurrent()
        assertEquals(2, harness.discovery.scanCount)
        assertEquals(DiscoveryPhase.Searching, harness.phase)
        harness.clear()
    }

    /**
     * Android: the running scan sees the permission granted (here before the request's answer
     * reaches the screen) and only searches from then on, so the window starts over.
     */
    @Test
    fun accessGrantedDuringTheScanStartsAFreshFiveMinutes() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.send(DiscoveryUpdate.Access(LocalNetworkAccess.Denied))
        harness.advance(6.minutes)
        assertEquals(DiscoveryPhase.PermissionDenied, harness.phase)

        harness.send(DiscoveryUpdate.Access(LocalNetworkAccess.Granted))
        harness.model.checkAgainTapped()
        runCurrent()
        assertEquals(DiscoveryPhase.Searching, harness.phase)
        assertTrue(harness.state.isScanning)
        assertEquals("the same scan goes on", 1, harness.discovery.scanCount)

        harness.advance(4.seconds)
        harness.advance(295.seconds)
        assertEquals(DiscoveryPhase.Slow, harness.phase)
        harness.advance(1.seconds)
        assertEquals(DiscoveryPhase.Empty, harness.phase)
        harness.clear()
    }

    @Test
    fun theScannersOwnSearchEndDoesNotEmptyTheList() = runTest {
        val harness = Harness(this)
        harness.start()
        harness.send(DiscoveryUpdate.SearchFinished)
        harness.send(DiscoveryUpdate.Access(LocalNetworkAccess.Granted))
        assertEquals(LocalNetworkPermission.Status.Granted, harness.state.permission.status)
        assertEquals(DiscoveryPhase.Searching, harness.phase)
        assertTrue(harness.state.isScanning)
        harness.clear()
    }
}

/** Port of "Discovery list manual entry". */
class DiscoveryListManualEntryTest {
    @get:Rule val mainDispatcher = MainDispatcherRule()

    @Test
    fun manualEntryStartsPairingOnceTheSheetCloses() = runTest {
        val harness = Harness(this)
        harness.discovery.probeHandler = { ProbeResult.Found(Samples.samsung) }
        harness.model.showManualEntry()
        assertTrue(harness.model.isManualEntryPresented.value)

        harness.model.manualEntry.text = "192.168.1.20"
        harness.model.manualEntry.submit()?.join()
        assertFalse(harness.model.isManualEntryPresented.value)
        assertTrue(harness.selected.isEmpty())

        harness.model.manualEntryDismissed()
        runCurrent()
        assertEquals(listOf(Samples.samsung), harness.selected)
        harness.model.manualEntryDismissed()
        runCurrent()
        assertEquals(1, harness.selected.size)
        harness.clear()
    }

    @Test
    fun manualEntryHelpOpensOnceTheSheetCloses() = runTest {
        val harness = Harness(this)
        harness.discovery.probeHandler = { ProbeResult.NotFound }
        harness.model.showManualEntry()
        harness.model.manualEntry.text = "192.168.1.77"
        harness.model.manualEntry.submit()?.join()
        harness.model.manualEntry.needHelpTapped()
        assertFalse(harness.model.isManualEntryPresented.value)
        assertTrue(harness.helpRequests.isEmpty())

        harness.model.manualEntryDismissed()
        runCurrent()
        assertEquals(listOf(DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.AddressNotAnswering)), harness.helpRequests)
        assertEquals(TVError.Unreachable, harness.helpRequests.first().issue)
        harness.clear()
    }

    @Test
    fun closingTheSheetWithoutAResultHandsOffNothing() = runTest {
        val harness = Harness(this)
        harness.discovery.probeHandler = {
            delay(60.seconds)
            ProbeResult.Found(Samples.samsung)
        }
        harness.model.showManualEntry()
        harness.model.manualEntry.text = "192.168.1.20"
        val check = harness.model.manualEntry.submit()
        assertTrue(harness.model.manualEntry.isChecking)

        harness.model.manualEntryDismissed()
        assertFalse(harness.model.manualEntry.isChecking)
        check?.join()
        runCurrent()
        assertTrue(harness.routes.isEmpty())
        harness.clear()
    }

    @Test
    fun reopeningTheSheetKeepsTheAddressButNotTheResult() = runTest {
        val harness = Harness(this)
        harness.discovery.probeHandler = { throw ProbeFailure() }
        harness.model.showManualEntry()
        harness.model.manualEntry.text = "192.168.1.77"
        harness.model.manualEntry.submit()?.join()
        assertEquals(ManualEntryStatus.NotFound("192.168.1.77"), harness.model.manualEntry.status)
        harness.model.manualEntryDismissed()

        harness.model.showManualEntry()
        assertEquals("192.168.1.77", harness.model.manualEntry.text)
        assertEquals(ManualEntryStatus.Editing, harness.model.manualEntry.status)
        assertEquals(null, harness.model.manualEntry.check.value.checkedText)
        harness.clear()
    }
}
