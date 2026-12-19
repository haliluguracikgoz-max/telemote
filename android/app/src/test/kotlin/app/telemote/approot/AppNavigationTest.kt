package app.telemote.approot

import android.content.Context
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.telemote.analytics.PaywallShowReason
import app.telemote.analytics.UsageSharingConsent
import app.telemote.backend.BackendClient
import app.telemote.backend.InMemoryTokenStore
import app.telemote.backend.RemoteConfig
import app.telemote.backend.RemoteConfigSnapshot
import app.telemote.backend.StoredSession
import app.telemote.core.SavedDevices
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.entitlements.LockReason
import app.telemote.features.auth.SignInViewModel
import app.telemote.features.onboarding.InMemoryOnboardingProgressStore
import app.telemote.features.onboarding.OnboardingProgress
import app.telemote.features.onboarding.discovery.DiscoveryHelpRequest
import app.telemote.features.onboarding.discovery.StaticTVDiscovery
import app.telemote.features.pairing.TVBrandFamily
import app.telemote.features.pairing.troubleshooting.TroubleshootingContext
import app.telemote.features.pairing.troubleshooting.TroubleshootingTestStatus
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic
import app.telemote.features.remote.RemoteRoute
import java.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowPausedLooper

/**
 * The app's navigation and gates (a port of the iOS AppModel tests): the first screen, sign-in, the
 * first run, pairing, the remote's TV menu, the access gate, the layers over the remote, sign-out and
 * account deletion. The work runs on the main looper; each step runs what it posted with [idle], and
 * [idleUntil] also waits for the stub backend's answers.
 */
