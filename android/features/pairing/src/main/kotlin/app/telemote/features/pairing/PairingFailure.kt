package app.telemote.features.pairing

import app.telemote.core.TVError
import kotlinx.coroutines.TimeoutCancellationException
import kotlin.coroutines.cancellation.CancellationException

/** What the user can do on the pairing screen after an attempt ends without a connection. */
enum class PairingAction {
    /** Start a new attempt. After Roku Limited mode this is "Test again". */
    TryAgain,

    /**
     * Pair again; the TV's stored secrets stay until a new pairing succeeds. After a changed
     * certificate the tap also confirms that the certificate the TV presents now can be trusted.
     */
    PairAgain,

    /** Open the troubleshooting center for this TV and problem ([PairingViewModel.troubleshootingContext]). */
    Troubleshoot,

    /** Leave the pairing screen. */
    Close,
}

/**
 * Why a pairing attempt ended without a connection, and the next steps the screen offers. Every
 * [TVError] maps to one reason; the screen turns the reason (and the TV's brand) into text.
 */
class PairingFailure private constructor(
    val reason: Reason,
    /** The adapter error, when there was one; the troubleshooting center reads it. */
    val error: TVError?,
) {
    enum class Reason {
        /** The TV did not answer: off, asleep or on another network. */
        Unreachable,

        /** The TV refused the connection: usually a TV setting blocks phone apps. */
        ConnectionRefused,

        /** The TV stopped answering during the handshake. */
        TimedOut,

        /** The adapter wanted pairing UI but got none (an app bug; trying again usually works). */
        PairingRequired,

        /** The user declined on the TV (Samsung remembers a Deny). */
        Rejected,

        /** Nobody answered the prompt on the TV in time. */
        PromptExpired,

        /** The code was wrong too many times. */
        WrongCode,

        /** The TV no longer accepts our key: pair again. */
        Unauthorized,

        /** The TV model or firmware cannot be controlled. */
        Unsupported,

        /** Roku "Control by mobile apps" is Limited: guide the user to the TV setting. */
        LimitedMode,

        /** The TV's certificate differs from the pinned one: firmware update or impostor. */
        CertificateChanged,

        /** The address is not private, link-local or unique-local, so it may not be trusted. */
        UntrustedHost,

        /** The TV sent something the adapter could not understand. */
        UnexpectedReply,

        /** The backend paused this protocol (kill switch). */
        DisabledRemotely,

        /** Any other error. */
        Unknown,
    }

    /** The prominent button. */
    val primaryAction: PairingAction = nextSteps(reason).first

    /** Further buttons, in order. */
    val secondaryActions: List<PairingAction> = nextSteps(reason).second

    /** Every action the screen offers, the primary one first. */
    val actions: List<PairingAction> get() = listOf(primaryAction) + secondaryActions

    /**
     * The fix happens outside the app (on the TV, or in Settings), so the screen tests again by
     * itself when the app returns to the foreground.
     */
    val retestsOnForeground: Boolean get() = reason == Reason.LimitedMode

    override fun equals(other: Any?): Boolean = other is PairingFailure && other.reason == reason && other.error == error

    override fun hashCode(): Int = reason.hashCode() * 31 + (error?.hashCode() ?: 0)

    override fun toString(): String = "PairingFailure($reason)"

    companion object {
        /**
         * The failure for an error thrown while connecting, or null when the attempt was cancelled.
         * A coroutine timeout that escaped an adapter counts as [TVError.TimedOut].
         */
        fun from(error: Throwable): PairingFailure? = when (error) {
            TVError.Cancelled -> null
            is TVError -> of(error)
            is TimeoutCancellationException -> of(TVError.TimedOut)
            is CancellationException -> null
            else -> PairingFailure(Reason.Unknown, null)
        }

        /** The failure for an adapter error. [TVError.Cancelled] maps to [Reason.Unknown] here; use [from] to treat it as a cancellation. */
        fun of(error: TVError): PairingFailure = PairingFailure(reason(error), error)

        private fun reason(error: TVError): Reason = when (error) {
            TVError.Unreachable -> Reason.Unreachable
            TVError.ConnectionRefused -> Reason.ConnectionRefused
            TVError.TimedOut -> Reason.TimedOut
            TVError.PairingRequired -> Reason.PairingRequired
            TVError.PairingRejected -> Reason.Rejected
            TVError.PairingTimedOut -> Reason.PromptExpired
            TVError.InvalidPairingCode -> Reason.WrongCode
            TVError.Unauthorized -> Reason.Unauthorized
            TVError.Unsupported -> Reason.Unsupported
            TVError.LimitedMode -> Reason.LimitedMode
            TVError.CertificateChanged -> Reason.CertificateChanged
            TVError.UntrustedHost -> Reason.UntrustedHost
            is TVError.ProtocolViolation -> Reason.UnexpectedReply
            TVError.DisabledRemotely -> Reason.DisabledRemotely
            TVError.Cancelled -> Reason.Unknown
        }

        private fun nextSteps(reason: Reason): Pair<PairingAction, List<PairingAction>> = when (reason) {
            Reason.Unreachable, Reason.ConnectionRefused, Reason.TimedOut, Reason.Rejected, Reason.PromptExpired,
            Reason.LimitedMode, Reason.UnexpectedReply, Reason.Unknown,
            -> PairingAction.TryAgain to listOf(PairingAction.Troubleshoot)
            Reason.PairingRequired, Reason.WrongCode -> PairingAction.TryAgain to emptyList()
            Reason.Unauthorized, Reason.CertificateChanged -> PairingAction.PairAgain to listOf(PairingAction.Close)
            Reason.UntrustedHost -> PairingAction.Troubleshoot to listOf(PairingAction.Close)
            Reason.Unsupported, Reason.DisabledRemotely -> PairingAction.Close to emptyList()
        }
    }
}
