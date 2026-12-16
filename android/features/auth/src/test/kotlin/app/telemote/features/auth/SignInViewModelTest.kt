package app.telemote.features.auth

import app.cash.turbine.test
import app.telemote.backend.BackendError
import app.telemote.backend.EmailCodeDelivery
import app.telemote.features.auth.SignInViewModel.Step
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignInViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val auth = FakeAuthService()
    private val clock = TestClock()

    private fun TestScope.makeModel(session: SessionModel? = null): SignInViewModel =
        SignInViewModel(session ?: SessionModel(auth, backgroundScope), locale = { "tr" }, clock = clock)

    /** A model on the code step for `user@example.com`. */
    private fun TestScope.modelOnCodeStep(session: SessionModel? = null): SignInViewModel {
        val model = makeModel(session)
        model.onEmailChange("user@example.com")
        model.submitEmail()
        runCurrent()
        return model
    }

    private val SignInViewModel.ui: SignInViewModel.UiState
        get() = state.value

    // Email step

    @Test
    fun anImplausibleAddressIsCaughtWithoutARequest() = runTest {
        val model = makeModel()
        assertFalse(model.ui.canSubmitEmail)
        model.onEmailChange("user@example")
        assertTrue(model.ui.canSubmitEmail)

        model.submitEmail()
        runCurrent()

        assertEquals(AuthIssue.InvalidEmail, model.ui.emailIssue)
        assertEquals(Step.Email, model.ui.step)
        assertTrue(auth.starts.isEmpty())
        model.onEmailChange("user@example.com")
        assertNull(model.ui.emailIssue)
    }

    @Test
    fun aCodeIsRequestedInTheAppLanguageAndTheCodeStepShows() = runTest {
        auth.update { it.copy(start = Result.success(EmailCodeDelivery(resendAfterSeconds = 45, expiresInSeconds = 600))) }
        val model = makeModel()
        model.onEmailChange("  user@example.com \n")

        model.submitEmail()
        runCurrent()

        assertEquals(listOf(StartCall("user@example.com", "tr")), auth.starts)
        assertEquals(Step.Code, model.ui.step)
        assertEquals("user@example.com", model.ui.sentToEmail)
        assertEquals(TestData.start.plusSeconds(45), model.ui.resendAvailableAt)
        assertEquals(45, model.ui.resendCooldown(TestData.start))
    }

    @Test
    fun theEmailStepShowsWhileSending() = runTest {
        val model = makeModel()
        model.onEmailChange("user@example.com")
        val gate = auth.hold(AuthCall.Start)

        model.state.test {
            assertFalse(awaitItem().isSendingCode)
            model.submitEmail()
            val sending = awaitItem()
            assertTrue(sending.isSendingCode)
            assertFalse(sending.canSubmitEmail)
            model.submitEmail()
            runCurrent()
            assertEquals(1, auth.starts.size)
            gate.complete(Unit)
            runCurrent()
            cancelAndIgnoreRemainingEvents()
        }

        assertFalse(model.ui.isSendingCode)
        assertEquals(Step.Code, model.ui.step)
    }

    @Test
    fun requestFailuresShowOnTheEmailStep() = runTest {
        val failures = listOf(
            BackendError.EmailUnavailable to AuthIssue.EmailUnavailable,
            BackendError.RateLimited(retryAfterSeconds = 42) to AuthIssue.RateLimited(retryAfterSeconds = 42),
            BackendError.InvalidEmail to AuthIssue.InvalidEmail,
            BackendError.Offline to AuthIssue.Offline,
            BackendError.Cancelled to null,
        )
        for ((error, issue) in failures) {
            auth.update { it.copy(start = failure(error)) }
            val model = makeModel()
            model.onEmailChange("user@example.com")

            model.submitEmail()
            runCurrent()

            assertEquals("$error", issue, model.ui.emailIssue)
            assertEquals("$error", Step.Email, model.ui.step)
            assertFalse("$error", model.ui.isSendingCode)
        }
    }

    @Test
    fun anExpiredSessionIsExplainedUntilTheUserTypes() = runTest {
        val auth = FakeAuthService.signedIn()
        auth.update { it.copy(refresh = failure(BackendError.SessionExpired)) }
        val session = SessionModel(auth, backgroundScope)
        session.restore()
        session.refreshRestoredSession()

        val model = makeModel(session)

        assertEquals(AuthIssue.SessionExpired, model.ui.notice)
        model.onEmailChange("u")
        assertNull(model.ui.notice)
    }

    // Code step

    @Test
    fun theCodeFieldKeepsOnlyDigits() = runTest {
        val model = modelOnCodeStep()
        model.onCodeChange("Your code: ٤٨٢٩١٣.")
        assertEquals("482913", model.ui.code)
        assertTrue(model.ui.isCodeComplete)
        model.onCodeChange("12a")
        assertEquals("12", model.ui.code)
        assertFalse(model.ui.isCodeComplete)
        assertFalse(model.ui.canSubmitCode)
    }

    @Test
    fun aCompleteCodeSignsTheSessionIn() = runTest {
        val session = SessionModel(auth, backgroundScope)
        val model = modelOnCodeStep(session)
        model.onCodeChange("123456")
        val gate = auth.hold(AuthCall.Verify)

        model.submitCode()
        runCurrent()

        assertTrue(model.ui.isVerifying)
        assertFalse(model.ui.canSubmitCode)
        assertFalse(model.ui.canResendCode(clock.now.plusSeconds(600)))
        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf(VerifyCall("user@example.com", "123456")), auth.verifies)
        assertEquals(SessionModel.State.SignedIn(TestData.user), session.state.value)
        assertFalse(model.ui.isVerifying)
    }

    @Test
    fun anIncompleteCodeIsNotSent() = runTest {
        val model = modelOnCodeStep()
        model.onCodeChange("123")
        model.submitCode()
        runCurrent()
        assertTrue(auth.verifies.isEmpty())
    }

    @Test
    fun aRejectedCodeIsClearedAndExplained() = runTest {
        val failures = listOf(
            BackendError.InvalidCode(attemptsRemaining = 3) to AuthIssue.InvalidCode(attemptsRemaining = 3),
            BackendError.CodeExpired to AuthIssue.CodeExpired,
            BackendError.TooManyAttempts to AuthIssue.TooManyAttempts,
        )
        for ((error, issue) in failures) {
            auth.update { it.copy(verify = failure(error)) }
            val session = SessionModel(auth, backgroundScope)
            val model = modelOnCodeStep(session)
            model.onCodeChange("000000")

            model.submitCode()
            runCurrent()

            assertEquals("$error", issue, model.ui.codeIssue)
            assertEquals("$error", "", model.ui.code)
            assertFalse("$error", session.isSignedIn)
            model.onCodeChange("1")
            assertNull("$error", model.ui.codeIssue)
        }
    }

    @Test
    fun anOfflineVerificationKeepsTheCodeForARetry() = runTest {
        auth.update { it.copy(verify = failure(BackendError.Offline)) }
        val model = modelOnCodeStep()
        model.onCodeChange("123456")

        model.submitCode()
        runCurrent()

        assertEquals(AuthIssue.Offline, model.ui.codeIssue)
        assertEquals("123456", model.ui.code)
        assertTrue(model.ui.canSubmitCode)
    }

    @Test
    fun aFailureAfterGoingBackIsNotShownOnTheEmailStep() = runTest {
        auth.update { it.copy(verify = failure(BackendError.CodeExpired)) }
        val model = modelOnCodeStep()
        model.onCodeChange("123456")
        val gate = auth.hold(AuthCall.Verify)
        model.submitCode()
        runCurrent()

        model.changeEmail()
        gate.complete(Unit)
        runCurrent()

        assertEquals(Step.Email, model.ui.step)
        assertNull(model.ui.codeIssue)
        assertFalse(model.ui.isVerifying)
    }

    // Resend and going back

    @Test
    fun aNewCodeWaitsForTheCooldown() = runTest {
        val model = modelOnCodeStep()
        assertEquals(60, model.ui.resendCooldown(clock.now))
        assertFalse(model.ui.canResendCode(clock.now))
        model.resendCode()
        runCurrent()
        assertEquals(1, auth.starts.size)

        clock.advance(60)
        assertTrue(model.ui.canResendCode(clock.now))
        model.onCodeChange("12")
        model.resendCode()
        runCurrent()

        assertEquals(2, auth.starts.size)
        assertTrue(model.ui.didResendCode)
        assertEquals("", model.ui.code)
        assertEquals(clock.now.plusSeconds(60), model.ui.resendAvailableAt)
        model.onCodeChange("4")
        assertFalse(model.ui.didResendCode)
    }

    @Test
    fun aRateLimitedResendRestartsTheCooldown() = runTest {
        val model = modelOnCodeStep()
        clock.advance(60)
        auth.update { it.copy(start = failure(BackendError.RateLimited(retryAfterSeconds = 120))) }

        model.resendCode()
        runCurrent()

        assertEquals(AuthIssue.RateLimited(retryAfterSeconds = 120), model.ui.codeIssue)
        assertEquals(120, model.ui.resendCooldown(clock.now))
        assertFalse(model.ui.didResendCode)
        assertFalse(model.ui.isResending)
    }

    @Test
    fun theCooldownRoundsUpToWholeSeconds() = runTest {
        val model = modelOnCodeStep()
        val availableAt = TestData.start.plusSeconds(60)
        assertEquals(availableAt, model.ui.resendAvailableAt)

        assertEquals(60, model.ui.resendCooldown(TestData.start.plusMillis(500)))
        assertEquals(1, model.ui.resendCooldown(availableAt.minusNanos(1)))
        assertEquals(0, model.ui.resendCooldown(availableAt))
        assertEquals(0, model.ui.resendCooldown(availableAt.plusSeconds(1)))
        assertEquals(0, SignInViewModel.UiState().resendCooldown(TestData.start))
    }

    @Test
    fun goingBackKeepsTheAddressAndReusesAFreshCode() = runTest {
        val model = modelOnCodeStep()
        model.onCodeChange("12")

        model.changeEmail()

        assertEquals(Step.Email, model.ui.step)
        assertEquals("user@example.com", model.ui.email)
        assertEquals("", model.ui.code)
        model.submitEmail()
        runCurrent()
        assertEquals(Step.Code, model.ui.step)
        assertEquals(1, auth.starts.size)

        model.changeEmail()
        clock.advance(60)
        model.submitEmail()
        runCurrent()
        assertEquals(2, auth.starts.size)

        model.changeEmail()
        model.onEmailChange("other@example.com")
        model.submitEmail()
        runCurrent()
        assertEquals(StartCall("other@example.com", "tr"), auth.starts.last())
        assertEquals("other@example.com", model.ui.sentToEmail)
    }

    @Test
    fun theStateNeverPrintsTheAddressOrTheCode() = runTest {
        val model = modelOnCodeStep()
        model.onCodeChange("482913")

        val printed = model.ui.toString()

        assertFalse(printed, printed.contains("example.com"))
        assertFalse(printed, printed.contains("482913"))
    }
}
