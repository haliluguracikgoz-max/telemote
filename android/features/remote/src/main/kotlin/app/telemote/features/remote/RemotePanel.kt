// Ported from ios/Packages/Features/Sources/RemoteFeature/RemotePanel.swift.
package app.telemote.features.remote

import app.telemote.core.TVProtocol

/** The button the TV's own prompt asks the user to choose. */
enum class TVPromptButton {
    /** Samsung's prompt. */
    Allow,

    /** LG's prompt, and the wording for any other TV. */
    Accept,
    ;

    companion object {
        fun of(tvProtocol: TVProtocol): TVPromptButton = if (tvProtocol == TVProtocol.SamsungTizen) Allow else Accept
    }
}

/** What the remote shows in place of its controls while they cannot be used. */
sealed interface RemotePanel {
    /**
     * No controls are known yet: the first connection to a TV the app knows nothing about, or a pairing
     * code being entered on the pairing screen.
     */
    data object Connecting : RemotePanel

    /** The TV is off or asleep. [canWake]: this phone can turn it on. */
    data class Asleep(val canWake: Boolean) : RemotePanel

    /**
     * Reconnecting and waiting for the TV to answer: it may show its own prompt asking whether to allow
     * this phone, or nothing at all while it is slow. The text names the button to choose if it asks;
     * once the user chooses it on the TV, the connection completes (#21).
     */
    data class AcceptOnTv(val button: TVPromptButton) : RemotePanel

    /** The TV explicitly refused this phone's stored pairing: pair again. */
    data object PairingLost : RemotePanel

    /** Control of this kind of TV is paused remotely. */
    data object Paused : RemotePanel

    /**
     * The TV is on this network (it announces itself) but does not answer this phone (#28). Only
     * restarting the TV helps, and the text says how; the session then connects by itself.
     */
    data object Unreachable : RemotePanel

    /**
     * No one answered the TV's prompt in time ([app.telemote.core.TVError.PairingTimedOut]): Try Again
     * makes the TV ask once more, and the text names the button to choose on it.
     */
    data class UnansweredPrompt(val button: TVPromptButton) : RemotePanel

    /**
     * Another problem: its explanation, then the troubleshooting center, or Try Again when trying again
     * may work.
     */
    data class Problem(val issue: RemoteIssue) : RemotePanel

    /** The panel's main button ([RemoteViewModel.performPanelAction]). */
    val action: ConnectionChip.Action?
        get() = when (this) {
            Connecting, is AcceptOnTv, Paused -> null
            is Asleep -> if (canWake) ConnectionChip.Action.Wake else ConnectionChip.Action.Reconnect
            PairingLost -> ConnectionChip.Action.PairAgain
            Unreachable, is UnansweredPrompt -> ConnectionChip.Action.Reconnect
            is Problem -> if (issue.retries) ConnectionChip.Action.Reconnect else ConnectionChip.Action.Troubleshoot
        }

    /** The panel also offers the troubleshooting center ([RemoteViewModel.troubleshoot]). */
    val offersHelp: Boolean
        get() = when (this) {
            is Asleep, is AcceptOnTv, PairingLost, Unreachable, is UnansweredPrompt -> true
            is Problem -> issue.retries
            Connecting, Paused -> false
        }
}
