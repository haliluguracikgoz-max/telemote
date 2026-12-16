package app.telemote.entitlements

import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * The access decision of ADR 0002, as a pure function of its inputs: the free window from the backend,
 * the server clock, the device clock and the `premium` status from RevenueCat.
 *
 * - Access is allowed while the server time is strictly before `trialEndsAt`, or while `premium` is
 *   active. A billing grace period counts as active.
 * - Expiry, refund, revocation and the account hold after a grace period end access as soon as
 *   RevenueCat reports them; a recovered renewal brings it back with the next status.
 * - A status cached before its expiry date keeps counting for at most [staleStatusGrace] after it was
 *   checked (RevenueCat's own rule for an outdated request date), measured in server time so a changed
 *   device clock cannot stretch it.
 */
data class AccessPolicy(
    /** How long a cached `premium` status keeps its verdict after it was checked. */
    val staleStatusGrace: Duration = REVENUECAT_REQUEST_DATE_GRACE,
) {
    /** The decision at [reading], with the server time estimated by [clock]. */
    fun evaluate(
        freeWindow: FreeWindow?,
        premium: PremiumStatus?,
        clock: ServerClock,
        reading: ClockReading,
    ): AccessEvaluation = evaluate(freeWindow, premium, clock.now(reading))

    /** The decision at the server time [serverNow]. */
    fun evaluate(freeWindow: FreeWindow?, premium: PremiumStatus?, serverNow: Instant): AccessEvaluation {
        if (premium != null && isPremiumActive(premium, serverNow)) {
            return AccessEvaluation(AccessState.Subscribed, freeTimeRemaining = null, nextChange = premiumEnd(premium))
        }
        if (freeWindow == null) {
            return AccessEvaluation(AccessState.Unknown, freeTimeRemaining = null, nextChange = null)
        }
        if (serverNow < freeWindow.endsAt) {
            return AccessEvaluation(
                state = AccessState.InFreeWindow(freeWindow.endsAt),
                freeTimeRemaining = freeWindow.endsAt.durationSince(serverNow),
                nextChange = freeWindow.endsAt,
            )
        }
        val reason = if (premium?.hadSubscription == true) LockReason.SubscriptionEnded else LockReason.FreeWindowEnded
        return AccessEvaluation(AccessState.Locked(reason), freeTimeRemaining = null, nextChange = null)
    }

    /** True when [status] grants access at the server time [serverNow]. */
    fun isPremiumActive(status: PremiumStatus, serverNow: Instant): Boolean {
        if (!status.isActive) return false
        val expiresAt = status.expiresAt ?: return true
        return expiresAt >= referenceDate(status, serverNow)
    }

    /**
     * RevenueCat compares the expiry with the response's request date while that date is recent, and
     * with the current time once it is older than the grace period.
     */
    private fun referenceDate(status: PremiumStatus, serverNow: Instant): Instant {
        val checkedAt = status.checkedAt ?: return serverNow
        return if (serverNow.durationSince(checkedAt) <= staleStatusGrace) checkedAt else serverNow
    }

    /** The server time after which an active [status] stops granting access, if it ever does. */
    private fun premiumEnd(status: PremiumStatus): Instant? {
        val expiresAt = status.expiresAt ?: return null
        val checkedAt = status.checkedAt ?: return expiresAt
        return maxOf(expiresAt, checkedAt + staleStatusGrace)
    }

    companion object {
        /** RevenueCat's request date grace period: 3 days. */
        val REVENUECAT_REQUEST_DATE_GRACE: Duration = 3.days
    }
}

/** The result of [AccessPolicy.evaluate]. */
data class AccessEvaluation(
    val state: AccessState,
    /** Time left in the free window; null outside it. */
    val freeTimeRemaining: Duration?,
    /**
     * The server time at which the state changes by itself (the window ends or a subscription lapses);
     * null when nothing is scheduled.
     */
    val nextChange: Instant?,
)

/**
 * The time left in the free window as the banner shows it: whole hours (rounded down) from one hour
 * up, whole minutes (rounded up) below one hour.
 */
sealed interface FreeTimeLeft {
    data class Hours(val hours: Int) : FreeTimeLeft

    data class Minutes(val minutes: Int) : FreeTimeLeft

    companion object {
        private const val NANOS_PER_MINUTE = 60_000_000_000L
        private const val MINUTES_PER_HOUR = 60

        /** The value shown for [remaining]; null when no time is left. */
        fun of(remaining: Duration): FreeTimeLeft? {
            if (!remaining.isPositive() || remaining.isInfinite()) return null
            val minutes = (remaining.inWholeNanoseconds - 1) / NANOS_PER_MINUTE + 1
            return if (remaining >= 1.hours || minutes >= MINUTES_PER_HOUR) {
                Hours(remaining.inWholeHours.coerceIn(1, Int.MAX_VALUE.toLong()).toInt())
            } else {
                Minutes(minutes.coerceAtLeast(1).toInt())
            }
        }

        /**
         * Time until the displayed value changes (always positive), for scheduling the next update. Null
         * when no time is left.
         */
        fun timeUntilChange(remaining: Duration): Duration? {
            val boundary = when (val current = of(remaining) ?: return null) {
                // "1 hour" turns into "59 minutes" at 59 minutes; more hours count down one by one.
                is Hours -> if (current.hours > 1) current.hours.hours else 59.minutes
                is Minutes -> (current.minutes - 1).minutes
            }
            // Just past the boundary, so the new value is showing when the update runs.
            return (remaining - boundary).coerceAtLeast(Duration.ZERO) + 1.milliseconds
        }
    }
}
