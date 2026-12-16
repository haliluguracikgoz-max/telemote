package app.telemote.protocols.samsung

import app.telemote.core.RemoteKey

/**
 * [RemoteKey]s mapped to Samsung key names (docs/protocols/samsung.md §4.6, `keys.json`). Only keys
 * that two or more Tizen-era projects send ([V2]) are mapped, so the remote never shows a button the
 * TV may ignore. Key names come from MIT-licensed lists (samsung-tv-control, samsungctl).
 */
internal object SamsungKeys {
    const val POWER: String = "KEY_POWER"
    const val ENTER: String = "KEY_ENTER"

    /** The Samsung key name for [key], or null when the adapter does not send it. */
    fun code(key: RemoteKey): String? = when (key) {
        RemoteKey.Up -> "KEY_UP"
        RemoteKey.Down -> "KEY_DOWN"
        RemoteKey.Left -> "KEY_LEFT"
        RemoteKey.Right -> "KEY_RIGHT"
        RemoteKey.Select -> ENTER
        RemoteKey.Back -> "KEY_RETURN"
        RemoteKey.Home -> "KEY_HOME"
        RemoteKey.Menu -> "KEY_MENU"
        RemoteKey.Info -> "KEY_INFO"
        RemoteKey.Guide -> "KEY_GUIDE"
        RemoteKey.Input -> "KEY_SOURCE"
        RemoteKey.VolumeUp -> "KEY_VOLUP"
        RemoteKey.VolumeDown -> "KEY_VOLDOWN"
        RemoteKey.Mute -> "KEY_MUTE"
        RemoteKey.ChannelUp -> "KEY_CHUP"
        RemoteKey.ChannelDown -> "KEY_CHDOWN"
        RemoteKey.Power -> POWER
        RemoteKey.Play -> "KEY_PLAY"
        RemoteKey.Pause -> "KEY_PAUSE"
        RemoteKey.Rewind -> "KEY_REWIND"
        RemoteKey.FastForward -> "KEY_FF"
        else -> digitCode(key)
    }

    /** Every key the adapter sends. All of them accept Press and Release, so all are holdable. */
    val SUPPORTED: Set<RemoteKey> = RemoteKey.entries.filterTo(LinkedHashSet()) { code(it) != null }

    /** `KEY_0` ... `KEY_9` for the number pad. */
    private fun digitCode(key: RemoteKey): String? =
        (0..9).firstOrNull { RemoteKey.digit(it) == key }?.let { "KEY_$it" }
}
