package app.telemote.approot

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.telemote.core.ConnectionState
import app.telemote.core.SavedDevices
import app.telemote.core.SessionManager
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.core.android.BootTimeSource
import app.telemote.core.testing.ConnectStep
import app.telemote.core.testing.FakeKillSwitches
import app.telemote.core.testing.FakePresence
import app.telemote.core.testing.FakeTVController
import app.telemote.discovery.AnnouncementPresence
import app.telemote.features.onboarding.InMemoryOnboardingProgressStore
import app.telemote.features.onboarding.OnboardingProgress
import app.telemote.features.onboarding.discovery.StaticTVDiscovery
import app.telemote.features.onboarding.discovery.UnresponsiveTV
import app.telemote.features.remote.RemotePanel
import app.telemote.protocols.demotv.DemoTvController
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock

/**
 * A TV that is on but does not respond (#48): who hears its announcements in the running app, and what
 * the TV list and the remote make of them, with the real session manager and view models over a fake TV.
 * The twin of the iOS `UnresponsiveTVTests`.
 */
@RunWith(RobolectricTestRunner::class)
class UnresponsiveTVTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val samsung = TVDevice(tvProtocol = TVProtocol.SamsungTizen, name = "Living room", host = "192.168.1.20")
    private val environments = mutableListOf<AppEnvironment>()
    private val models = mutableListOf<AppModel>()

    @After
    fun tearDown() {
        models.forEach { it.viewModelScope.cancel() }
        environments.forEach { it.scope.cancel() }
    }

    // The running app

    @Test
    fun theRunningAppHearsTheTvsThatDoNotAnswer() = runTest {
        // Internal to :core, and nothing on this machine announces itself: so its type has to do.
        val presence = SessionManager::class.java.getDeclaredField("presence").apply { isAccessible = true }

        assertTrue(presence.get(liveSessions(backgroundScope)) is AnnouncementPresence)
    }

    /** The phone slept in a pocket for an hour, where no timer ran: the connection from before is dead. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun theRunningAppStartsOverAfterALongSleep() = runTest {
        val sessions = liveSessions(backgroundScope)
        sessions.connect(DemoTvController.makeDevice("Demo TV"))
        val connections = connections(sessions)
        assertEquals(listOf(ConnectionState.Connected), connections)

        sessions.enterBackground()
        ShadowSystemClock.simulateDeepSleep(Duration.ofHours(1))
        sessions.enterForeground()

        assertTrue(ConnectionState.Disconnected in connections)
    }

    // The TV list

    /** It is the only TV on the network: the list says to restart it, and its help is about this TV. */
    @Test
    fun theTvListAndItsHelpSayToRestartTheTv() {
        val tv = UnresponsiveTV("uuid:tv-1", TVProtocol.SamsungTizen, host = "192.168.1.20")
        val model = show(TestTVs(discovery = StaticTVDiscovery(emptyList(), unresponsiveTVs = listOf(tv))))
        compose.onNodeWithTag("discovery.list.restartSteps").assertIsDisplayed()

        compose.onNodeWithTag("discovery.list.help").performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals(tv.device, model.state.value.troubleshooting?.device)
        compose.onNodeWithTag("troubleshooting.testAgain.restartTV").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("troubleshooting.item.pairAgain").assertDoesNotExist()
    }

    // The remote

    /**
     * The session tries to connect for about ten seconds, the TV announces itself all the while, and the
     * remote says to restart it. Once the user did, "Test again" connects the remote.
     */
    @Test
    fun theRemoteSaysToRestartATvThatAnnouncesItself() {
        val tv = FakeTVController(samsung, otherwise = ConnectStep.Fail(TVError.Unreachable))
        val model = show(saved(tv, FakePresence(isAnnouncing = true)))
        settleUntil { panel(model) == RemotePanel.Unreachable }
        assertEquals(ConnectionState.Failed(TVError.Unreachable), connection())

        compose.onNodeWithTag("remote.panel.help").performScrollTo().performClick()
        compose.waitForIdle()
        tv.script(listOf(ConnectStep.Succeed))
        compose.onNodeWithTag("troubleshooting.testAgain.restartTV").performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("troubleshooting.resolved").performScrollTo().assertIsDisplayed()
        assertEquals(ConnectionState.Connected, connection())
        compose.onNodeWithTag("troubleshooting.done").performClick()
        compose.waitForIdle()
        assertEquals(AppRoute.Remote(samsung), model.state.value.screen)
        compose.onNodeWithTag("remote.panel").assertDoesNotExist()
    }

    /** Without announcements the same TV looks off. The phone cannot turn it on: its MAC address is not known. */
    @Test
    fun theRemoteCallsASilentTvOff() {
        val tv = FakeTVController(samsung, otherwise = ConnectStep.Fail(TVError.Unreachable))
        val model = show(saved(tv, FakePresence(isAnnouncing = false)))

        settleUntil { panel(model) is RemotePanel.Asleep }

        assertEquals(RemotePanel.Asleep(canWake = false), panel(model))
        assertEquals(ConnectionState.Asleep, connection())
    }

    /** The session manager of the running app, on the test's clock except for the time the phone sleeps. */
    private fun liveSessions(scope: CoroutineScope): SessionManager =
        TVServices.live(context, scope, FakeKillSwitches(), clientName = "Telemote").sessions

    /** Every connection state of [sessions] from now on, the one of now first. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.connections(sessions: SessionManager): List<ConnectionState> {
        val connections = mutableListOf<ConnectionState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { sessions.state.collect { connections += it.connection } }
        return connections
    }

    /** [tv] as the only saved TV, with the phone's clock, which follows the main looper's. */
    private fun saved(tv: FakeTVController, presence: FakePresence): TestTVs = TestTVs(
        saved = SavedDevices(listOf(tv.device), lastUsedId = tv.device.id),
        presence = presence,
        timeSource = BootTimeSource,
    ).also { it.fakes.register(tv) }

    /** Shows the app of a signed-in user who finished the first run and has [tvs]. */
    private fun show(tvs: TestTVs): AppModel {
        val environment = testEnvironment(
            context,
            backend = offlineBackend(storedSession()),
            onboardingProgress = InMemoryOnboardingProgressStore(OnboardingProgress(isCompleted = true)),
            tvs = tvs,
        ).also(environments::add)
        val model = AppModel(environment).also(models::add)
        compose.setContent { AppRoot(model, environment) }
        settleUntil { model.state.value.isReady && model.state.value.isAccountReady }
        return model
    }

    private fun panel(model: AppModel): RemotePanel? = model.remoteModel(samsung).state.value.panel

    private fun connection(): ConnectionState = environments.last().tv.sessions.state.value.connection

    /** Moves the time on in small steps until [condition] holds: the session's pauses between its attempts. */
    private fun settleUntil(condition: () -> Boolean) {
        repeat(MAXIMUM_STEPS) {
            compose.waitForIdle()
            if (condition()) return
            shadowOf(Looper.getMainLooper()).idleFor(STEP)
        }
        error("It never got there")
    }

    private companion object {
        /** 30 seconds in all; the session needs about ten. */
        const val MAXIMUM_STEPS = 120
        val STEP: Duration = Duration.ofMillis(250)
    }
}
