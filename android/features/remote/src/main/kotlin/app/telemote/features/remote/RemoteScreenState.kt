// The observable half of ios/Packages/Features/Sources/RemoteFeature/RemoteScreenModel.swift (and
// its Panel and Source extensions): what the remote screen shows, as one immutable snapshot.
package app.telemote.features.remote

import app.telemote.core.Capability
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.PairingPrompt
import app.telemote.core.RemoteKey
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVInput

/** Everything the remote screen shows. [RemoteViewModel.state] publishes a new one on every change. */
data class RemoteScreenState(
    /** The TV this remote drives (its name may change while the screen is open). */
    val device: TVDevice,
    /** The latest snapshot from the TV. */
    val controller: ControllerState,
    /**
     * The controls to show, from the TV's live keys. Before it reports them, they come from the keys it
     * reported at its last connection ([TVDevice.supportedKeys]), so a known TV shows its remote at
     * once; for a TV never connected, from the keys its capabilities imply.
     */
    val controls: RemoteControls,
    /** The capabilities the TV reported last (they are empty while it is not connected). */
    val reportedCapabilities: Set<Capability>,
    /**
     * The message about the last failed command, until it times out or is dismissed. Show
     * [visibleToast]: some panels say it better.
     */
    val toast: RemoteToast? = null,
    /** Goes up by one for every failed command: play the error haptic when it changes. */
    val failureCount: Int = 0,
    /** Goes up by one when a held key becomes a long press: play a firm haptic when it changes. */
    val longPressCount: Int = 0,
    /** A wake the user asked for is in progress. */
    val isWaking: Boolean = false,
    /** A reconnect the user asked for is in progress. */
    val isReconnecting: Boolean = false,
    /** The number pad is shown in place of the D-pad ([RemoteLayout.NumberPadPlacement.SwapsWithDPad]). */
    val isNumberPadShown: Boolean = false,
    /** Toasts stay until they are dismissed (while TalkBack runs): see [RemoteViewModel.setKeepsToastsVisible]. */
    val keepsToastsVisible: Boolean = false,
    /**
     * The Source list while it shows (#27): present it as a sheet while it is not null, and call
     * [RemoteViewModel.closeSourceList] when the user dismisses the sheet.
     */
    val inputPicker: InputPicker? = null,
) {
    /** Whether the controls can reach the TV. */
    val availability: RemoteAvailability get() = RemoteAvailability.of(controller.connection)

    /** The TV can be woken: it supports power on and its MAC address is known (Wake-on-LAN). */
    val canWake: Boolean
        get() = device.macAddress != null &&
            (Capability.PowerOn in device.capabilities || Capability.PowerOn in reportedCapabilities)

    /** The connection chip. */
    val chip: ConnectionChip
        get() = ConnectionChip(controller.connection, canWake = canWake, isWaking = isWaking, isReconnecting = isReconnecting)

    /** The power button, when pressing it can do something now. */
    val powerButton: PowerButton?
        get() = when (availability) {
            RemoteAvailability.Ready -> controls.powerKey?.let { PowerButton.Key(it) }
            RemoteAvailability.Asleep -> if (canWake) PowerButton.Wake else null
            RemoteAvailability.Unavailable -> null
        }

    /** What to show in place of the controls, or null to show the controls. */
    val panel: RemotePanel?
        get() = when (val connection = controller.connection) {
            ConnectionState.Connected, ConnectionState.Connecting, is ConnectionState.Reconnecting,
            ConnectionState.Disconnected,
            -> if (controls.isEmpty) RemotePanel.Connecting else null
            ConnectionState.Asleep -> RemotePanel.Asleep(canWake)
            is ConnectionState.Pairing -> if (connection.prompt == PairingPrompt.AcceptOnTV) {
                RemotePanel.AcceptOnTv(TVPromptButton.of(device.tvProtocol))
            } else {
                // A code typed on the pairing screen, which is in front of the remote meanwhile.
                RemotePanel.Connecting
            }
            is ConnectionState.Failed -> if (connection.error == TVError.PairingTimedOut) {
                RemotePanel.UnansweredPrompt(TVPromptButton.of(device.tvProtocol))
            } else {
                panelFor(connection.error)
            }
        }

    /**
     * The toast to show. Beside the panel that says to restart the TV, the toast about the same failure
     * would contradict it ("Make sure it's on..."), so it stays hidden; [toast] still says what failed.
     */
    val visibleToast: RemoteToast?
        get() = if (panel == RemotePanel.Unreachable && toast?.issue == RemoteIssue.Unreachable) null else toast

    /** A wake or a reconnect the user asked for is running: show the panel's button as busy. */
    val isBusy: Boolean get() = isWaking || isReconnecting

    /** The Source key, while the controls show and pressing it can do something now. */
    val sourceButton: SourceButton?
        get() = if (availability == RemoteAvailability.Ready && panel == null) controls.source else null

    /** How [key] reacts to a press on this TV. */
    fun behavior(key: RemoteKey): PressBehavior = PressBehavior.of(key, controller.holdableKeys)

    /** Whether a press of [key] is sent now: it is shown and the TV can be reached. */
    fun canPress(key: RemoteKey): Boolean = availability == RemoteAvailability.Ready && controls.shows(key)

    /**
     * Whether [input] is the source the TV shows now ([ControllerState.currentInputId]), which the list
     * marks. None is while the TV does not say, or while an app is in front.
     */
    fun isCurrent(input: TVInput): Boolean = input.id == controller.currentInputId

    private fun panelFor(error: TVError): RemotePanel = when (val issue = RemoteIssue.of(error)) {
        RemoteIssue.PausedRemotely -> RemotePanel.Paused
        RemoteIssue.PairingLost -> RemotePanel.PairingLost
        // The session says Unreachable of a TV it knows to be on this network. The other errors of a TV
        // that gives no answer do not say that, so they do not ask for a restart.
        RemoteIssue.Unreachable ->
            if (error == TVError.Unreachable) RemotePanel.Unreachable else RemotePanel.Problem(issue)
        null -> RemotePanel.Problem(RemoteIssue.Unreachable)
        else -> RemotePanel.Problem(issue)
    }
}
