package app.telemote.platform

import android.os.Build

/**
 * The name this remote shows on a TV while pairing and in the TV's list of connected devices, such
 * as "Telemote (Pixel 9)". Protocols send it as plain data, so it is not localized, and it stays
 * printable ASCII because some TVs garble anything else. It never contains the user's own device
 * name (Settings > About phone), only the model. A port of the iOS `ClientName`.
 */
object ClientName {
    /** Longer names are cut: some TVs truncate or reject them. */
    const val MAXIMUM_LENGTH: Int = 40

    /** "<app> (<model>)", reduced to printable ASCII and [MAXIMUM_LENGTH] characters. */
    fun make(appName: String, deviceModel: String): String {
        val app = printableAscii(appName)
        val model = printableAscii(deviceModel)
        val name = when {
            app.isNotEmpty() && model.isNotEmpty() -> "$app ($model)"
            app.isNotEmpty() -> app
            else -> model
        }
        return name.take(MAXIMUM_LENGTH)
    }

    /** The name for this device, from its model ("Pixel 9"). */
    fun current(appName: String): String = make(appName, Build.MODEL.orEmpty())

    private fun printableAscii(text: String): String {
        val kept = text.filter { it.code in 0x20..0x7E }
        return kept.replace(Regex(" {2,}"), " ").trim()
    }
}
