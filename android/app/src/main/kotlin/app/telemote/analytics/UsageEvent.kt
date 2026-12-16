package app.telemote.analytics

import app.telemote.backend.AnalyticsEvent
import app.telemote.core.TVProtocol
import app.telemote.features.pairing.PairingFailure
import app.telemote.features.remote.RemoteIssue
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

/**
 * The usage events of ADR 0004 (v1), recorded only while the user shares usage and diagnostics. Every
 * property value comes from a closed enum in code (an adapter id, an error case) or is a duration:
 * never a TV's name or address, an error message or anything the user typed. A new event or property
 * needs the CEO's OK (#25). The names and properties are the iOS app's.
 */
sealed interface UsageEvent {
    /** The event's name on the wire. */
    val name: String

    /**
     * `brand` is the adapter id (`samsung`, `lg`, `roku`, ..., `demo`), `duration_ms` whole
     * milliseconds and `reason` one of the snake_case names below.
     */
    val properties: Map<String, AnalyticsEvent.Value> get() = emptyMap()

    /** The event as `POST /v1/events` takes it, happening at [at] (server time). */
    fun event(at: Instant): AnalyticsEvent = AnalyticsEvent(name, at, properties)

    data object OnboardingCompleted : UsageEvent {
        override val name: String get() = "onboarding_completed"
    }

    data class PairingSucceeded(val tvProtocol: TVProtocol, val duration: Duration) : UsageEvent {
        override val name: String get() = "pairing_succeeded"
        override val properties: Map<String, AnalyticsEvent.Value>
            get() = mapOf(brandProperty(tvProtocol), durationProperty(duration))
    }

    data class PairingFailed(val tvProtocol: TVProtocol, val reason: PairingFailure.Reason) : UsageEvent {
        override val name: String get() = "pairing_failed"
        override val properties: Map<String, AnalyticsEvent.Value>
            get() = mapOf(
                brandProperty(tvProtocol),
                "reason" to AnalyticsEvent.Value.StringValue(UsageEvent.reasonName(reason)),
            )
    }

    data class Reconnected(val tvProtocol: TVProtocol, val duration: Duration) : UsageEvent {
        override val name: String get() = "reconnected"
        override val properties: Map<String, AnalyticsEvent.Value>
            get() = mapOf(brandProperty(tvProtocol), durationProperty(duration))
    }

    /** A command to a real TV failed; [reason] is the remote's toast. */
    data class CommandFailed(val tvProtocol: TVProtocol, val reason: RemoteIssue) : UsageEvent {
        override val name: String get() = "command_failed"
        override val properties: Map<String, AnalyticsEvent.Value>
            get() = mapOf(
                brandProperty(tvProtocol),
                "reason" to AnalyticsEvent.Value.StringValue(UsageEvent.reasonName(reason)),
            )
    }

    data class PaywallShown(val reason: PaywallShowReason) : UsageEvent {
        override val name: String get() = "paywall_shown"
        override val properties: Map<String, AnalyticsEvent.Value>
            get() = mapOf("reason" to AnalyticsEvent.Value.StringValue(reason.rawValue))
    }

    data object PurchaseCompleted : UsageEvent {
        override val name: String get() = "purchase_completed"
    }

    data object DemoStarted : UsageEvent {
        override val name: String get() = "demo_started"
    }

    data object UpdateRequiredShown : UsageEvent {
        override val name: String get() = "update_required_shown"
    }

    companion object {
        /** Whole milliseconds, from 0 to a day (far beyond any pairing or reconnection). */
        fun milliseconds(duration: Duration): Long = when {
            !duration.isPositive() -> 0
            duration >= 1.days -> 1.days.inWholeMilliseconds
            else -> duration.inWholeMilliseconds
        }

        /** The `reason` of `pairing_failed`. */
        fun reasonName(reason: PairingFailure.Reason): String = when (reason) {
            PairingFailure.Reason.Unreachable -> "unreachable"
            PairingFailure.Reason.ConnectionRefused -> "connection_refused"
            PairingFailure.Reason.TimedOut -> "timed_out"
            PairingFailure.Reason.PairingRequired -> "pairing_required"
            PairingFailure.Reason.Rejected -> "rejected"
            PairingFailure.Reason.PromptExpired -> "prompt_expired"
            PairingFailure.Reason.WrongCode -> "wrong_code"
            PairingFailure.Reason.Unauthorized -> "unauthorized"
            PairingFailure.Reason.Unsupported -> "unsupported"
            PairingFailure.Reason.LimitedMode -> "limited_mode"
            PairingFailure.Reason.CertificateChanged -> "certificate_changed"
            PairingFailure.Reason.UntrustedHost -> "untrusted_host"
            PairingFailure.Reason.UnexpectedReply -> "unexpected_reply"
            PairingFailure.Reason.DisabledRemotely -> "disabled_remotely"
            PairingFailure.Reason.Unknown -> "unknown"
        }

        /** The wire name of a failed command's issue. */
        fun reasonName(issue: RemoteIssue): String = when (issue) {
            RemoteIssue.Unreachable -> "unreachable"
            RemoteIssue.UnansweredPrompt -> "unanswered_prompt"
            RemoteIssue.PairingLost -> "pairing_lost"
            RemoteIssue.Unsupported -> "unsupported"
            RemoteIssue.LimitedMode -> "limited_mode"
            RemoteIssue.CertificateChanged -> "certificate_changed"
            RemoteIssue.UntrustedHost -> "untrusted_host"
            RemoteIssue.UnexpectedReply -> "unexpected_reply"
            RemoteIssue.PausedRemotely -> "paused_remotely"
        }
    }
}

private fun brandProperty(tvProtocol: TVProtocol): Pair<String, AnalyticsEvent.Value> =
    "brand" to AnalyticsEvent.Value.StringValue(tvProtocol.rawValue)

private fun durationProperty(duration: Duration): Pair<String, AnalyticsEvent.Value> =
    "duration_ms" to AnalyticsEvent.Value.IntValue(UsageEvent.milliseconds(duration))

/** Why a paywall appeared: the `reason` of `paywall_shown`. */
enum class PaywallShowReason(val rawValue: String) {
    /** The hard paywall, after the free window. */
    FreeWindowEnded("free_window_ended"),

    /** The hard paywall, after the subscription ended. */
    SubscriptionEnded("subscription_ended"),

    /** The closable paywall, from the free-window banner. */
    Banner("banner"),

    /** The closable paywall, from Settings. */
    Settings("settings"),
}
