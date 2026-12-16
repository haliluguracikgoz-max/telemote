package app.telemote.features.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.telemote.backend.EmailCodeDelivery
import app.telemote.backend.SignOutReason
import java.time.Clock
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The email-code sign-in flow: enter an email, receive a code, enter the code. On success it signs
 * the [SessionModel] in. One instance per sign-in screen; a port of the iOS `SignInModel`.
 *
 * The actions check and change [state] at once, on the main thread, then run their request in
 * [viewModelScope].
 *
 * @param session signed in when the code is accepted.
 * @param locale the app's language at the moment a code is requested, for the email
 *   (`en|fr|es|tr|ar`; [app.telemote.features.settings.AppLanguages.shown]). Read on each request,
 *   because this model outlives the activity when the app language changes.
 * @param clock the clock for the resend cooldown.
 */
class SignInViewModel(
    private val session: SessionModel,
    private val locale: () -> String?,
    private val clock: Clock = Clock.systemUTC(),
) : ViewModel() {
    enum class Step {
        Email,
        Code,
    }

    /**
     * What the sign-in screens show.
     *
     * @property notice shown above the email field until the user acts: why they must sign in again.
     * @property email the address being typed.
     * @property sentToEmail the address the code was sent to.
     * @property codeLength digits in the code (from the server; 6).
     * @property code typed or pasted text, kept as at most [codeLength] ASCII digits.
     * @property resendAvailableAt when "Resend code" becomes available (the server's cooldown).
     * @property didResendCode true after a new code was sent from the code step, until the code is edited.
     */
    data class UiState(
        val step: Step = Step.Email,
        val notice: AuthIssue? = null,
        val email: String = "",
        val emailIssue: AuthIssue? = null,
        val isSendingCode: Boolean = false,
        val sentToEmail: String = "",
        val codeLength: Int = SignInCode.DEFAULT_LENGTH,
        val code: String = "",
        val codeIssue: AuthIssue? = null,
        val isVerifying: Boolean = false,
        val isResending: Boolean = false,
        val resendAvailableAt: Instant? = null,
        val didResendCode: Boolean = false,
    ) {
        val canSubmitEmail: Boolean
            get() = !isSendingCode && email.trimWhitespace().isNotEmpty()

        /** True once all digits are there; the code screen then verifies on its own. */
        val isCodeComplete: Boolean
            get() = code.length == codeLength

        val canSubmitCode: Boolean
            get() = step == Step.Code && isCodeComplete && !isVerifying

        /** Seconds until "Resend code" is available at [at], rounded up; 0 when it is. */
        fun resendCooldown(at: Instant): Int {
            val availableAt = resendAvailableAt ?: return 0
            val remaining = Duration.between(at, availableAt)
            if (remaining.isNegative || remaining.isZero) return 0
            val seconds = remaining.seconds + if (remaining.nano > 0) 1 else 0
            return seconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }

        fun canResendCode(at: Instant): Boolean =
            step == Step.Code && !isResending && !isVerifying && resendCooldown(at) == 0

        override fun toString(): String =
            "UiState(step=$step, notice=$notice, emailIssue=$emailIssue, codeIssue=$codeIssue, " +
                "codeDigits=${code.length}/$codeLength, isSendingCode=$isSendingCode, isVerifying=$isVerifying, " +
                "isResending=$isResending, resendAvailableAt=$resendAvailableAt, didResendCode=$didResendCode)"
    }

    private val mutableState = MutableStateFlow(
        UiState(notice = AuthIssue.SessionExpired.takeIf { session.signOutReason == SignOutReason.SessionExpired }),
    )

    val state: StateFlow<UiState> = mutableState.asStateFlow()

    /** The time on this model's clock: the screen counts the resend cooldown down with it. */
    fun now(): Instant = clock.instant()

    // Email step

    fun onEmailChange(email: String) {
        mutableState.update { it.copy(email = email, emailIssue = null, notice = null) }
    }

    /** Checks the address, asks the server to email a code, and moves to the code step. */
    fun submitEmail() {
        val current = state.value
        if (current.isSendingCode) return
        val address = EmailAddress.validated(current.email)
        if (address == null) {
            mutableState.update { it.copy(notice = null, emailIssue = AuthIssue.InvalidEmail) }
            return
        }
        if (address == current.sentToEmail && current.resendCooldown(clock.instant()) > 0) {
            // Back from the code step with the same address: the code sent moments ago still works
            // (a new request would replace it, and the server would refuse it this early anyway).
            mutableState.update { it.copy(notice = null, emailIssue = null, step = Step.Code) }
            return
        }
        mutableState.update { it.copy(notice = null, emailIssue = null, isSendingCode = true) }
        viewModelScope.launch {
            try {
                val delivery = session.auth.startEmailSignIn(address, locale())
                showCodeStep(address, delivery)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.update { it.copy(emailIssue = AuthIssue.of(error)) }
            } finally {
                mutableState.update { it.copy(isSendingCode = false) }
            }
        }
    }

    // Code step

    /** The code field's text changed: keeps at most [UiState.codeLength] ASCII digits ([SignInCode.sanitized]). */
    fun onCodeChange(input: String) {
        mutableState.update { current ->
            val sanitized = SignInCode.sanitized(input, current.codeLength, previous = current.code)
            if (sanitized == current.code) {
                current
            } else {
                current.copy(code = sanitized, codeIssue = null, didResendCode = false)
            }
        }
    }

    /**
     * Verifies the code; on success the session model signs in. A wrong, expired or burned code is
     * cleared so the next one can be typed.
     */
    fun submitCode() {
        val current = state.value
        if (!current.canSubmitCode) return
        val code = SignInCode.normalized(current.code, current.codeLength) ?: return
        val email = current.sentToEmail
        mutableState.update { it.copy(codeIssue = null, isVerifying = true) }
        viewModelScope.launch {
            try {
                session.completeSignIn(session.auth.verifyEmailCode(email, code))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val issue = AuthIssue.of(error)
                mutableState.update { state ->
                    if (state.step != Step.Code || issue == null) {
                        state
                    } else {
                        state.copy(codeIssue = issue, code = if (issue.clearsCode) "" else state.code)
                    }
                }
            } finally {
                mutableState.update { it.copy(isVerifying = false) }
            }
        }
    }

    /** Emails a new code to the same address once the cooldown is over. */
    fun resendCode() {
        val current = state.value
        if (!current.canResendCode(clock.instant())) return
        val email = current.sentToEmail
        mutableState.update { it.copy(codeIssue = null, didResendCode = false, isResending = true) }
        viewModelScope.launch {
            try {
                val delivery = session.auth.startEmailSignIn(email, locale())
                mutableState.update { state ->
                    if (state.step != Step.Code) {
                        state
                    } else {
                        state.copy(
                            codeLength = delivery.codeLength,
                            code = "",
                            resendAvailableAt = clock.instant().plusSeconds(delivery.resendAfterSeconds.toLong()),
                            didResendCode = true,
                        )
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val issue = AuthIssue.of(error)
                mutableState.update { state ->
                    if (state.step != Step.Code || issue == null) {
                        state
                    } else {
                        val cooldownEnd = (issue as? AuthIssue.RateLimited)
                            ?.let { clock.instant().plusSeconds(it.retryAfterSeconds.toLong()) }
                        state.copy(codeIssue = issue, resendAvailableAt = cooldownEnd ?: state.resendAvailableAt)
                    }
                }
            } finally {
                mutableState.update { it.copy(isResending = false) }
            }
        }
    }

    /** Back to the email step to correct the address (it stays filled in). */
    fun changeEmail() {
        mutableState.update { it.copy(step = Step.Email, code = "", codeIssue = null, didResendCode = false) }
    }

    private fun showCodeStep(address: String, delivery: EmailCodeDelivery) {
        mutableState.update {
            it.copy(
                sentToEmail = address,
                codeLength = delivery.codeLength,
                code = "",
                codeIssue = null,
                didResendCode = false,
                resendAvailableAt = clock.instant().plusSeconds(delivery.resendAfterSeconds.toLong()),
                step = Step.Code,
            )
        }
    }
}

/** A wrong, expired or burned code is cleared so the next one can be typed. */
private val AuthIssue.clearsCode: Boolean
    get() = this is AuthIssue.InvalidCode || this == AuthIssue.CodeExpired || this == AuthIssue.TooManyAttempts
