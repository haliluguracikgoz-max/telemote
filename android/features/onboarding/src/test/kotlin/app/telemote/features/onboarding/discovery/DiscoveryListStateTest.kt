package app.telemote.features.onboarding.discovery

import app.telemote.core.TVProtocol
import app.telemote.features.onboarding.Samples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of the iOS suite "Discovery list state". */
class DiscoveryListStateTest {
    private var state = DiscoveryListState(Samples.phaseOneProtocols)

    private fun apply(event: DiscoveryEvent): DiscoveryEffect? {
        val transition = state.reduce(event)
        state = transition.state
        return transition.effect
    }

    private fun received(update: DiscoveryUpdate) = apply(DiscoveryEvent.Received(update))

    private fun scanning() {
        apply(DiscoveryEvent.ScanStarted(clearsList = false))
    }

    private val names: List<String> get() = state.tvs.map { it.name }

    @Test
    fun movesFromSearchingToSlowToEmpty() {
        assertEquals(DiscoveryPhase.Idle, state.phase)
        apply(DiscoveryEvent.ScanStarted(clearsList = false))
        assertEquals(DiscoveryPhase.Searching, state.phase)
        apply(DiscoveryEvent.SlowThresholdPassed)
        assertEquals(DiscoveryPhase.Slow, state.phase)
        apply(DiscoveryEvent.EmptyThresholdPassed)
        assertEquals(DiscoveryPhase.Empty, state.phase)
        assertEquals(ScanStatus.Finished, state.status)
    }

    @Test
    fun aFinishedScanWithoutTVsIsEmpty() {
        scanning()
        apply(DiscoveryEvent.ScanFinished)
        assertEquals(DiscoveryPhase.Empty, state.phase)
        assertEquals(ScanStatus.Finished, state.status)
    }

