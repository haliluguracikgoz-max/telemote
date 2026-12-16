package app.telemote.approot

import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A port of the iOS `AppFlowTests`: every path of the top-level navigation. */
class AppFlowTest {
    private val livingRoom = TVDevice(tvProtocol = TVProtocol.SamsungTizen, name = "Living room", host = "192.168.1.20")
    private val bedroom = TVDevice(tvProtocol = TVProtocol.LgWebOs, name = "Bedroom", host = "192.168.1.21")
    private val demo = TVDevice(tvProtocol = TVProtocol.Demo, name = "Demo TV", host = "demo")

    // Launch

    @Test
    fun aFreshInstallStartsWithOnboarding() {
        assertEquals(AppRoute.Onboarding, AppFlow(isSignedIn = false, lastDevice = null, isOnboardingComplete = false).screen)
    }

    @Test
    fun aReturningUserGoesStraightToTheRemote() {
        val flow = AppFlow(isSignedIn = true, lastDevice = livingRoom, isOnboardingComplete = true)
        assertEquals(AppRoute.Remote(livingRoom), flow.screen)
    }

    @Test
    fun aSignedInUserWithoutTVsSetsUpATV() {
        assertEquals(AppRoute.Setup, AppFlow(isSignedIn = true, lastDevice = null, isOnboardingComplete = true).screen)
    }

    @Test
    fun anOnboardingCutShortGoesOnWhereItStopped() {
        assertEquals(AppRoute.Onboarding, AppFlow(isSignedIn = true, lastDevice = null, isOnboardingComplete = false).screen)
        assertEquals(AppRoute.Onboarding, AppFlow(isSignedIn = false, lastDevice = null, isOnboardingComplete = false).screen)
    }

    @Test
    fun aSignedOutUserSignsInDirectlyAfterOnboarding() {
        val flow = AppFlow(isSignedIn = false, lastDevice = livingRoom, isOnboardingComplete = true)
        assertEquals(AppRoute.SignIn, flow.screen)
    }

    // First run

    @Test
    fun firstRunPairsATVFromOnboarding() {
        var flow = AppFlow(isSignedIn = false, lastDevice = null, isOnboardingComplete = false)
        flow = flow.handle(AppEvent.SignedIn)
        assertEquals(AppRoute.Onboarding, flow.screen)
        assertTrue(flow.isSignedIn)
        flow = flow.handle(AppEvent.DeviceChosen(livingRoom))
        assertEquals(AppRoute.Pairing(livingRoom), flow.screen)
        flow = flow.handle(AppEvent.Paired(livingRoom))
        assertEquals(AppRoute.Remote(livingRoom), flow.screen)
        assertEquals(livingRoom, flow.lastDevice)
        assertTrue(flow.isOnboardingComplete)
    }

    @Test
    fun theDemoTVWorksFromAFreshInstall() {
        var flow = AppFlow(isSignedIn = false, lastDevice = null, isOnboardingComplete = false)
        flow = flow.handle(AppEvent.SignedIn).handle(AppEvent.DemoChosen(demo))
        assertEquals(AppRoute.Remote(demo), flow.screen)
        assertEquals(demo, flow.lastDevice)
        assertFalse(flow.isOnboardingComplete)
    }

    @Test
    fun cancellingPairingDuringOnboardingReturnsToOnboarding() {
        val flow = AppFlow(isSignedIn = true, lastDevice = null, isOnboardingComplete = false)
            .handle(AppEvent.DeviceChosen(livingRoom))
            .handle(AppEvent.PairingCancelled)
        assertEquals(AppRoute.Onboarding, flow.screen)
        assertNull(flow.lastDevice)
    }

    @Test
    fun setupCannotBeCancelledWithoutATV() {
        val flow = AppFlow(isSignedIn = true, lastDevice = null, isOnboardingComplete = true).handle(AppEvent.SetupCancelled)
        assertEquals(AppRoute.Setup, flow.screen)
    }

    // Adding a TV

    @Test
    fun addingATVCanBeCancelled() {
        var flow = AppFlow(isSignedIn = true, lastDevice = livingRoom, isOnboardingComplete = true)
        flow = flow.handle(AppEvent.AddTv)
        assertEquals(AppRoute.Setup, flow.screen)
        flow = flow.handle(AppEvent.SetupCancelled)
        assertEquals(AppRoute.Remote(livingRoom), flow.screen)
    }

