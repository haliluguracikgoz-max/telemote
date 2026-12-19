// Ported from ios/Packages/Features/Sources/RemoteFeature/RemoteIssue.swift.
package app.telemote.features.remote

import app.telemote.core.DeviceId
import app.telemote.core.TVError
import app.telemote.core.TVProtocol

/** Why a command failed, grouped the way the screen explains it. */
enum class RemoteIssue {
    /** Unreachable, refused or timed out: the TV is off, asleep or on another network. */
    Unreachable,

    /**
     * The TV asked whether to allow this phone and no one answered in time. The TV stays paired; the
     * session does not ask again by itself, so Try Again makes the TV ask once more (#21).
     */
    UnansweredPrompt,

    /**
     * The TV refused this phone's stored pairing, or there is none: only pairing again helps. The same
     * errors as [app.telemote.core.SessionState.needsPairing].
     */
    PairingLost,

    /** The TV rejected this command. */
    Unsupported,

    /** Roku "Control by mobile apps" is set to Limited. */
    LimitedMode,

    /** The TV's certificate changed since it was paired. */
    CertificateChanged,

    /** The TV's address is not on the local network. */
    UntrustedHost,

    /** The TV answered something we could not understand. */
    UnexpectedReply,

    /** Control of this kind of TV is paused while a TV update is looked into. */
    PausedRemotely,
    ;

    /** What the toast offers for this issue. */
    val action: RemoteIssueAction?
        get() = when (this) {
            Unreachable, UnansweredPrompt, LimitedMode, CertificateChanged, UntrustedHost, UnexpectedReply ->
                RemoteIssueAction.Troubleshoot
            PairingLost -> RemoteIssueAction.PairAgain
            Unsupported, PausedRemotely -> null
        }

    /** Trying again may work: the panel offers Try Again first and help second. */
    internal val retries: Boolean get() = this == Unreachable || this == UnexpectedReply || this == UnansweredPrompt

    /**
     * The TV cannot take commands at all right now: drop the presses queued behind this one instead of
     * replaying them later.
     */
    internal val dropsQueuedCommands: Boolean
        get() = when (this) {
            Unreachable, UnansweredPrompt, PairingLost, PausedRemotely -> true
            LimitedMode, CertificateChanged, UntrustedHost -> true
            Unsupported, UnexpectedReply -> false
        }

    companion object {
        /** The issue behind [error]; null for errors the user does not need to see (cancellation). */
        fun of(error: TVError): RemoteIssue? = when (error) {
            TVError.Unreachable, TVError.ConnectionRefused, TVError.TimedOut -> Unreachable
            TVError.Unauthorized, TVError.PairingRequired, TVError.PairingRejected -> PairingLost
            TVError.PairingTimedOut -> UnansweredPrompt
            // Only the pairing screen asks for a code; should one fail here, Try Again still fits.
            TVError.InvalidPairingCode -> Unreachable
            TVError.Unsupported -> Unsupported
            TVError.LimitedMode -> LimitedMode
            TVError.CertificateChanged -> CertificateChanged
            TVError.UntrustedHost -> UntrustedHost
            is TVError.ProtocolViolation -> UnexpectedReply
            TVError.DisabledRemotely -> PausedRemotely
            TVError.Cancelled -> null
        }
    }
}

/** What the user can do about an issue. */
enum class RemoteIssueAction {
    /** Open the troubleshooting center for this TV and error. */
    Troubleshoot,

    /** Pair this TV again. */
    PairAgain,
}

/** What a toast says: its issue's message, or one about the command that failed. */
sealed interface RemoteToastMessage {
    /** The issue's own message. */
    data class Issue(val issue: RemoteIssue) : RemoteToastMessage

    /** The TV refused the input chosen in the Source list (#27): it did not switch to it. */
    data object InputNotSwitched : RemoteToastMessage
}

/** The inline message about a failed command. */
data class RemoteToast(
    /**
     * Stays the same while the same message repeats, so TalkBack does not announce the toast again for
     * every failed press; a different message gets a new id.
     */
    val id: Int,
    val issue: RemoteIssue,
    /** The error behind it, passed on to troubleshooting. */
    val error: TVError,
    val origin: Origin = Origin.Command,
) {
    /** What failed, where that changes what the toast says. */
    enum class Origin {
        /** A key, or any other command. */
        Command,

        /** A switch to an input chosen in the Source list (#27). */
        InputSwitch,
    }

    /**
     * What it says. An input the TV refused gets its own message, not the one about a button the TV
     * does not support; a switch that failed in any other way says what any command would.
     */
    val message: RemoteToastMessage
        get() = if (origin == Origin.InputSwitch && issue == RemoteIssue.Unsupported) {
            RemoteToastMessage.InputNotSwitched
        } else {
            RemoteToastMessage.Issue(issue)
        }

    /** The toast's button, if any. */
    val action: RemoteIssueAction? get() = issue.action
}

/** Where the remote sends the user; the app's navigation shows it. */
sealed interface RemoteRoute {
    /** The troubleshooting center for this TV's protocol, with the error that led there. */
    data class Troubleshooting(val tvProtocol: TVProtocol, val error: TVError?) : RemoteRoute

    /** Pairing for this TV, from the start. */
    data class PairAgain(val deviceId: DeviceId) : RemoteRoute
}
