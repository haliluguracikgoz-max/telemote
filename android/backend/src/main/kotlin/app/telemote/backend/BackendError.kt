package app.telemote.backend

/**
 * Everything a [BackendClient] call fails with, carried by a [BackendException]. Features map each
 * case to localized text by case, never by the server's English `message` (docs/API.md).
 */
sealed interface BackendError {
    /** `400 invalid_email`: the address is not plausible. */
    data object InvalidEmail : BackendError

    /** `400 invalid_code`: a wrong code. [attemptsRemaining] (1 to 4) when the server sends it. */
    data class InvalidCode(val attemptsRemaining: Int?) : BackendError

    /**
     * `410 code_expired`: the code expired, was used, was replaced by a newer one, or was never
     * requested. Ask for a new code.
     */
    data object CodeExpired : BackendError

    /** `429 too_many_attempts`: the fifth wrong code burned it. Ask for a new code. */
    data object TooManyAttempts : BackendError

    /** `429 rate_limited`: wait [retryAfterSeconds] (at least 1) before trying again. */
    data class RateLimited(val retryAfterSeconds: Int) : BackendError

    /** `503 email_unavailable`: the server cannot send email right now; try again later. */
    data object EmailUnavailable : BackendError

    /** No session is stored: sign in first. */
    data object NotSignedIn : BackendError

    /**
     * The server ended the session (refresh token unknown, expired, revoked or reused, or the
     * account is gone). The local session is cleared; sign in again.
     */
    data object SessionExpired : BackendError

    /** The request did not complete: no connection, a timeout, or a DNS or TLS failure. */
    data object Offline : BackendError

    /** The server answered with an error the app cannot fix (5xx, or an unexpected status). */
    data class Server(val status: Int) : BackendError

    /**
     * `413`, or not sent for that reason: the request is over the endpoint's limit (events: 100
     * events or 256 KiB; diagnostics: 1 MiB). It will never fit: drop it.
     */
    data object PayloadTooLarge : BackendError

    /** The answer could not be read (malformed or oversized body). */
    data object InvalidResponse : BackendError

    /** The request could not be built (a base URL that does not form valid endpoint URLs). */
    data object InvalidConfiguration : BackendError

    /**
     * The HTTP call was cancelled while its coroutine kept running. A cancelled coroutine gets a
     * `CancellationException` instead, as coroutines always do.
     */
    data object Cancelled : BackendError

    /**
     * True when the same request may succeed later as it is: there was no connection, the call was
     * cancelled, the server limited the rate (wait [RateLimited.retryAfterSeconds]), or the server
     * failed (5xx). Queued uploads (events, diagnostics) keep their data for these errors.
     */
    val isRetryable: Boolean
        get() = when (this) {
            Offline, Cancelled, is RateLimited, EmailUnavailable -> true
            is Server -> status in 500..599
            else -> false
        }
}

/**
 * The exception every [BackendClient] call throws, with the typed [error]. A fresh exception is
 * made for each failure; compare the [error] values.
 */
class BackendException(val error: BackendError, cause: Throwable? = null) : Exception(error.toString(), cause)
