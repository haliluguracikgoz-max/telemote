package app.telemote.features.auth

import app.telemote.backend.BackendError
import app.telemote.backend.BackendException
import kotlin.coroutines.cancellation.CancellationException

/**
 * A problem to show on the sign-in or account screens. The screens map each case to localized text
 * ([issueText]); the server's English messages are never shown.
 */
sealed interface AuthIssue {
    /** The address is not plausible. */
    data object InvalidEmail : AuthIssue

    /** A wrong code; [attemptsRemaining] when the server said how many tries are left. */
    data class InvalidCode(val attemptsRemaining: Int?) : AuthIssue

    /** The code expired or was replaced: request a new one. */
    data object CodeExpired : AuthIssue

    /** Too many wrong codes: request a new one. */
    data object TooManyAttempts : AuthIssue

    /** Too many requests: wait [retryAfterSeconds]. */
    data class RateLimited(val retryAfterSeconds: Int) : AuthIssue

    /** The server cannot send email right now. */
    data object EmailUnavailable : AuthIssue

    /** No connection. */
    data object Offline : AuthIssue

    /** The session ended on the server: sign in again. */
    data object SessionExpired : AuthIssue

    /** Anything else went wrong on the server's side. */
    data object Server : AuthIssue

    companion object {
        /** The issue for a failure of [AuthService], or null when there is nothing to show (cancelled). */
        fun of(error: Throwable): AuthIssue? =
            when (error) {
                is CancellationException -> null
                is BackendException -> of(error.error)
                else -> Server
            }

        /** The issue for [error], or null for [BackendError.Cancelled]. */
        fun of(error: BackendError): AuthIssue? =
            when (error) {
                BackendError.InvalidEmail -> InvalidEmail
                is BackendError.InvalidCode -> InvalidCode(error.attemptsRemaining)
                BackendError.CodeExpired -> CodeExpired
                BackendError.TooManyAttempts -> TooManyAttempts
                is BackendError.RateLimited -> RateLimited(error.retryAfterSeconds)
                BackendError.EmailUnavailable -> EmailUnavailable
                BackendError.Offline -> Offline
                BackendError.NotSignedIn, BackendError.SessionExpired -> SessionExpired
                is BackendError.Server, BackendError.PayloadTooLarge, BackendError.InvalidResponse,
                BackendError.InvalidConfiguration,
                -> Server
                BackendError.Cancelled -> null
            }
    }
}
