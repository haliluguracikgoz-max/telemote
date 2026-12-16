package app.telemote.features.pairing

import app.telemote.core.CodeFormat
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.DurationUnit

/** Where the pairing screen is. */
sealed interface PairingPhase {
    /** [PairingViewModel.start] was not called yet. */
    data object Idle : PairingPhase

    /** Opening the connection; the TV has not asked for anything (yet). */
    data object Connecting : PairingPhase

    /** The TV shows a prompt the user accepts with the TV remote (Samsung "Allow", LG). */
    data class AwaitingAcceptance(val countdown: AcceptanceCountdown) : PairingPhase

    /** The TV shows a code to type on the phone (Android TV, Google TV). */
    data class EnteringCode(val request: CodeRequest) : PairingPhase

    /** The code was sent; the TV is checking it. */
    data object CheckingCode : PairingPhase

    /** Connected: the controller is ready for the remote. */
    data object Paired : PairingPhase

    /** The attempt ended without a connection. */
    data class Failed(val failure: PairingFailure) : PairingPhase

    /** The user cancelled. */
    data object Cancelled : PairingPhase

    /** An attempt is running. */
    val isInProgress: Boolean
        get() = when (this) {
            Connecting, is AwaitingAcceptance, is EnteringCode, CheckingCode -> true
            Idle, Paired, is Failed, Cancelled -> false
        }
}

/** The time left to answer the prompt on the TV. */
data class AcceptanceCountdown(
    /** How long the TV shows the prompt. */
    val total: Duration,
    val remaining: Duration,
) {
    /** 1 when the prompt just appeared, 0 when the countdown ended. */
    val fractionRemaining: Double
        get() {
            val totalSeconds = total.toDouble(DurationUnit.SECONDS)
            if (!(totalSeconds > 0)) return 0.0
            val fraction = remaining.toDouble(DurationUnit.SECONDS) / totalSeconds
            return if (fraction.isNaN()) 0.0 else fraction.coerceIn(0.0, 1.0)
        }

    /** Whole seconds left, rounded up (shows 1 until the very end). */
    val secondsRemaining: Int
        get() {
            if (remaining <= Duration.ZERO) return 0
            return ceil(remaining.toDouble(DurationUnit.SECONDS)).coerceAtMost(Int.MAX_VALUE.toDouble()).toInt()
        }

    /** The countdown is over, but the TV may still answer for a few seconds. */
    val hasEnded: Boolean get() = remaining <= Duration.ZERO
}

/** A code the TV asked for. */
data class CodeRequest(
    val format: CodeFormat,
    /** 1 for the first code, higher after a wrong code (the TV then shows a new one). */
    val attempt: Int,
) {
    /** The previous code was wrong. */
    val followsWrongCode: Boolean get() = attempt > 1
}
