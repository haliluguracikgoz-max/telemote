package app.telemote.features.auth

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import app.telemote.backend.BackendError
import app.telemote.backend.SignOutReason
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.RecordingHaptics
import app.telemote.l10n.R
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The sign-in screens in English: the email step, the code step, their issues and the resend countdown. */
@RunWith(RobolectricTestRunner::class)
class SignInScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val haptics = RecordingHaptics()
    private val store = ViewModelStore()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val clock = TestClock()
    private val auth = FakeAuthService()

    @After
    fun tearDown() {
        store.clear()
        scope.cancel()
    }

    private fun show(session: SessionModel = SessionModel(auth, scope)): SessionModel {
        val model = store.make(SignInViewModel::class) { SignInViewModel(session, locale = { "en" }, clock = clock) }
        compose.showScreen(haptics) { SignInScreen(model) }
        return session
    }

    private fun showCodeStep(): SessionModel {
        val session = show()
        compose.onNodeWithTag("auth.email.field").performTextInput("user@example.com")
        compose.onNodeWithTag("auth.email.send").performClick()
        compose.waitForIdle()
        return session
    }

    @Test
    fun theEmailStepAsksForAnAddress() {
        show()

        compose.onNodeWithTag("auth.email.title").assertTextEquals(string(R.string.auth_email_title))
        compose.onNodeWithText(string(R.string.auth_email_subtitle)).assertExists()
        compose.onNodeWithText(string(R.string.auth_email_privacy_note)).assertExists()
        compose.onNodeWithTag("auth.email.notice").assertDoesNotExist()
        compose.onNodeWithTag("auth.email.send").assertIsNotEnabled()

        compose.onNodeWithTag("auth.email.field").performTextInput("user@example.com")
        compose.onNodeWithTag("auth.email.send").assertIsEnabled()
    }

    @Test
    fun anInvalidAddressIsExplainedWithTheErrorHaptic() {
        show()
        compose.onNodeWithTag("auth.email.field").performTextInput("user@example")

        compose.onNodeWithTag("auth.email.send").performClick()

        compose.onNodeWithTag("auth.email.issue").assertTextEquals(string(R.string.auth_issue_invalid_email))
        assertEquals(HapticPattern.Error, haptics.played.last())
        assertTrue(auth.starts.isEmpty())

        compose.onNodeWithTag("auth.email.field").performTextInput(".com")
        compose.onNodeWithTag("auth.email.issue").assertDoesNotExist()
    }

    @Test
    fun aSentCodeOpensTheCodeStep() {
        showCodeStep()

        assertEquals(listOf(StartCall("user@example.com", "en")), auth.starts)
        compose.onNodeWithTag("auth.code.title").assertTextEquals(string(R.string.auth_code_title))
        val subtitle = testContext.resources.getQuantityString(R.plurals.auth_code_subtitle, 6, 6)
        compose.onNodeWithTag("auth.code.sentTo").assertTextEquals(subtitle, "user@example.com")
        compose.onNodeWithTag("auth.code.box.5").assertExists()
        compose.onNodeWithTag("auth.code.box.6").assertDoesNotExist()
        compose.onNodeWithTag("auth.code.submit").assertIsNotEnabled()
    }

    @Test
    fun aCompleteCodeSignsIn() {
        val session = showCodeStep()

        compose.onNodeWithTag("auth.code.field").performTextInput("123456")
        compose.waitForIdle()

        assertEquals(listOf(VerifyCall("user@example.com", "123456")), auth.verifies)
        assertTrue(session.isSignedIn)
    }

    @Test
    fun theFieldKeepsOnlyTheCodesDigits() {
        showCodeStep()
        val hold = auth.hold(AuthCall.Verify)

        compose.onNodeWithTag("auth.code.field").performTextInput("1a2 3")
        compose.waitForIdle()
        assertEquals("123", compose.onNodeWithTag("auth.code.field").editableText)

        compose.onNodeWithTag("auth.code.field").performTextInput("45678")
        compose.waitForIdle()
        assertEquals("123456", compose.onNodeWithTag("auth.code.field").editableText)
        assertEquals(listOf(VerifyCall("user@example.com", "123456")), auth.verifies)
        compose.onNodeWithTag("auth.code.submit").assertIsNotEnabled()
        hold.complete(Unit)
    }

    @Test
    fun aWrongCodeIsClearedAndExplained() {
        auth.update { it.copy(verify = failure(BackendError.InvalidCode(attemptsRemaining = 2))) }
        val session = showCodeStep()

        compose.onNodeWithTag("auth.code.field").performTextInput("123456")
        compose.waitForIdle()

        val message = testContext.resources.getQuantityString(R.plurals.auth_issue_invalid_code_attempts, 2, 2)
        compose.onNodeWithTag("auth.code.issue").assertTextEquals(message)
        assertEquals("", compose.onNodeWithTag("auth.code.field").editableText)
        assertEquals(HapticPattern.Error, haptics.played.last())
        assertTrue(!session.isSignedIn)
    }

    @Test
    fun resendCountsDownThenSendsANewCode() {
        showCodeStep()
        val resend = compose.onNodeWithTag("auth.code.resend")
        fun countdown(seconds: Int) = string(R.string.auth_code_resend_countdown, AuthTime.countdown(seconds, Locale.ENGLISH))

        resend.assertTextEquals(countdown(60)).assertIsNotEnabled()
        clock.advance(59)
        compose.mainClock.advanceTimeBy(59_000)
        resend.assertTextEquals(countdown(1)).assertIsNotEnabled()
        clock.advance(1)
        compose.mainClock.advanceTimeBy(1_000)
        resend.assertTextEquals(string(R.string.auth_code_resend)).assertIsEnabled()

        resend.performClick()
        compose.waitForIdle()

        assertEquals(2, auth.starts.size)
        compose.onNodeWithTag("auth.code.resent").assertTextEquals(string(R.string.auth_code_resent))
        resend.assertTextEquals(countdown(60)).assertIsNotEnabled()
    }

    @Test
    fun theBackArrowReturnsToTheFilledInEmailStep() {
        showCodeStep()

        compose.onNodeWithTag("auth.code.back").performClick()

        compose.onNodeWithTag("auth.email.title").assertExists()
        assertEquals("user@example.com", compose.onNodeWithTag("auth.email.field").editableText)
        assertEquals(HapticPattern.KeyPress, haptics.played.last())
    }

    @Test
    fun systemBackReturnsToTheEmailStep() {
        showCodeStep()

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }

        compose.onNodeWithTag("auth.email.title").assertExists()
        compose.onNodeWithTag("auth.code.title").assertDoesNotExist()
    }

    @Test
    fun anEndedSessionIsExplainedOnTheEmailStep() {
        auth.update { it.copy(storedUser = TestData.user, refresh = failure(BackendError.SessionExpired)) }
        val session = SessionModel(auth, scope)
        runBlocking {
            session.restore()
            session.refreshRestoredSession()
        }
        assertEquals(SignOutReason.SessionExpired, session.signOutReason)

        show(session)

        compose.onNodeWithTag("auth.email.notice").assertExists()
        compose.onNodeWithText(string(R.string.auth_issue_session_expired)).assertExists()
    }

    @Test
    fun waitsAreWrittenOutAndCountdownsUseMinutesAndSeconds() {
        assertEquals("1 minute, 30 seconds", AuthTime.waitText(90, Locale.ENGLISH))
        assertEquals("1 second", AuthTime.waitText(0, Locale.ENGLISH))
        assertEquals("2 hours", AuthTime.waitText(7_199, Locale.ENGLISH))
        assertEquals("1 hour, 2 minutes", AuthTime.waitText(3_690, Locale.ENGLISH))
        assertEquals("0:42", AuthTime.countdown(42, Locale.ENGLISH))
        assertEquals("1:00", AuthTime.countdown(60, Locale.ENGLISH))
    }
}