    @Test
    fun cancellingPairingFromSetupReturnsToSetup() {
        val flow = AppFlow(isSignedIn = true, lastDevice = livingRoom, isOnboardingComplete = true)
            .handle(AppEvent.AddTv)
            .handle(AppEvent.DeviceChosen(bedroom))
            .handle(AppEvent.PairingCancelled)
        assertEquals(AppRoute.Setup, flow.screen)
        assertEquals(livingRoom, flow.lastDevice)
    }

    @Test
    fun pairingAnotherTVMakesItTheActiveOne() {
        val flow = AppFlow(isSignedIn = true, lastDevice = livingRoom, isOnboardingComplete = true)
            .handle(AppEvent.AddTv)
            .handle(AppEvent.DeviceChosen(bedroom))
            .handle(AppEvent.Paired(bedroom))
        assertEquals(AppRoute.Remote(bedroom), flow.screen)
        assertEquals(bedroom, flow.lastDevice)
    }

    @Test
    fun pairingTheTVAgainReturnsToItsRemoteWhenCancelled() {
        var flow = AppFlow(isSignedIn = true, lastDevice = livingRoom, isOnboardingComplete = true)
        flow = flow.handle(AppEvent.PairAgain(livingRoom))
        assertEquals(AppRoute.Pairing(livingRoom), flow.screen)
        flow = flow.handle(AppEvent.PairingCancelled)
        assertEquals(AppRoute.Remote(livingRoom), flow.screen)

        flow = flow.handle(AppEvent.PairAgain(livingRoom)).handle(AppEvent.Paired(livingRoom))
        assertEquals(AppRoute.Remote(livingRoom), flow.screen)
    }

    @Test
    fun theRemoteSwitchesToAnotherSavedTV() {
        var flow = AppFlow(isSignedIn = true, lastDevice = livingRoom, isOnboardingComplete = true)
        flow = flow.handle(AppEvent.TvSelected(bedroom))
        assertEquals(AppRoute.Remote(bedroom), flow.screen)
        assertEquals(bedroom, flow.lastDevice)

        // Only the remote switches TVs: a late pick during setup does nothing.
        flow = flow.handle(AppEvent.AddTv).handle(AppEvent.TvSelected(livingRoom))
        assertEquals(AppRoute.Setup, flow.screen)
    }

    // Account

    @Test
    fun signingOutKeepsTheTVsForTheNextSignIn() {
        var flow = AppFlow(isSignedIn = true, lastDevice = livingRoom, isOnboardingComplete = true)
        flow = flow.handle(AppEvent.SignedOut)
        assertEquals(AppRoute.SignIn, flow.screen)
        assertFalse(flow.isSignedIn)
        flow = flow.handle(AppEvent.SignedIn)
        assertEquals(AppRoute.Remote(livingRoom), flow.screen)
    }

    @Test
    fun signingOutDuringOnboardingReturnsToOnboarding() {
        val flow = AppFlow(isSignedIn = true, lastDevice = null, isOnboardingComplete = false).handle(AppEvent.SignedOut)
        assertEquals(AppRoute.Onboarding, flow.screen)
        assertFalse(flow.isSignedIn)
    }

    @Test
    fun deletingTheAccountStartsOver() {
        var flow = AppFlow(isSignedIn = true, lastDevice = livingRoom, isOnboardingComplete = true)
        flow = flow.handle(AppEvent.AccountDeleted)
        assertEquals(AppRoute.Onboarding, flow.screen)
        assertNull(flow.lastDevice)
        assertFalse(flow.isOnboardingComplete)
        flow = flow.handle(AppEvent.SignedIn)
        assertEquals(AppRoute.Onboarding, flow.screen)
    }

    // Robustness

    @Test
    fun lateEventsNeverNavigate() {
        var flow = AppFlow(isSignedIn = false, lastDevice = null, isOnboardingComplete = false)
        val stale = listOf(
            AppEvent.DeviceChosen(livingRoom),
            AppEvent.DemoChosen(demo),
            AppEvent.Paired(livingRoom),
            AppEvent.PairingCancelled,
            AppEvent.AddTv,
            AppEvent.SetupCancelled,
        )
        for (event in stale) {
            flow = flow.handle(event)
            assertEquals("$event must not leave onboarding", AppRoute.Onboarding, flow.screen)
        }
        assertNull(flow.lastDevice)
        assertFalse(flow.isSignedIn)
    }

