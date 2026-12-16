// Ported from ios/Packages/Protocols/Sources/RokuECP/ECPFeatures.swift.
package app.telemote.protocols.roku

import app.telemote.core.Capability
import app.telemote.core.RemoteKey

/**
 * Roku key names for the canonical keys (docs/protocols/roku.md section 5.10). Keys Roku does not
 * have stay unmapped: there is no number pad, no colour key, no Pause (`Play` toggles), no Stop.
 * [RemoteKey.Power] has no name of its own: the controller sends `PowerOn` or `PowerOff`.
 * `Search` is left out on purpose: it is Roku Voice's hold-to-talk key, and the phone has no
 * microphone path to the TV, so the button could not work. There is no generic input key either:
 * inputs are launched (`launch/tvinput.*`, section 5.11).
 */
internal object EcpKeyMap {
    fun name(key: RemoteKey): String? = when (key) {
        RemoteKey.Up -> "Up"
        RemoteKey.Down -> "Down"
        RemoteKey.Left -> "Left"
        RemoteKey.Right -> "Right"
        RemoteKey.Select -> "Select"
        RemoteKey.Back -> "Back"
        RemoteKey.Home -> "Home"
        RemoteKey.Info -> "Info"
        RemoteKey.PlayPause -> "Play"
        RemoteKey.Rewind -> "Rev"
        RemoteKey.FastForward -> "Fwd"
        RemoteKey.SkipBackward -> "InstantReplay"
        RemoteKey.VolumeUp -> "VolumeUp"
        RemoteKey.VolumeDown -> "VolumeDown"
        RemoteKey.Mute -> "VolumeMute"
        RemoteKey.ChannelUp -> "ChannelUp"
        RemoteKey.ChannelDown -> "ChannelDown"
        RemoteKey.PowerOff -> "PowerOff"
        RemoteKey.PowerOn -> "PowerOn"
        else -> null
    }
}

/**
 * What a connected Roku supports, from device-info, the app list and the channel list
 * (docs/protocols/roku.md section 8). Never assumed: a control appears only when the device says it
 * can work.
 *
 * @param apps the app list, null when it could not be read (no launcher then).
 * @param channels the channel list of a Roku TV, null when not read.
 */
internal class EcpFeatures(deviceInfo: RokuDeviceInfo, apps: List<RokuApp>?, channels: List<RokuTVChannel>?) {
    val capabilities: Set<Capability>
    val supportedKeys: Set<RemoteKey>
    val holdableKeys: Set<RemoteKey>

    init {
        val found = LinkedHashSet<Capability>()
        val keys = LinkedHashSet<RemoteKey>()
        fun add(newCapabilities: Set<Capability>, newKeys: Set<RemoteKey> = emptySet()) {
            found.addAll(newCapabilities)
            keys.addAll(newKeys)
        }
        add(
            setOf(Capability.Dpad, Capability.Touchpad, Capability.MediaTransport, Capability.Keyboard),
            NAVIGATION_KEYS + TRANSPORT_KEYS,
        )
        // Roku TVs act themselves; players only through HDMI-CEC, when the OS 15.0 flags say so.
        if (deviceInfo.isTv || deviceInfo.supportsAudioVolumeControl == true) {
            add(setOf(Capability.Volume, Capability.Mute), VOLUME_KEYS)
        }
        if (deviceInfo.isTv || deviceInfo.supportsTvPowerControl == true) {
            add(setOf(Capability.Power, Capability.PowerOn), POWER_KEYS)
        }
        if (apps != null) {
            add(setOf(Capability.AppList, Capability.AppLaunch, Capability.AppIcons, Capability.DeepLink))
            if (deviceInfo.isTv && apps.any { it.isInput }) {
                add(setOf(Capability.InputList, Capability.InputSwitch))
            }
            if (deviceInfo.isTv && apps.any { it.id == TUNER_ID }) {
                add(setOf(Capability.Channel), CHANNEL_KEYS)
            }
        }
        if (deviceInfo.isTv && channels != null && channels.any { !it.userHidden }) {
            add(setOf(Capability.ChannelList))
        }
        capabilities = found
        supportedKeys = keys
        holdableKeys = keys.intersect(HOLD_KEYS)
    }

    companion object {
        /** The Live TV input of Roku TVs; channel commands go through it. */
        const val TUNER_ID: String = "tvinput.dtv"

        /** The prefix of every input id (`tvinput.hdmi1`, `tvinput.dtv`). */
        const val INPUT_PREFIX: String = "tvinput."

        val NAVIGATION_KEYS: Set<RemoteKey> = setOf(
            RemoteKey.Up,
            RemoteKey.Down,
            RemoteKey.Left,
            RemoteKey.Right,
            RemoteKey.Select,
            RemoteKey.Back,
            RemoteKey.Home,
            RemoteKey.Info,
        )
        val TRANSPORT_KEYS: Set<RemoteKey> =
            setOf(RemoteKey.PlayPause, RemoteKey.Rewind, RemoteKey.FastForward, RemoteKey.SkipBackward)
        val VOLUME_KEYS: Set<RemoteKey> = setOf(RemoteKey.VolumeUp, RemoteKey.VolumeDown, RemoteKey.Mute)
        val POWER_KEYS: Set<RemoteKey> = setOf(RemoteKey.Power, RemoteKey.PowerOff, RemoteKey.PowerOn)
        val CHANNEL_KEYS: Set<RemoteKey> = setOf(RemoteKey.ChannelUp, RemoteKey.ChannelDown)

        /** Keys Roku repeats while held between `keydown` and `keyup`, like its own remote. */
        val HOLD_KEYS: Set<RemoteKey> = setOf(
            RemoteKey.Up,
            RemoteKey.Down,
            RemoteKey.Left,
            RemoteKey.Right,
            RemoteKey.VolumeUp,
            RemoteKey.VolumeDown,
            RemoteKey.ChannelUp,
            RemoteKey.ChannelDown,
            RemoteKey.Rewind,
            RemoteKey.FastForward,
        )

        /**
         * [appId] when it names an input of a TV that lists inputs ([Capability.InputList]); null for
         * an app, the home screen or a player. Feeds `ControllerState.currentInputId`.
         */
        fun inputId(appId: String?, capabilities: Set<Capability>): String? =
            appId?.takeIf { it.startsWith(INPUT_PREFIX) && Capability.InputList in capabilities }
    }
}
