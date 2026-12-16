package app.telemote.store

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.telemote.approot.AppEnvironment
import app.telemote.approot.AppModel
import app.telemote.approot.AppRoot
import app.telemote.approot.TestTVs
import app.telemote.approot.offlineBackend
import app.telemote.approot.storedSession
import app.telemote.approot.testEnvironment
import app.telemote.core.DeviceId
import app.telemote.core.PairingPrompt
import app.telemote.core.SavedDevices
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.core.testing.ConnectStep
import app.telemote.core.testing.FakeFactory
import app.telemote.core.testing.FakeTVController
import app.telemote.entitlements.PremiumStatus
import app.telemote.entitlements.PurchaseProviding
import app.telemote.entitlements.StubPurchaseProvider
import app.telemote.features.onboarding.InMemoryOnboardingProgressStore
import app.telemote.features.onboarding.OnboardingProgress
import app.telemote.features.onboarding.discovery.StaticTVDiscovery
import app.telemote.protocols.demotv.DemoTvController
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import app.telemote.l10n.R as L10n

/**
 * The Google Play screenshots (#45): the real app with the Demo TV and stand-in TVs, for each Play
 * listing (store/play/listings), on a phone and on 7-inch and 10-inch tablets, dark, in portrait, in
 * the order of the iOS listing (ios/AppUITests/StoreScreenshotUITests.swift). They are written to
 * store/play/screenshots and run on demand only (app/build.gradle.kts):
 * `& android/gw.ps1 -Tag app :app:testDebugUnitTest '-Ptelemote.storeScreenshots' --tests 'app.telemote.store.*'`.
 * The account subscribes, so no free-window banner and no price show.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StoreScreenshotTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun englishUnitedStates() = captureStoreScreens(StoreLocale.EnglishUnitedStates)

    @Test
    fun englishAustralia() = captureStoreScreens(StoreLocale.EnglishAustralia)

    @Test
    fun englishCanada() = captureStoreScreens(StoreLocale.EnglishCanada)

    @Test
    fun englishUnitedKingdom() = captureStoreScreens(StoreLocale.EnglishUnitedKingdom)

    @Test
    fun french() = captureStoreScreens(StoreLocale.French)

    @Test
    fun frenchCanada() = captureStoreScreens(StoreLocale.FrenchCanada)

    @Test
    fun spanish() = captureStoreScreens(StoreLocale.Spanish)

    @Test
    fun spanishLatinAmerica() = captureStoreScreens(StoreLocale.SpanishLatinAmerica)

    @Test
    fun turkish() = captureStoreScreens(StoreLocale.Turkish)

    @Test
    fun arabic() = captureStoreScreens(StoreLocale.Arabic)

    /** Every store screen in [locale], on each device. */
    private fun captureStoreScreens(locale: StoreLocale) {
        for (device in StoreDevice.entries) {
            RuntimeEnvironment.setQualifiers(device.qualifiers(locale))
            val shots = Shots(locale, device)
            captureRemote(shots)
            captureTvList(shots)
            capturePairingPrompt(shots)
            captureSourceList(shots)
            captureWelcome(shots)
        }
    }

    /**
     * 01: the Demo TV's remote at rest, once its chip says Connected. 04: the same with the number pad
     * open. A tablet shows the number pad on the remote itself, with no key that opens it: its 01 has
     * the pad already, and it gets no 04.
     */
    private fun captureRemote(shots: Shots) = showApp(demoRemote()) {
        awaitConnected()
        shots.keep(StoreScreen.Remote)
        if (exists("remote.key.digit1")) return@showApp
        tap("remote.numberPadToggle")
        await("remote.key.digit1")
        shots.keep(StoreScreen.NumberPad)
    }

    /**
     * 02: the TV list of a signed-in user without a TV once it lists three TVs of different brands,
     * with the Demo TV below them. 07: the troubleshooting center from the list's help link.
     */
    private fun captureTvList(shots: Shots) = showApp(withoutTv(lineup(shots.locale))) {
        settleUntil { count("discovery.list.tv") >= LINEUP_SIZE }
        shots.keep(StoreScreen.TvList)
        tap("discovery.list.help")
        await("troubleshooting.done")
        shots.keep(StoreScreen.Troubleshooting)
    }

    /** 03: the pairing screen while the TV shows its Allow prompt: the user picks a TV that asks to be allowed. */
    private fun capturePairingPrompt(shots: Shots) {
        val tv = askingTv(shots.locale)
        val setup = withoutTv(listOf(tv))
        setup.tvs.fakes.register(
            FakeTVController(
                tv,
                otherwise = ConnectStep.Pair { _, pairing ->
                    pairing.show(PairingPrompt.AcceptOnTV)
                    awaitCancellation()
                },
            ),
        )
        showApp(setup) {
            await("discovery.list.tv")
            tap("discovery.list.tv")
            await("pairing.countdown")
            shots.keep(StoreScreen.Pairing)
        }
    }

    /**
     * 05: the Source list over the Demo TV's remote, opened while the TV shows its home screen. No
     * input is chosen first, so the list marks none.
     */
    private fun captureSourceList(shots: Shots) = showApp(demoRemote()) {
        awaitConnected()
        tap("remote.source")
        await("remote.source.input.tv")
        shots.keep(StoreScreen.Source)
    }

    /** 06: the first run's value screen. */
    private fun captureWelcome(shots: Shots) = showApp(StoreApp(signedIn = false, onboardingComplete = false, tvs = TestTVs())) {
        await("onboarding.welcome.title")
        shots.keep(StoreScreen.Welcome)
    }

    // The app on screen

    /** What the app holds at launch: the account, the first run's progress and the TVs. */
    private class StoreApp(val signedIn: Boolean, val onboardingComplete: Boolean, val tvs: TestTVs)

    /** A returning user on the Demo TV's remote. */
    private fun demoRemote(): StoreApp {
        val demo = DemoTvController.makeDevice(context.getString(L10n.string.demo_device_name))
        return StoreApp(signedIn = true, onboardingComplete = true, tvs = TestTVs(saved = SavedDevices(listOf(demo), demo.id)))
    }

    /** A signed-in user without a TV, whose TV list finds [found]. */
    private fun withoutTv(found: List<TVDevice>) = StoreApp(
        signedIn = true,
        onboardingComplete = true,
        tvs = TestTVs(fakes = FakeFactory(), discovery = StaticTVDiscovery(found)),
    )

    /** Shows the app of [setup] in a new activity, runs [block], then closes everything. */
    private fun showApp(setup: StoreApp, block: () -> Unit) {
        val environment = testEnvironment(
            context,
            backend = offlineBackend(if (setup.signedIn) storedSession() else null),
            onboardingProgress = InMemoryOnboardingProgressStore(OnboardingProgress(isCompleted = setup.onboardingComplete)),
            purchases = SubscribedStore(),
            tvs = setup.tvs,
        )
        val model = AppModel(environment)
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            scenario.onActivity { activity -> activity.setContent { AppRoot(model, environment) } }
            settleUntil { model.state.value.isReady && (!setup.signedIn || model.state.value.isAccountReady) }
            block()
        } finally {
            scenario.close()
            close(model, environment)
        }
    }

    private fun close(model: AppModel, environment: AppEnvironment) {
        model.viewModelScope.cancel()
        environment.scope.cancel()
        shadowOf(Looper.getMainLooper()).idle()
    }

    // Waiting and tapping

    /**
     * Lets the app work until [condition] holds: the main thread's clock moves on in small steps, as
     * the session's and the screens' timers need it to.
     */
    private fun settleUntil(condition: () -> Boolean) {
        repeat(MAXIMUM_STEPS) {
            compose.waitForIdle()
            if (condition()) return
            shadowOf(Looper.getMainLooper()).idleFor(STEP)
        }
        error("The screen never got there")
    }

    private fun await(tag: String) = settleUntil { exists(tag) }

    /** Waits for the remote's status chip to say Connected: the Demo TV connects a moment after the remote appears. */
    private fun awaitConnected() {
        val connected = context.getString(L10n.string.remote_status_connected)
        settleUntil { compose.onAllNodes(hasText(connected), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun count(tag: String): Int = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size

    private fun exists(tag: String): Boolean = count(tag) > 0

    /** Presses the first control tagged [tag], as TalkBack would, wherever it is on the screen. */
    private fun tap(tag: String) {
        compose.onAllNodesWithTag(tag)[0].performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    /** One locale on one device: keeps each screen as its store file. */
    private inner class Shots(val locale: StoreLocale, val device: StoreDevice) {
        fun keep(screen: StoreScreen) {
            compose.waitForIdle()
            val file = StoreScreenshotFiles.file(locale, device, screen)
            checkNotNull(file.parentFile).mkdirs()
            captureScreenRoboImage(file)
            StoreScreenshotFiles.makeOpaque(file)
        }
    }

    private companion object {
        const val LINEUP_SIZE = 3
        const val MAXIMUM_STEPS = 200
        val STEP: Duration = Duration.ofMillis(50)

        /**
         * Three TVs of different brands, named as owners name them in [locale], at addresses reserved
         * for documentation (RFC 5737). Nothing connects to them.
         */
        fun lineup(locale: StoreLocale): List<TVDevice> {
            val names = locale.language
            return listOf(
                standIn("store-lineup-samsung", TVProtocol.SamsungTizen, names.livingRoomTv, "192.0.2.21"),
                standIn("store-lineup-lg", TVProtocol.LgWebOs, names.bedroomTv, "192.0.2.22"),
                standIn("store-lineup-roku", TVProtocol.RokuEcp, names.kitchenTv, "192.0.2.23"),
            )
        }

        /** The TV that asks to be allowed: a Samsung TV, as on iOS. */
        fun askingTv(locale: StoreLocale): TVDevice =
            standIn("store-asking-tv", TVProtocol.SamsungTizen, locale.language.livingRoomTv, "192.0.2.10")

        private fun standIn(id: String, tvProtocol: TVProtocol, name: String, host: String): TVDevice =
            TVDevice(id = DeviceId(id), tvProtocol = tvProtocol, name = name, host = host)
    }
}

/** The store of an account that subscribes (the iOS screenshots' `--stub-subscribed`): no banner and no price show. */
private class SubscribedStore(private val base: PurchaseProviding = StubPurchaseProvider()) : PurchaseProviding by base {
    private val status: PremiumStatus = Instant.now().let { now ->
        PremiumStatus(isActive = true, expiresAt = now.plus(Duration.ofDays(300)), willRenew = true, checkedAt = now)
    }

    override suspend fun logIn(appUserId: String): PremiumStatus = status

    override suspend fun restore(): PremiumStatus = status

    override suspend fun premiumStatus(): PremiumStatus = status

    override fun premiumStatusUpdates(): Flow<PremiumStatus> = flowOf(status)
}