    @Test
    fun aPairingResultForAnotherScreenIsIgnored() {
        val flow = AppFlow(isSignedIn = true, lastDevice = livingRoom, isOnboardingComplete = true).handle(AppEvent.Paired(bedroom))
        assertEquals(AppRoute.Remote(livingRoom), flow.screen)
        assertEquals(livingRoom, flow.lastDevice)
    }

    @Test
    fun anIgnoredEventKeepsTheSameFlow() {
        val flow = AppFlow(isSignedIn = true, lastDevice = livingRoom, isOnboardingComplete = true)
        assertEquals(flow, flow.handle(AppEvent.SetupCancelled))
        assertEquals(flow.hashCode(), flow.handle(AppEvent.PairingCancelled).hashCode())
    }

    // Paywall gate (ADR 0002)

    @Test
    fun theGateCoversEveryScreenAfterSignIn() {
        var flow = AppFlow(isSignedIn = true, lastDevice = livingRoom, isOnboardingComplete = true).withAccess(AccessGate.Locked)
        assertEquals(AppRoute.Paywall, flow.screen)
        assertEquals(AppRoute.Remote(livingRoom), flow.route)
        flow = flow.handle(AppEvent.AddTv)
        assertEquals(AppRoute.Paywall, flow.screen)
        flow = flow.withAccess(AccessGate.Allowed)
        assertEquals(AppRoute.Setup, flow.screen)
    }

    @Test
    fun theGateCoversOnboardingOnceSignedIn() {
        var flow = AppFlow(isSignedIn = false, lastDevice = null, isOnboardingComplete = false).withAccess(AccessGate.Locked)
        assertEquals(AppRoute.Onboarding, flow.screen)
        flow = flow.handle(AppEvent.SignedIn)
        assertEquals(AppRoute.Paywall, flow.screen)
    }

    @Test
    fun theGateNeverBlocksSignIn() {
        var flow = AppFlow(isSignedIn = false, lastDevice = livingRoom, isOnboardingComplete = true).withAccess(AccessGate.Locked)
        assertEquals(AppRoute.SignIn, flow.screen)
        flow = flow.withAccess(AccessGate.Checking)
        assertEquals(AppRoute.SignIn, flow.screen)
    }

    @Test
    fun anUnknownAccessShowsTheCheckUntilItIsDecided() {
        var flow = AppFlow(isSignedIn = true, lastDevice = livingRoom, isOnboardingComplete = true).withAccess(AccessGate.Checking)
        assertEquals(AppRoute.CheckingAccess, flow.screen)
        flow = flow.withAccess(AccessGate.Locked)
        assertEquals(AppRoute.Paywall, flow.screen)
        flow = flow.withAccess(AccessGate.Allowed)
        assertEquals(AppRoute.Remote(livingRoom), flow.screen)
    }

    @Test
    fun signingOutFromBehindThePaywallWorks() {
        val flow = AppFlow(isSignedIn = true, lastDevice = livingRoom, isOnboardingComplete = true)
            .withAccess(AccessGate.Locked)
            .handle(AppEvent.SignedOut)
        assertEquals(AppRoute.SignIn, flow.screen)
    }

    @Test
    fun theDescriptionLeavesOutTheTV() {
        val text = AppFlow(isSignedIn = true, lastDevice = livingRoom, isOnboardingComplete = true).toString()
        assertFalse(text, text.contains("Living room"))
        assertFalse(text, text.contains("192.168"))
    }

    @Test
    fun eachTVHasItsOwnScreenState() {
        assertEquals("remote:${livingRoom.id}", AppRoute.Remote(livingRoom).stateKey)
        assertEquals("pairing:${livingRoom.id}", AppRoute.Pairing(livingRoom).stateKey)
        assertTrue(AppRoute.Pairing(livingRoom).stateKey != AppRoute.Pairing(bedroom).stateKey)
        assertEquals("setup", AppRoute.Setup.stateKey)
        val keys = listOf(AppRoute.Onboarding, AppRoute.SignIn, AppRoute.Setup, AppRoute.Paywall, AppRoute.CheckingAccess)
            .map { it.stateKey }
        assertEquals(keys.size, keys.toSet().size)
    }
}