@RunWith(RobolectricTestRunner::class)
class AppNavigationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val samsung = TVDevice(tvProtocol = TVProtocol.SamsungTizen, name = "Living room", host = "192.168.1.20")
    private val lg = TVDevice(tvProtocol = TVProtocol.LgWebOs, name = "Bedroom", host = "192.168.1.30")
    private val environments = mutableListOf<AppEnvironment>()
    private val models = mutableListOf<AppModel>()
    private val stubs = mutableListOf<StubBackend>()

    @After
    fun tearDown() {
        models.forEach { it.viewModelScope.cancel() }
        environments.forEach { it.scope.cancel() }
        idle()
        stubs.forEach(StubBackend::close)
    }

    // The first screen

    @Test
    fun aFirstLaunchStartsTheFirstRun() {
        val model = launch()

        assertTrue(model.state.value.isReady)
        assertEquals(AppRoute.Onboarding, model.state.value.screen)
        assertNull(model.state.value.freeTimeRemaining)
    }

    @Test
    fun aSignedOutUserWhoFinishedTheFirstRunSignsIn() {
        val model = launch(onboardingComplete = true)

        assertEquals(AppRoute.SignIn, model.state.value.screen)
        assertNull(model.state.value.freeTimeRemaining)
    }

    @Test
    fun signingInWithTheEmailedCodeOpensTheTvList() {
        val stub = stub()
        val model = launch(backend = stub.client(), onboardingComplete = true)
        val signIn = model.signInModel(AppRoute.SignIn)

        signIn.onEmailChange("person@example.com")
        signIn.submitEmail()
        idleUntil { signIn.state.value.step == SignInViewModel.Step.Code }
        signIn.onCodeChange("123456")
        signIn.submitCode()
        idleUntil { model.state.value.screen != AppRoute.SignIn }

        assertEquals(AppRoute.Setup, model.state.value.screen)
        idleUntil { model.state.value.isAccountReady && model.state.value.freeTimeRemaining != null }
        assertEquals(1, stub.count("POST", "/v1/auth/email/verify"))
    }

    @Test
    fun aReturningUserOpensTheLastTvsRemote() {
        val model = launch(session = storedSession(), onboardingComplete = true, saved = saved(samsung, lg, last = samsung))

        assertEquals(AppRoute.Remote(samsung), model.state.value.screen)
        assertEquals(listOf(samsung, lg), model.state.value.savedTVs)
        assertNotNull(model.state.value.freeTimeRemaining)
        assertTrue(model.state.value.isAccountReady)
    }

    @Test
    fun aReturningUserWithoutATvAddsOne() {
        val model = launch(session = storedSession(), onboardingComplete = true)

        assertEquals(AppRoute.Setup, model.state.value.screen)
        assertFalse(model.state.value.hasLastDevice)
    }

    // The access gate

    @Test
    fun anAccountWhoseFreeWindowEndedSeesTheHardPaywall() {
        val ended = testUser(freeWindowLeft = Duration.ofHours(-1))
        val model = launch(session = storedSession(ended), onboardingComplete = true, saved = saved(samsung, last = samsung))

        assertEquals(AppRoute.Paywall, model.state.value.screen)
        assertEquals(AppRoute.Remote(samsung), model.state.value.route)
        assertEquals(LockReason.FreeWindowEnded, model.state.value.lockReason)
        assertEquals(listOf("paywall_shown"), queuedNames())
        model.openSettings()
        assertFalse(model.state.value.isSettingsPresented)
    }

    // The first run

    @Test
    fun theDemoTvOpensItsRemoteAndBecomesTheLastTv() {
        val tvs = TestTVs()
        val model = launch(session = storedSession(), tvs = tvs)
        assertEquals(AppRoute.Onboarding, model.state.value.screen)

        model.startDemo()
        idle()

        val remote = model.state.value.screen as AppRoute.Remote
        assertEquals(TVProtocol.Demo, remote.device.tvProtocol)
        assertEquals("Demo TV", remote.device.name)
        assertEquals(remote.device.id, savedTVs().lastUsedId)
        assertEquals(listOf("demo_started"), queuedNames())
    }

    @Test
    fun pairingATvOpensItsRemoteAndCompletesTheFirstRun() {
        val progress = InMemoryOnboardingProgressStore()
        val tvs = TestTVs()
        val model = launch(session = storedSession(), tvs = tvs, progress = progress)

        model.chooseTV(samsung)
        idle()
        assertEquals(AppRoute.Pairing(samsung), model.state.value.screen)
        model.pairingModel(samsung).start()
        idle()
        model.pairingSucceeded()
        idle()

        assertEquals(AppRoute.Remote::class, model.state.value.screen::class)
        assertEquals(samsung.id, (model.state.value.screen as AppRoute.Remote).device.id)
        assertEquals(samsung.id, savedTVs().lastUsedId)
        assertTrue(progress.load().isCompleted)
        assertEquals(samsung.id, environments.last().tv.sessions.state.value.device?.id)
        assertTrue("pairing_succeeded" in queuedNames())
        assertTrue("onboarding_completed" in queuedNames())
    }

    @Test
    fun cancellingPairingReturnsToTheTvList() {
        val model = launch(session = storedSession())

        model.chooseTV(samsung)
        idle()
        model.cancelPairing()
        idle()

        assertEquals(AppRoute.Onboarding, model.state.value.screen)
    }

    // The remote

    @Test
    fun theTvMenuSwitchesToAnotherSavedTv() {
        val tvs = TestTVs(saved = saved(samsung, lg, last = samsung))
        val model = launch(session = storedSession(), onboardingComplete = true, tvs = tvs)

        model.selectTV(lg)
        idle()

        assertEquals(AppRoute.Remote(lg), model.state.value.screen)
        assertEquals(lg.id, savedTVs().lastUsedId)
    }

    @Test
    fun addingATvFromTheRemoteCanBeCancelled() {
        val model = launch(session = storedSession(), onboardingComplete = true, saved = saved(samsung, last = samsung))

        model.addTV()
        assertEquals(AppRoute.Setup, model.state.value.screen)
        assertTrue(model.state.value.hasLastDevice)
        model.cancelSetup()

        assertEquals(AppRoute.Remote(samsung), model.state.value.screen)
    }

    @Test
    fun settingsTheLicensesAndTheClosablePaywallOpenOverTheRemote() {
        val model = launch(session = storedSession(), onboardingComplete = true, saved = saved(samsung, last = samsung))

        model.openSettings()
        model.openLicenses()
        assertTrue(model.state.value.isLicensesPresented)
        model.closeLicenses()
        model.openPaywall(PaywallShowReason.Settings)
        assertTrue(model.state.value.isSettingsPresented)
        assertTrue(model.state.value.isPaywallPresented)
        model.closePaywall()
        assertTrue(model.state.value.isSettingsPresented)
        model.closeSettings()

        assertFalse(model.state.value.isSettingsPresented)
        assertEquals(AppRoute.Remote(samsung), model.state.value.screen)
        assertEquals(listOf("paywall_shown"), queuedNames())
    }

    // Troubleshooting

    @Test
    fun helpFromTheTvListCanOpenAddressEntry() {
        val model = launch(session = storedSession())

        model.requestHelp(DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.TvNotFound))
        val request = model.state.value.troubleshooting
        assertEquals(TroubleshootingContext.EntryPoint.Discovery, request?.context?.entryPoint)
        assertNull(request?.device)
        model.closeTroubleshooting(TroubleshootingHandOff.EnterIpAddress)

        assertNull(model.state.value.troubleshooting)
        assertTrue(model.discoveryListModel(AppRoute.Onboarding).isManualEntryPresented.value)
    }

    /** A TV that is on but does not respond (#48). The list knows it, so the center does too. */
    @Test
    fun helpForATvThatDoesNotRespondIsAboutThatTv() {
        // Another TV answers, the one the help is about does not.
        val model = launch(session = storedSession(), tvs = TestTVs(discovery = StaticTVDiscovery(listOf(lg))))

        model.requestHelp(DiscoveryHelpRequest(DiscoveryHelpRequest.Reason.TvNotResponding, samsung.tvProtocol, samsung))
        val request = checkNotNull(model.state.value.troubleshooting)
        val context = TroubleshootingContext(TroubleshootingContext.EntryPoint.Discovery, TVProtocol.SamsungTizen, TVError.Unreachable)
        assertEquals(context, request.context)
        assertEquals(samsung, request.device)
        val center = model.troubleshootingModel(request).model
        val restart = TroubleshootingTopic.RestartTv(TVBrandFamily.Samsung)
        center.testAgain(restart)
        idle()

        assertEquals(TroubleshootingTestStatus.Failed(TVError.Unreachable), center.item(restart)?.status)
        // The TV is known now, but the list pairs the TVs picked from it: still no "Pair again".
        assertNull(center.item(TroubleshootingTopic.PairAgain))
    }

    @Test
    fun theRemotesTroubleshootingCanPairTheTvAgain() {
        val model = launch(session = storedSession(), onboardingComplete = true, saved = saved(samsung, last = samsung))

        model.remoteModel(samsung).onRoute?.invoke(RemoteRoute.Troubleshooting(TVProtocol.SamsungTizen, TVError.Unreachable))
        val request = model.state.value.troubleshooting
        assertEquals(TroubleshootingContext.EntryPoint.Remote, request?.context?.entryPoint)
        assertEquals(TVError.Unreachable, request?.context?.issue)
        assertEquals(samsung.id, request?.device?.id)
        model.closeTroubleshooting(TroubleshootingHandOff.PairAgain(samsung))
        idle()

        assertNull(model.state.value.troubleshooting)
        assertEquals(AppRoute.Pairing(samsung), model.state.value.screen)
    }

    // Sign-out and the minimum version

    @Test
    fun signingOutReturnsToSignInAndKeepsTheTvs() {
        val tvs = TestTVs(saved = saved(samsung, last = samsung))
        val model = launch(session = storedSession(), onboardingComplete = true, tvs = tvs)
        model.openSettings()

        model.settingsModel().confirmSignOut()
        idle()

        assertEquals(AppRoute.SignIn, model.state.value.screen)
        assertFalse(model.state.value.isSettingsPresented)
        assertNull(model.state.value.freeTimeRemaining)
        assertEquals(listOf(samsung), savedTVs().devices)
    }

    @Test
    fun deletingTheAccountWipesThePhoneAndStartsOver() {
        val stub = stub()
        val progress = InMemoryOnboardingProgressStore(OnboardingProgress(hasSeenWelcome = true, isCompleted = true))
        val tvs = TestTVs(saved = saved(samsung, last = samsung))
        val model = launch(backend = stub.client(tokenStore = InMemoryTokenStore(storedSession())), tvs = tvs, progress = progress)
        assertEquals(AppRoute.Remote(samsung), model.state.value.screen)
        model.openSettings()

        model.settingsModel().requestAccountDeletion()
        model.settingsModel().confirmAccountDeletion()
        idleUntil { model.state.value.screen == AppRoute.Onboarding }

        assertEquals(1, stub.count("DELETE", "/v1/me"))
        assertFalse(model.state.value.isSettingsPresented)
        assertFalse(model.state.value.hasLastDevice)
        assertTrue(savedTVs().devices.isEmpty())
        assertEquals(1, tvs.secretRemovals)
        assertEquals(OnboardingProgress(), progress.load())
    }

    @Test
    fun aBuildThatBecomesTooOldClosesWhatWasOpenAndLetsTheTvGo() {
        val model = launch(session = storedSession(), onboardingComplete = true, saved = saved(samsung, last = samsung))
        val environment = environments.last()
        model.openSettings()

        environment.scope.launch {
            environment.remoteConfig.refresh { RemoteConfigSnapshot(RemoteConfig(minimumAppVersion = "9.0.0"), etag = null) }
        }
        idle()

        assertTrue(model.state.value.requiresUpdate)
        assertFalse(model.state.value.isSettingsPresented)
        assertEquals(listOf("update_required_shown"), queuedNames())
    }

    private fun launch(
        session: StoredSession? = null,
        backend: BackendClient = offlineBackend(session),
        onboardingComplete: Boolean = false,
        saved: SavedDevices = SavedDevices(),
        tvs: TestTVs = TestTVs(saved = saved),
        progress: InMemoryOnboardingProgressStore = InMemoryOnboardingProgressStore(OnboardingProgress(isCompleted = onboardingComplete)),
    ): AppModel {
        val environment = testEnvironment(
            context,
            backend = backend,
            usageSharing = UsageSharingConsent.Answer.Shared,
            onboardingProgress = progress,
            tvs = tvs,
        ).also(environments::add)
        val model = AppModel(environment).also(models::add)
        idle()
        return model
    }

    private fun saved(vararg devices: TVDevice, last: TVDevice? = null) = SavedDevices(devices.toList(), lastUsedId = last?.id)

    private fun savedTVs(): SavedDevices = environments.last().tv.devices.saved.value

    private fun queuedNames(): List<String> = environments.last().analytics.queuedEvents.map { it.name }

    private fun stub(): StubBackend = StubBackend().also(stubs::add)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Runs the main looper until [condition] holds, waiting for what other threads post to it (HTTP answers). */
    private fun idleUntil(condition: () -> Boolean) {
        val looper: ShadowPausedLooper = Shadow.extract(Looper.getMainLooper())
        val deadline = TimeSource.Monotonic.markNow() + 10.seconds
        while (true) {
            looper.idle()
            if (condition()) return
            check(deadline.hasNotPassedNow()) { "timed out" }
            looper.poll(POLL_MILLISECONDS)
        }
    }

    private companion object {
        const val POLL_MILLISECONDS = 20L
    }
}
