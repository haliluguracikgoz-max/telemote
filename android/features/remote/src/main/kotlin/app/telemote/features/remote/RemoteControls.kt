// Ported from ios/Packages/Features/Sources/RemoteFeature/RemoteControls.swift.
package app.telemote.features.remote

import app.telemote.core.Capability
import app.telemote.core.RemoteKey

/**
 * Which controls the remote screen shows. They come from the keys the TV accepts
 * ([app.telemote.core.ControllerState.supportedKeys], or [app.telemote.core.TVDevice.supportedKeys]
 * before the TV reports them) and, for the Source key, from the capabilities it reports.
 *
 * The UI is capability-driven: it never shows a disabled or broken control. A group appears only when
 * the TV accepts all of its keys: all four arrows, both volume keys, all ten digits.
 */
@ConsistentCopyVisibility
data class RemoteControls private constructor(
    /** What the power button sends: [RemoteKey.Power] (toggle) when the TV accepts it, else [RemoteKey.PowerOff]. */
    val powerKey: RemoteKey?,
    /** The four arrows. */
    val hasDPad: Boolean,
    /** OK, in the middle of the D-pad. */
    val hasSelect: Boolean,
    /** Back, Home and Menu, in that order, as far as the TV accepts them. */
    val navigationKeys: List<RemoteKey>,
    val hasVolume: Boolean,
    val hasMute: Boolean,
    val hasChannel: Boolean,
    val hasNumberPad: Boolean,
    val hasPreviousChannel: Boolean,
    /** The main transport row in physical order: rewind, play/pause (or play and pause), fast forward. */
    val transportKeys: List<RemoteKey>,
    /** The smaller transport row: skip back, stop, record, skip forward. */
    val secondaryTransportKeys: List<RemoteKey>,
    /** The Source key (#27): the TV's own Source key, or the list of its inputs. */
    val source: SourceButton?,
    /** Every key a visible control sends. Presses of other keys are ignored. */
    val visibleKeys: Set<RemoteKey>,
) {
    /** Whether a visible control sends [key]. */
    fun shows(key: RemoteKey): Boolean = key in visibleKeys

    /** True when the TV reported nothing the remote can show. */
    val isEmpty: Boolean get() = visibleKeys.isEmpty()

    companion object {
        // Before EMPTY, which needs them while the companion initializes.
        private val ARROWS = setOf(RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Right)
        private val DIGITS: Set<RemoteKey> = (0..9).mapNotNull { RemoteKey.digit(it) }.toSet()

        /** No controls at all. */
        val EMPTY: RemoteControls = invoke(emptySet())

        /** The controls for a TV that accepts [keys] and reports [capabilities]. */
        operator fun invoke(keys: Set<RemoteKey>, capabilities: Set<Capability> = emptySet()): RemoteControls {
            val powerKey = when {
                RemoteKey.Power in keys -> RemoteKey.Power
                RemoteKey.PowerOff in keys -> RemoteKey.PowerOff
                else -> null
            }
            val hasDPad = keys.containsAll(ARROWS)
            val hasSelect = RemoteKey.Select in keys
            val navigationKeys = listOf(RemoteKey.Back, RemoteKey.Home, RemoteKey.Menu).filter { it in keys }
            val hasVolume = keys.containsAll(listOf(RemoteKey.VolumeUp, RemoteKey.VolumeDown))
            val hasMute = RemoteKey.Mute in keys
            val hasChannel = keys.containsAll(listOf(RemoteKey.ChannelUp, RemoteKey.ChannelDown))
            val hasNumberPad = DIGITS.size == 10 && keys.containsAll(DIGITS)
            val hasPreviousChannel = RemoteKey.PreviousChannel in keys
            val transport = buildList {
                if (RemoteKey.Rewind in keys) add(RemoteKey.Rewind)
                if (RemoteKey.PlayPause in keys) {
                    add(RemoteKey.PlayPause)
                } else {
                    addAll(listOf(RemoteKey.Play, RemoteKey.Pause).filter { it in keys })
                }
                if (RemoteKey.FastForward in keys) add(RemoteKey.FastForward)
            }
            val secondaryTransport =
                listOf(RemoteKey.SkipBackward, RemoteKey.Stop, RemoteKey.Record, RemoteKey.SkipForward).filter { it in keys }

            val visible = (navigationKeys + transport + secondaryTransport).toMutableSet()
            powerKey?.let(visible::add)
            val groups = listOf(
                hasDPad to ARROWS,
                hasSelect to setOf(RemoteKey.Select),
                hasVolume to setOf(RemoteKey.VolumeUp, RemoteKey.VolumeDown),
                hasMute to setOf(RemoteKey.Mute),
                hasChannel to setOf(RemoteKey.ChannelUp, RemoteKey.ChannelDown),
                hasNumberPad to DIGITS,
                hasPreviousChannel to setOf(RemoteKey.PreviousChannel),
                // The Source key sends it, or the input list offers it for the TV's own menu.
                (RemoteKey.Input in keys) to setOf(RemoteKey.Input),
            )
            for ((isShown, groupKeys) in groups) {
                if (isShown) visible += groupKeys
            }
            return RemoteControls(
                powerKey = powerKey,
                hasDPad = hasDPad,
                hasSelect = hasSelect,
                navigationKeys = navigationKeys,
                hasVolume = hasVolume,
                hasMute = hasMute,
                hasChannel = hasChannel,
                hasNumberPad = hasNumberPad,
                hasPreviousChannel = hasPreviousChannel,
                transportKeys = transport,
                secondaryTransportKeys = secondaryTransport,
                source = SourceButton.of(keys, capabilities),
                visibleKeys = visible,
            )
        }

        /**
         * Keys a TV with these stored capabilities ([app.telemote.core.TVDevice.capabilities]) is
         * expected to accept. They draw a saved TV's remote at once at launch, before it reconnects;
         * the live key list replaces them as soon as the TV reports one.
         */
        fun impliedKeys(capabilities: Set<Capability>): Set<RemoteKey> = buildSet {
            if (Capability.Dpad in capabilities) {
                addAll(ARROWS + listOf(RemoteKey.Select, RemoteKey.Back, RemoteKey.Home))
            }
            if (Capability.Volume in capabilities) addAll(listOf(RemoteKey.VolumeUp, RemoteKey.VolumeDown))
            if (Capability.Mute in capabilities) add(RemoteKey.Mute)
            if (Capability.Channel in capabilities) addAll(listOf(RemoteKey.ChannelUp, RemoteKey.ChannelDown))
            if (Capability.NumberPad in capabilities) addAll(DIGITS)
            if (Capability.MediaTransport in capabilities) {
                addAll(listOf(RemoteKey.Rewind, RemoteKey.PlayPause, RemoteKey.FastForward))
            }
            if (Capability.Power in capabilities) add(RemoteKey.Power)
        }
    }
}

/** How a key reacts to a press, decided from the key and the TV. */
enum class PressBehavior {
    /**
     * Sent once when the press completes (the finger lifts on the key), like a standard button;
     * sliding off cancels it. Home, digits, play/pause, and power always.
     */
    Tap,

    /**
     * Pressed the moment the finger lands and released when it lifts: the engine sends one tap at
     * once, then repeats while held (or holds natively). Arrows, volume, channels, rewind and fast
     * forward.
     */
    Repeating,

    /**
     * A tap when released before [RemoteTiming.longPressDelay], else a native long press that lasts
     * until the finger lifts (keys in [app.telemote.core.ControllerState.holdableKeys], such as OK on
     * Android TV).
     */
    LongPress,
    ;

    companion object {
        fun of(key: RemoteKey, holdableKeys: Set<RemoteKey>): PressBehavior = when {
            key.repeatsWhileHeld -> Repeating
            key in holdableKeys && !key.isPowerKey -> LongPress
            else -> Tap
        }
    }
}

/** Power keys act on a completed tap only: sliding off the button never switches the TV off. */
internal val RemoteKey.isPowerKey: Boolean
    get() = this == RemoteKey.Power || this == RemoteKey.PowerOff || this == RemoteKey.PowerOn
