package app.telemote.backend

import java.time.Instant
import kotlin.time.Duration
import kotlin.time.toKotlinDuration

/**
 * The signed-in account. [email] is personal data: show it in the UI, never log it ([toString]
 * leaves it out).
 *
 * @property id the backend user id (a UUID string); also the RevenueCat app user id.
 * @property email the normalized (lower-case) address.
 * @property firstLoginAt the account's first successful sign-in (ADR 0002); set once by the server.
 * @property trialEndsAt the end of the account's free window (ADR 0002); equal to [firstLoginAt]
 *   when there is none. It is server time: compare it with a [ServerTimeObservation], not the
 *   device clock.
 */
data class BackendUser(
    val id: String,
    val email: String,
    val createdAt: Instant? = null,
    val firstLoginAt: Instant? = null,
    val trialEndsAt: Instant? = null,
) {
    override fun toString(): String = "BackendUser(id=$id, email=<redacted>)"
}

/**
 * The server's answer after it sent a sign-in code (`POST /v1/auth/email/start`).
 *
 * @property resendAfterSeconds seconds before another code can be requested for this address.
 * @property expiresInSeconds seconds before the code expires.
 * @property codeLength digits in the code.
 */
data class EmailCodeDelivery(
    val resendAfterSeconds: Int = 60,
    val expiresInSeconds: Int = 600,
    val codeLength: Int = 6,
)

/**
 * A successful code verification. The session is already stored when this is returned.
 *
 * @property isNewUser true only for the verification that created the account.
 */
data class SignInResult(val user: BackendUser, val isNewUser: Boolean)

/**
 * The server's clock as one response reported it (`serverTime` in verify, refresh and
 * `GET /v1/me`), with the device time the response arrived. The free window is measured in server
 * time (ADR 0002): a device time plus [offset].
 *
 * @property serverTime the server clock when the response was made.
 * @property receivedAt the device clock when the response arrived.
 */
data class ServerTimeObservation(val serverTime: Instant, val receivedAt: Instant) {
    /** `serverTime - receivedAt`: add it to a device time to estimate the server time. */
    val offset: Duration
        get() = java.time.Duration.between(receivedAt, serverTime).toKotlinDuration()
}

/** Session events, as [BackendClient.sessionChanges] reports them. */
sealed interface SessionChange {
    /** A session started (a code was verified). */
    data class SignedIn(val user: BackendUser) : SessionChange

    /**
     * A response for the current session arrived (verify, refresh, `GET /v1/me`): the user as the
     * server knows it now, free window included, and the server clock.
     */
    data class Synced(val user: BackendUser, val serverTime: ServerTimeObservation) : SessionChange

    /** The session ended. */
    data class SignedOut(val reason: SignOutReason) : SessionChange
}

/** Why a session ended. */
enum class SignOutReason {
    /** The user signed out. */
    UserInitiated,

    /** The server no longer accepts the session (expired, revoked, or the account is gone). */
    SessionExpired,

    /** The user deleted the account. */
    AccountDeleted,
}
