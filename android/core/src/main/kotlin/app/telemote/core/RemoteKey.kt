// CEO contract (ADR 0005), ported from ios/Packages/RemoteCore/Sources/RemoteCore/RemoteKey.swift.
// Propose changes through the CEO session.
package app.telemote.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Canonical remote keys. Each adapter maps the keys its TV supports to protocol key codes and lists
 * them in [ControllerState.supportedKeys]. Serial names match the iOS raw values.
 */
@Serializable
enum class RemoteKey {
    // Navigation
    @SerialName("up") Up,
    @SerialName("down") Down,
    @SerialName("left") Left,
    @SerialName("right") Right,
    @SerialName("select") Select,
    @SerialName("back") Back,
    @SerialName("home") Home,
    @SerialName("menu") Menu,
    @SerialName("exit") Exit,
    @SerialName("info") Info,
    @SerialName("guide") Guide,

    // Volume and channels
    @SerialName("volumeUp") VolumeUp,
    @SerialName("volumeDown") VolumeDown,
    @SerialName("mute") Mute,
    @SerialName("channelUp") ChannelUp,
    @SerialName("channelDown") ChannelDown,
    @SerialName("previousChannel") PreviousChannel,

    // Power
    @SerialName("power") Power,
    @SerialName("powerOff") PowerOff,
    @SerialName("powerOn") PowerOn,

    // Number pad
    @SerialName("digit0") Digit0,
    @SerialName("digit1") Digit1,
    @SerialName("digit2") Digit2,
    @SerialName("digit3") Digit3,
    @SerialName("digit4") Digit4,
    @SerialName("digit5") Digit5,
    @SerialName("digit6") Digit6,
    @SerialName("digit7") Digit7,
    @SerialName("digit8") Digit8,
    @SerialName("digit9") Digit9,

    // Media transport
    @SerialName("play") Play,
    @SerialName("pause") Pause,
    @SerialName("playPause") PlayPause,
    @SerialName("stop") Stop,
    @SerialName("rewind") Rewind,
    @SerialName("fastForward") FastForward,
    @SerialName("skipBackward") SkipBackward,
    @SerialName("skipForward") SkipForward,
    @SerialName("record") Record,

    // Colour keys
    @SerialName("red") Red,
    @SerialName("green") Green,
    @SerialName("yellow") Yellow,
    @SerialName("blue") Blue,

    // Other
    @SerialName("input") Input,
    @SerialName("search") Search,
    @SerialName("captions") Captions,
    @SerialName("settings") Settings,

    // Game pad
    @SerialName("buttonA") ButtonA,
    @SerialName("buttonB") ButtonB,
    @SerialName("buttonX") ButtonX,
    @SerialName("buttonY") ButtonY,
    ;

    /**
     * Keys that repeat while held: the command engine emulates holding them with repeated taps on
     * TVs without native press-and-hold.
     */
    val repeatsWhileHeld: Boolean
        get() = when (this) {
            Up, Down, Left, Right, VolumeUp, VolumeDown, ChannelUp, ChannelDown, Rewind, FastForward -> true
            else -> false
        }

    companion object {
        private val DIGITS = listOf(Digit0, Digit1, Digit2, Digit3, Digit4, Digit5, Digit6, Digit7, Digit8, Digit9)

        /** The number-pad key for a digit from 0 to 9. */
        fun digit(value: Int): RemoteKey? = DIGITS.getOrNull(value)
    }
}

/** How a key is pressed. */
@Serializable
enum class KeyAction {
    /** Press and release. */
    @SerialName("tap") Tap,

    /** Start of a long press (only for keys in [ControllerState.holdableKeys]). */
    @SerialName("down") Down,

    /** End of a long press. */
    @SerialName("up") Up,
}