    @Test
    fun foundTVsWinOverTimers() {
        scanning()
        received(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        apply(DiscoveryEvent.SlowThresholdPassed)
        apply(DiscoveryEvent.EmptyThresholdPassed)
        assertEquals(DiscoveryPhase.Found, state.phase)
        assertEquals(listOf("Living Room TV"), names)
        assertEquals(LocalNetworkPermission.Status.Granted, state.permission.status)
    }

    @Test
    fun recoveryAndNoNetworkTakePrecedence() {
        scanning()
        received(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        received(DiscoveryUpdate.Network(isAvailable = false))
        assertEquals(DiscoveryPhase.NoNetwork, state.phase)
        received(DiscoveryUpdate.Access(LocalNetworkAccess.Denied))
        assertEquals(DiscoveryPhase.PermissionDenied, state.phase)
        received(DiscoveryUpdate.Access(LocalNetworkAccess.Granted))
        received(DiscoveryUpdate.Network(isAvailable = true))
        assertEquals(DiscoveryPhase.Found, state.phase)
    }

    @Test
    fun mergesOneTVReportedByTwoProtocols() {
        scanning()
        val dlna = Samples.tv(TVProtocol.Dlna, name = "", host = "192.168.1.50", manufacturer = "Sony", model = "XR-55A80L")
        val android = Samples.tv(TVProtocol.AndroidTvRemote, name = "Sony TV", host = "192.168.1.50")
        received(DiscoveryUpdate.Devices(listOf(dlna, android)))
        assertEquals(1, state.tvs.size)
        val tv = state.tvs.single()
        assertEquals(TVProtocol.AndroidTvRemote, tv.tvProtocol)
        assertEquals("Sony", tv.brand)
        assertEquals("XR-55A80L", tv.model)
        assertEquals(0, state.unsupportedCount)
    }

    @Test
    fun mergesByHardwareIdAndKeepsTVsWithDifferentMacsApart() {
        scanning()
        val first = Samples.tv(TVProtocol.SamsungTizen, host = "192.168.1.20", hardwareIds = setOf("uuid:1"))
        val sameTV = Samples.tv(TVProtocol.SamsungTizen, host = "192.168.1.21", hardwareIds = setOf("uuid:1"))
        val otherA = Samples.tv(TVProtocol.LgWebOs, host = "192.168.1.30", mac = "aa:bb:cc:dd:ee:01")
        val otherB = Samples.tv(TVProtocol.LgWebOs, host = "192.168.1.30", mac = "aa:bb:cc:dd:ee:02")
        received(DiscoveryUpdate.Devices(listOf(first, sameTV, otherA, otherB)))
        assertEquals(3, state.tvs.size)
    }

    @Test
    fun keepsRowsStableAsUpdatesArrive() {
        scanning()
        val living = Samples.tv(TVProtocol.SamsungTizen, name = "Living Room TV", host = "192.168.1.20")
        val bedroom = Samples.tv(TVProtocol.LgWebOs, name = "Bedroom TV", host = "192.168.1.30")
        received(DiscoveryUpdate.Devices(listOf(living, bedroom)))
        val ids = state.tvs.map { it.id }

        // The scanner may hand out new ids for the same TVs; rows keep their identity and place.
        val kitchen = Samples.tv(TVProtocol.RokuEcp, name = "Kitchen", host = "192.168.1.40")
        val bedroomAgain = Samples.tv(TVProtocol.LgWebOs, name = "Bedroom TV", host = "192.168.1.30")
        val livingAgain = Samples.tv(TVProtocol.SamsungTizen, name = "Living Room TV", host = "192.168.1.20")
        received(DiscoveryUpdate.Devices(listOf(bedroomAgain, kitchen, livingAgain)))
        assertEquals(listOf("Living Room TV", "Bedroom TV", "Kitchen"), names)
        assertEquals(ids, state.tvs.map { it.id }.take(2))

        received(DiscoveryUpdate.Devices(listOf(kitchen)))
        assertEquals(listOf("Kitchen"), names)
    }

    @Test
    fun countsUnsupportedTVsButNotRenderersOrTheDemo() {
        scanning()
        val fireTV = Samples.tv(TVProtocol.FireTv, name = "Fire TV", host = "192.168.1.60")
        val speaker = Samples.tv(TVProtocol.Dlna, name = "Speaker", host = "192.168.1.61")
        val demo = Samples.tv(TVProtocol.Demo, name = "Demo", host = "demo")
        received(DiscoveryUpdate.Devices(listOf(fireTV, speaker, demo)))
        assertTrue(state.tvs.isEmpty())
        assertEquals(1, state.unsupportedCount)
        assertEquals(DiscoveryPhase.Searching, state.phase)
        assertEquals(LocalNetworkPermission.Status.Granted, state.permission.status)
    }

    @Test
    fun countsTVsDiscoveryReportsAsUnsupported() {
        scanning()
        val oldSamsung = Samples.tv(TVProtocol.SamsungTizen, name = "Bedroom TV", host = "192.168.1.62")
        received(DiscoveryUpdate.Unsupported(listOf(oldSamsung)))
        assertTrue(state.tvs.isEmpty())
        assertEquals(1, state.unsupportedCount)
        assertEquals(LocalNetworkPermission.Status.Granted, state.permission.status)

        received(DiscoveryUpdate.Devices(listOf(Samples.tv(TVProtocol.FireTv, name = "Fire TV", host = "192.168.1.60"))))
        assertEquals(2, state.unsupportedCount)
        received(DiscoveryUpdate.Unsupported(emptyList()))
        assertEquals(1, state.unsupportedCount)

        received(DiscoveryUpdate.Unsupported(listOf(oldSamsung)))
        apply(DiscoveryEvent.ScanStarted(clearsList = true))
        assertEquals(0, state.unsupportedCount)
    }

    @Test
    fun aFinishedSearchStillListsTVsFoundLater() {
        scanning()
        apply(DiscoveryEvent.EmptyThresholdPassed)
        assertEquals(ScanStatus.Finished, state.status)
        assertEquals(DiscoveryPhase.Empty, state.phase)

        received(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        assertEquals(DiscoveryPhase.Found, state.phase)
        assertEquals(listOf("Living Room TV"), names)
    }

    @Test
    fun theScannersOwnSearchEndDoesNotEndTheSearch() {
        // The search window ends the search: it waits in the background, the scanner's does not.
        scanning()
        apply(DiscoveryEvent.SlowThresholdPassed)
        received(DiscoveryUpdate.SearchFinished)
        assertEquals(ScanStatus.Scanning, state.status)
        assertEquals(DiscoveryPhase.Slow, state.phase)
    }

    @Test
    fun theBackgroundPausesASearchAndComingBackGoesOn() {
        scanning()
        apply(DiscoveryEvent.SlowThresholdPassed)
        assertEquals(DiscoveryEffect.PauseScan, apply(DiscoveryEvent.AppWentToBackground))
        assertEquals(ScanStatus.Paused, state.status)
        assertEquals(DiscoveryPhase.Slow, state.phase)

        assertEquals(DiscoveryEffect.ResumeScan, apply(DiscoveryEvent.AppBecameActive))
        apply(DiscoveryEvent.ScanResumed)
        assertEquals(ScanStatus.Scanning, state.status)
        assertEquals(WaitStage.Slow, state.waitStage)
    }

    @Test
    fun aResumedScanKeepsTheTVsFoundBefore() {
        scanning()
        received(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        apply(DiscoveryEvent.AppWentToBackground)
        apply(DiscoveryEvent.ScanResumed)
        assertTrue(state.isListFromEarlierScan)
        received(DiscoveryUpdate.Devices(emptyList()))
        assertEquals(listOf("Living Room TV"), names)
        assertEquals(DiscoveryPhase.Found, state.phase)
    }

    /** Android: the app keeps running in the background, so the scan that watches after the search stops there. */
    @Test
    fun theBackgroundStopsTheScanOfAFinishedSearch() {
        scanning()
        apply(DiscoveryEvent.EmptyThresholdPassed)
        assertEquals(DiscoveryEffect.StopScan, apply(DiscoveryEvent.AppWentToBackground))
        assertEquals(ScanStatus.Finished, state.status)
        assertEquals(DiscoveryPhase.Empty, state.phase)
        assertEquals(DiscoveryEffect.RestartScan, apply(DiscoveryEvent.AppBecameActive))
    }

    /** Android: a running scan checks the permission again and only searches once it is granted. */
    @Test
    fun accessComingBackDuringAScanStartsTheSearchWindowOver() {
        scanning()
        received(DiscoveryUpdate.Access(LocalNetworkAccess.Denied))
        apply(DiscoveryEvent.SlowThresholdPassed)
        apply(DiscoveryEvent.EmptyThresholdPassed)
        assertEquals(DiscoveryPhase.PermissionDenied, state.phase)

        assertEquals(DiscoveryEffect.RestartWindow, received(DiscoveryUpdate.Access(LocalNetworkAccess.Granted)))
        assertEquals(ScanStatus.Scanning, state.status)
        assertEquals(WaitStage.Brief, state.waitStage)
        assertEquals(DiscoveryPhase.Searching, state.phase)
    }

    @Test
    fun accessReportedDuringASearchLeavesTheWindowAlone() {
        scanning()
        apply(DiscoveryEvent.SlowThresholdPassed)
        assertNull(received(DiscoveryUpdate.Access(LocalNetworkAccess.Granted)))
        assertEquals(DiscoveryPhase.Slow, state.phase)
    }

    @Test
    fun ignoresDevicesWithoutAnAddress() {
        scanning()
        received(DiscoveryUpdate.Devices(listOf(Samples.tv(TVProtocol.SamsungTizen, host = ""))))
        assertTrue(state.tvs.isEmpty())
        assertEquals(LocalNetworkPermission.Status.Requested, state.permission.status)
    }

    @Test
    fun keepsTheEarlierListUntilARestartedScanFindsTVs() {
        scanning()
        received(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        apply(DiscoveryEvent.ScanStarted(clearsList = false))
        assertTrue(state.isListFromEarlierScan)
        received(DiscoveryUpdate.Devices(emptyList()))
        assertEquals(listOf("Living Room TV"), names)
        received(DiscoveryUpdate.Devices(listOf(Samples.lg)))
        assertEquals(listOf("Bedroom TV"), names)
        assertFalse(state.isListFromEarlierScan)
    }

    @Test
    fun dropsTheEarlierListWhenTheRestartedScanGivesUp() {
        scanning()
        received(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        apply(DiscoveryEvent.ScanStarted(clearsList = false))
        apply(DiscoveryEvent.EmptyThresholdPassed)
        assertTrue(state.tvs.isEmpty())
        assertEquals(DiscoveryPhase.Empty, state.phase)
    }

    @Test
    fun searchAgainClearsTheList() {
        scanning()
        received(DiscoveryUpdate.Devices(listOf(Samples.samsung, Samples.tv(TVProtocol.FireTv, host = "192.168.1.60"))))
        apply(DiscoveryEvent.ScanStarted(clearsList = true))
        assertTrue(state.tvs.isEmpty())
        assertEquals(0, state.unsupportedCount)
        assertEquals(DiscoveryPhase.Searching, state.phase)
    }

    @Test
    fun comingBackRestartsAFinishedScan() {
        scanning()
        apply(DiscoveryEvent.ScanFinished)
        assertEquals(DiscoveryEffect.RestartScan, apply(DiscoveryEvent.AppBecameActive))

        state = DiscoveryListState(Samples.phaseOneProtocols)
        scanning()
        assertNull(apply(DiscoveryEvent.AppBecameActive))
    }

    @Test
    fun comingBackFromSettingsChecksAccessAgain() {
        scanning()
        received(DiscoveryUpdate.Access(LocalNetworkAccess.Denied))
        apply(DiscoveryEvent.OpenSettingsTapped)
        assertEquals(LocalNetworkPermission.Status.InSettings, state.permission.status)
        assertEquals(DiscoveryEffect.RestartScan, apply(DiscoveryEvent.AppBecameActive))
        assertEquals(LocalNetworkPermission.Status.Rechecking, state.permission.status)
        assertEquals(DiscoveryPhase.PermissionDenied, state.phase)
        apply(DiscoveryEvent.RecheckGracePassed)
        assertEquals(DiscoveryPhase.Searching, state.phase)
    }

    @Test
    fun checkAgainRestartsOnlyWhenDenied() {
        scanning()
        assertNull(apply(DiscoveryEvent.CheckAgainTapped))
        received(DiscoveryUpdate.Access(LocalNetworkAccess.Denied))
        assertEquals(DiscoveryEffect.RestartScan, apply(DiscoveryEvent.CheckAgainTapped))
    }

    @Test
    fun stoppingKeepsTheList() {
        scanning()
        received(DiscoveryUpdate.Devices(listOf(Samples.samsung)))
        apply(DiscoveryEvent.ScanStopped)
        assertEquals(ScanStatus.Idle, state.status)
        assertEquals(DiscoveryPhase.Found, state.phase)
    }

    @Test
    fun neverListsTheDemoOrDlnaAsSupported() {
        val state = DiscoveryListState(setOf(TVProtocol.SamsungTizen, TVProtocol.Demo, TVProtocol.Dlna))
        assertEquals(setOf(TVProtocol.SamsungTizen), state.supportedProtocols)
    }
}
