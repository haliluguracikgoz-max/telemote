package app.telemote.protocols.androidtv

import app.telemote.core.RemoteKey

/**
 * Android key codes (`KEYCODE_*`) that the TV's Remote Service injects: the 68 codes of AOSP
 * `TvKeys.h` (§7.4). The TV drops any other code, so keys without one here (exit, input, previous
 * channel, discrete power on and off) are never offered.
 */
internal object AndroidKeyCode {
    const val POWER: Int = 26
    const val ENTER: Int = 66
    const val DELETE: Int = 67

    /** The TV's sound. `KEYCODE_MUTE` (91) is the microphone mute in Android. */
    const val VOLUME_MUTE: Int = 164

    /** Every key the TV can inject. */
    val supportedKeys: Set<RemoteKey> = RemoteKey.entries.filterTo(LinkedHashSet()) { code(it) != null }

    /** The key code for [key], or null when the TV cannot inject it. */
    fun code(key: RemoteKey): Int? = when (key) {
        RemoteKey.Up -> 19
        RemoteKey.Down -> 20
        RemoteKey.Left -> 21
        RemoteKey.Right -> 22
        RemoteKey.Select -> 23
        RemoteKey.Back -> 4
        RemoteKey.Home -> 3
        RemoteKey.Menu -> 82
        RemoteKey.Info -> 165
        RemoteKey.Guide -> 172
        RemoteKey.VolumeUp -> 24
        RemoteKey.VolumeDown -> 25
        RemoteKey.Mute -> VOLUME_MUTE
        RemoteKey.ChannelUp -> 166
        RemoteKey.ChannelDown -> 167
        RemoteKey.Power -> POWER
        RemoteKey.Digit0 -> 7
        RemoteKey.Digit1 -> 8
        RemoteKey.Digit2 -> 9
        RemoteKey.Digit3 -> 10
        RemoteKey.Digit4 -> 11
        RemoteKey.Digit5 -> 12
        RemoteKey.Digit6 -> 13
        RemoteKey.Digit7 -> 14
        RemoteKey.Digit8 -> 15
        RemoteKey.Digit9 -> 16
        RemoteKey.Play -> 126
        RemoteKey.Pause -> 127
        RemoteKey.PlayPause -> 85
        RemoteKey.Stop -> 86
        RemoteKey.Rewind -> 89
        RemoteKey.FastForward -> 90
        RemoteKey.SkipBackward -> 88
        RemoteKey.SkipForward -> 87
        RemoteKey.Record -> 130
        RemoteKey.Red -> 183
        RemoteKey.Green -> 184
        RemoteKey.Yellow -> 185
        RemoteKey.Blue -> 186
        RemoteKey.Search -> 84
        RemoteKey.Captions -> 175
        RemoteKey.Settings -> 176
        RemoteKey.ButtonA -> 96
        RemoteKey.ButtonB -> 97
        RemoteKey.ButtonX -> 99
        RemoteKey.ButtonY -> 100
        RemoteKey.Exit, RemoteKey.PreviousChannel, RemoteKey.PowerOff, RemoteKey.PowerOn, RemoteKey.Input -> null
    }
}
