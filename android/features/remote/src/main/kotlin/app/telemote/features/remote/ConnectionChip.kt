// Ported from ios/Packages/Features/Sources/RemoteFeature/ConnectionChip.swift.
package app.telemote.features.remote

import app.telemote.core.ConnectionState
import app.telemote.core.PairingPrompt
import app.telemote.core.RemoteKey
import app.telemote.core.TVError

/** Whether the remote's controls can reach the TV. */
enum class RemoteAvailability {
    /**
     * Connected, connecting or reconnecting: presses are sent (the session holds them for a moment
     * while it reconnects).
     */
    Ready,

    /** The TV is off or asleep: only the power button is offered, to wake it. */
    Asleep,

    /**
     * The TV cannot be used until the user acts: answer the TV's prompt, pair again, troubleshoot, or
     * wait for a fix.
     */
    Unavailable,
    ;

    companion object {
        fun of(connection: ConnectionState): RemoteAvailability = when (connection) {
            ConnectionState.Connected, ConnectionState.Connecting, is ConnectionState.Reconnecting,
            ConnectionState.Disconnected,
            -> Ready
            ConnectionState.Asleep -> Asleep
            is ConnectionState.Pairing, is ConnectionState.Failed -> Unavailable
        }
    }
}

/** What the power button does right now. */
sealed interface PowerButton {
    /** Sends this key: [RemoteKey.Power] toggles, [RemoteKey.PowerOff] switches the TV off. */
    data class Key(val key: RemoteKey) : PowerButton

    /** Wakes the sleeping TV (Wake-on-LAN), then reconnects. */
    data object Wake : PowerButton
}

/** The connection status chip: what it says, its tone and its button. */
@ConsistentCopyVisibility
data class ConnectionChip private constructor(val status: Status, val action: Action?) {
    enum class Status {
        Connected,
        Connecting,
        Reconnecting,

        /** The user asked to wake the TV; waiting for it to answer. */
        Waking,

        /**
         * Reconnecting and waiting for the TV to answer: it may show its own prompt asking whether to
         * allow this phone, or nothing at all while it is slow (#21).
         */
        AcceptOnTv,

        /** Pairing with a code is in progress on the pairing screen. */
        Pairing,

        /** The TV does not answer: it is off or asleep. */
        Asleep,
        Disconnected,

        /** Control of this kind of TV is paused remotely. */
        Paused,
        Failed,
    }

    /** Matches the design system's status tones. */
    enum class Tone { Positive, Progress, Attention, Critical, Inactive }

    enum class Action {
        /** Wake the TV. */
        Wake,

        /** Try to connect again. */
        Reconnect,

        /** Pair the TV again. */
        PairAgain,

        /** Open the troubleshooting center. */
        Troubleshoot,
    }

    val tone: Tone
        get() = when (status) {
            Status.Connected -> Tone.Positive
            Status.Connecting, Status.Reconnecting, Status.Waking -> Tone.Progress
            Status.AcceptOnTv, Status.Pairing, Status.Paused -> Tone.Attention
            Status.Failed -> Tone.Critical
            Status.Asleep, Status.Disconnected -> Tone.Inactive
        }

    companion object {
        /**
         * @param canWake the TV can be woken (power on supported and its MAC address known).
         * @param isWaking a wake the user asked for is in progress.
         * @param isReconnecting a reconnect the user asked for is in progress.
         */
        operator fun invoke(
            connection: ConnectionState,
            canWake: Boolean,
            isWaking: Boolean = false,
            isReconnecting: Boolean = false,
        ): ConnectionChip = when {
            connection == ConnectionState.Connected -> ConnectionChip(Status.Connected, null)
            // The TV waits for the user; a wake or a reconnect the user asked for does not change that.
            connection is ConnectionState.Pairing -> ConnectionChip(pairingStatus(connection.prompt), null)
            isWaking -> ConnectionChip(Status.Waking, null)
            isReconnecting -> ConnectionChip(Status.Reconnecting, null)
            else -> when (connection) {
                ConnectionState.Connected -> ConnectionChip(Status.Connected, null)
                ConnectionState.Connecting -> ConnectionChip(Status.Connecting, null)
                is ConnectionState.Reconnecting -> ConnectionChip(Status.Reconnecting, null)
                is ConnectionState.Pairing -> ConnectionChip(pairingStatus(connection.prompt), null)
                ConnectionState.Asleep -> ConnectionChip(Status.Asleep, if (canWake) Action.Wake else Action.Reconnect)
                ConnectionState.Disconnected -> ConnectionChip(Status.Disconnected, Action.Reconnect)
                is ConnectionState.Failed -> failure(connection.error)
            }
        }

        /** Pair Again is never offered while the TV prompts: answering the prompt is the way on. */
        private fun pairingStatus(prompt: PairingPrompt): Status =
            if (prompt == PairingPrompt.AcceptOnTV) Status.AcceptOnTv else Status.Pairing

        private fun failure(error: TVError): ConnectionChip = when (RemoteIssue.of(error)) {
            RemoteIssue.PausedRemotely -> ConnectionChip(Status.Paused, null)
            RemoteIssue.PairingLost -> ConnectionChip(Status.Failed, Action.PairAgain)
            RemoteIssue.Unreachable, RemoteIssue.UnansweredPrompt, RemoteIssue.UnexpectedReply, null ->
                ConnectionChip(Status.Failed, Action.Reconnect)
            RemoteIssue.Unsupported, RemoteIssue.LimitedMode, RemoteIssue.CertificateChanged,
            RemoteIssue.UntrustedHost,
            -> ConnectionChip(Status.Failed, Action.Troubleshoot)
        }
    }
}

/** The error of a failed connection. */
internal val ConnectionState.failure: TVError?
    get() = (this as? ConnectionState.Failed)?.error
