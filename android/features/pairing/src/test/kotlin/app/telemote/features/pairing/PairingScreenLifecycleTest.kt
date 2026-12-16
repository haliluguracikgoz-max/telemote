package app.telemote.features.pairing

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import app.telemote.core.PairingPrompt
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.core.testing.FakeTVController
import app.telemote.core.testing.Suspension
import app.telemote.designsystem.RecordingHaptics
import app.telemote.designsystem.TelemoteTheme
import app.telemote.features.pairing.troubleshooting.TroubleshootingTestResult
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic
import app.telemote.l10n.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Back and the app's return to the foreground, which need a real activity. */
@RunWith(RobolectricTestRunner::class)
class PairingScreenLifecycleTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun string(id: Int): String = context.getString(id)

    private fun show(
        controller: FakeTVController,
        test: suspend (TroubleshootingTopic) -> TroubleshootingTestResult = { TroubleshootingTestResult.Failed() },
        onClose: () -> Unit = {},
    ): PairingViewModel {
        val model = PairingViewModel(controller, credentials = null, timing = null, scope = scope)
        compose.setContent {
            TelemoteTheme(haptics = RecordingHaptics()) {
                PairingScreen(
                    model = model,
                    troubleshootingTest = test,
                    openSettings = {},
                    onPaired = {},
                    onClose = onClose,
                )
            }
        }
        compose.waitForIdle()
        return model
    }

    private fun leaveAndReturn() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    private fun pressBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    @Test
    fun rokuLimitedModeIsTestedAgainWhenTheAppReturnsFromTheTv() {
        val controller = pairingController(fixtureDevice(TVProtocol.RokuEcp)) { attempt, _ ->
            if (attempt == 1) throw TVError.LimitedMode
        }
        val model = show(controller)
        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_failure_limited_mode_title))

        leaveAndReturn()
        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_success_title))
        assertEquals(2, model.attemptCount)
    }

    @Test
    fun otherFailuresWaitForTheUserWhenTheAppReturns() {
        val controller = pairingController(fixtureDevice(TVProtocol.SamsungTizen)) { _, _ -> throw TVError.PairingRejected }
        val model = show(controller)
        leaveAndReturn()
        assertEquals(1, model.attemptCount)
        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_failure_rejected_title))
    }

    @Test
    fun theOpenTroubleshootingCenterRunsItsOwnCheckOnReturn() {
        val controller = pairingController(fixtureDevice(TVProtocol.RokuEcp)) { _, _ -> throw TVError.LimitedMode }
        val checks = Recorder<TroubleshootingTopic>()
        val model = show(controller, test = { topic ->
            checks.append(topic)
            TroubleshootingTestResult.Failed(TVError.LimitedMode)
        })
        compose.onNodeWithTag("pairing.action.troubleshoot").performClick()
        compose.waitForIdle()

        leaveAndReturn()
        assertEquals(listOf<TroubleshootingTopic>(TroubleshootingTopic.TvSettings(TVBrandFamily.Roku)), checks.values)
        assertEquals(1, model.attemptCount)
    }

    @Test
    fun backCancelsTheAttemptAndLeaves() {
        val neverAnswers = Suspension()
        val controller = pairingController(fixtureDevice(TVProtocol.LgWebOs)) { _, pairing ->
            pairing.show(PairingPrompt.AcceptOnTV)
            neverAnswers.await()
        }
        var closed = 0
        val model = show(controller, onClose = { closed++ })
        pressBack()
        assertEquals(1, closed)
        assertEquals(PairingPhase.Cancelled, model.phase)
    }

    @Test
    fun backClosesTheTroubleshootingCenterFirst() {
        val controller = pairingController(fixtureDevice(TVProtocol.LgWebOs)) { _, _ -> throw TVError.Unreachable }
        var closed = 0
        show(controller, onClose = { closed++ })
        compose.onNodeWithTag("pairing.action.troubleshoot").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(string(R.string.troubleshooting_title)).assertExists()

        pressBack()
        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_failure_unreachable_title))
        assertEquals(0, closed)
        pressBack()
        assertEquals(1, closed)
    }
}
