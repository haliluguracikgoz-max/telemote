package app.telemote.features.pairing

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.telemote.core.CodeFormat
import app.telemote.core.PairingPrompt
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.core.testing.FakeTVController
import app.telemote.core.testing.Suspension
import app.telemote.designsystem.HapticPattern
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PairingScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val haptics = RecordingHaptics()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun string(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun plural(id: Int, count: Int): String = context.resources.getQuantityString(id, count, count)

    private fun show(
        controller: FakeTVController,
        test: suspend (TroubleshootingTopic) -> TroubleshootingTestResult = { TroubleshootingTestResult.Passed },
        onPaired: () -> Unit = {},
        onClose: () -> Unit = {},
    ): PairingViewModel {
        val model = PairingViewModel(controller, credentials = null, timing = null, scope = scope)
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                PairingScreen(
                    model = model,
                    troubleshootingTest = test,
                    openSettings = {},
                    onPaired = onPaired,
                    onClose = onClose,
                )
            }
        }
        compose.waitForIdle()
        return model
    }

    @Test
    fun samsungAsksToAllowOnTheTvWithACountdownThenOpensTheRemote() {
        val tvAnswer = Suspension()
        val controller = pairingController(fixtureDevice(TVProtocol.SamsungTizen)) { _, pairing ->
            pairing.show(PairingPrompt.AcceptOnTV)
            tvAnswer.await()
            pairing.finish()
        }
        var paired = 0
        show(controller, onPaired = { paired++ })

        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_accept_allow_title))
        compose.onNodeWithTag("pairing.message").assertTextEquals(string(R.string.pairing_accept_allow_body))
        compose.onNodeWithTag("pairing.countdown")
            .assertContentDescriptionEquals(string(R.string.pairing_accept_countdown_label))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, plural(R.plurals.pairing_accept_seconds_left, 30)))
        compose.onNodeWithTag("pairing.close").assertContentDescriptionEquals(string(R.string.pairing_action_cancel))

        tvAnswer.resume()
        compose.waitForIdle()
        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_success_title))
        compose.onNodeWithTag("pairing.message").assertTextEquals(string(R.string.pairing_success_body, "Living Room TV"))
        compose.onNodeWithTag("pairing.close").assertDoesNotExist()
        assertEquals(0, paired)

        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(1, paired)
        assertEquals(listOf(HapticPattern.Success), haptics.played)
    }

    @Test
    fun theCodeIsNormalizedAsItIsTypedAndSentWhenComplete() {
        val received = Recorder<String>()
        val controller = pairingController(fixtureDevice(TVProtocol.AndroidTvRemote)) { _, pairing ->
            pairing.show(PairingPrompt.EnterCode(CodeFormat.SIX_HEX))
            received.append(pairing.requestCode(CodeFormat.SIX_HEX, 1))
            pairing.finish()
        }
        show(controller)

        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_code_title))
        compose.onNodeWithTag("pairing.code.remaining").assertTextEquals(plural(R.plurals.pairing_code_remaining, 6))
        compose.onNodeWithTag("pairing.code.field").performTextInput("a1b2c")
        compose.onNodeWithTag("pairing.code.remaining").assertTextEquals(plural(R.plurals.pairing_code_remaining, 1))

        compose.onNodeWithTag("pairing.code.field").performTextInput("g")
        compose.onNodeWithTag("pairing.code.hint").assertTextEquals(string(R.string.pairing_code_invalid_hex))
        assertEquals(listOf(HapticPattern.Warning), haptics.played)

        compose.onNodeWithTag("pairing.code.field").performTextInput("٣")
        compose.waitForIdle()
        assertEquals(listOf("A1B2C3"), received.values)
        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_success_title))
    }

    @Test
    fun aWrongCodeAsksAgainWithAWarning() {
        val checked = Suspension()
        val controller = pairingController(fixtureDevice(TVProtocol.AndroidTvRemote)) { _, pairing ->
            pairing.requestCode(CodeFormat.SIX_HEX, 1)
            checked.await()
            pairing.requestCode(CodeFormat.SIX_HEX, 2)
            pairing.finish()
        }
        show(controller)
        compose.onNodeWithTag("pairing.code.field").performTextInput("111111")
        compose.waitForIdle()
        compose.onNodeWithTag("pairing.code.checking").assertTextEquals(string(R.string.pairing_code_checking))
        compose.onNodeWithTag("pairing.code.field").assertDoesNotExist()

        checked.resume()
        compose.waitForIdle()
        compose.onNodeWithTag("pairing.code.wrong").assertExists()
        compose.onNodeWithText(string(R.string.pairing_code_wrong)).assertExists()
        compose.onNodeWithTag("pairing.code.remaining").assertTextEquals(plural(R.plurals.pairing_code_remaining, 6))
        assertEquals(listOf(HapticPattern.Warning), haptics.played)
    }

    @Test
    fun anUnreachableTvOffersRetryAndHelpAndTheCenterRetriesWhenACheckPasses() {
        val controller = pairingController(fixtureDevice(TVProtocol.LgWebOs)) { attempt, _ ->
            if (attempt == 1) throw TVError.Unreachable
        }
        val checks = Recorder<TroubleshootingTopic>()
        val model = show(controller, test = { topic ->
            checks.append(topic)
            TroubleshootingTestResult.Passed
        })

        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_failure_unreachable_title))
        compose.onNodeWithTag("pairing.message").assertTextEquals(string(R.string.pairing_failure_unreachable_body))
        compose.onNodeWithTag("pairing.action.tryAgain").assertTextEquals(string(R.string.pairing_action_try_again))
        compose.onNodeWithTag("pairing.action.troubleshoot").assertTextEquals(string(R.string.pairing_action_get_help))
        compose.onNodeWithTag("pairing.close").assertContentDescriptionEquals(string(R.string.pairing_action_close))
        assertEquals(listOf(HapticPattern.Error), haptics.played)

        compose.onNodeWithTag("pairing.action.troubleshoot").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(string(R.string.troubleshooting_title)).assertExists()
        compose.onNodeWithTag("pairing.title").assertDoesNotExist()
        compose.onNodeWithTag("troubleshooting.testAgain.restartTV").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("troubleshooting.resolved").assertExists()
        assertEquals(listOf<TroubleshootingTopic>(TroubleshootingTopic.RestartTv(TVBrandFamily.Lg)), checks.values)

        compose.onNodeWithTag("troubleshooting.done").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_success_title))
        assertEquals(2, model.attemptCount)
    }

    @Test
    fun rokuLimitedModeShowsTheRokuStepsAndTestsAgain() {
        val controller = pairingController(fixtureDevice(TVProtocol.RokuEcp)) { attempt, _ ->
            if (attempt == 1) throw TVError.LimitedMode
        }
        show(controller)

        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_failure_limited_mode_title))
        compose.onNodeWithTag("troubleshooting.rokuGuide").assertExists()
        compose.onNodeWithTag("pairing.action.tryAgain").assertTextEquals(string(R.string.pairing_action_test_again))
        assertEquals(listOf(HapticPattern.Warning), haptics.played)

        compose.onNodeWithTag("pairing.action.tryAgain").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_success_title))
    }

    @Test
    fun samsungReadsAnUnauthorizedTvAsADeclinedRequestWithTheDeviceList() {
        val controller = pairingController(fixtureDevice(TVProtocol.SamsungTizen)) { _, _ -> throw TVError.Unauthorized }
        show(controller)
        compose.onNodeWithTag("pairing.title").assertTextEquals(string(R.string.pairing_failure_rejected_title))
        compose.onNodeWithTag("pairing.message").assertTextEquals(string(R.string.pairing_failure_rejected_body_device_list))
        compose.onNodeWithTag("pairing.action.pairAgain").assertTextEquals(string(R.string.pairing_action_pair_again))
        compose.onNodeWithTag("pairing.action.close").assertExists()
    }

    @Test
    fun cancelStopsTheAttemptAndLeaves() {
        val neverAnswers = Suspension()
        val controller = pairingController(fixtureDevice(TVProtocol.LgWebOs)) { _, pairing ->
            pairing.show(PairingPrompt.AcceptOnTV)
            neverAnswers.await()
        }
        var closed = 0
        val model = show(controller, onClose = { closed++ })
        compose.onNodeWithTag("pairing.close").performClick()
        compose.waitForIdle()
        assertEquals(1, closed)
        assertEquals(PairingPhase.Cancelled, model.phase)
        assertEquals(1, controller.disconnects.value)
        assertTrue(haptics.played.contains(HapticPattern.KeyPress))
    }
}
