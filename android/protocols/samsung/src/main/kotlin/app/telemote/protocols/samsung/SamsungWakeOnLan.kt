package app.telemote.protocols.samsung

import app.telemote.core.MacAddress
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Wake-on-LAN for Samsung TVs (docs/protocols/samsung.md §6, `wol-magic-packet.json`): the magic
 * packet (`WakeOnLan.magicPacket`) to UDP ports 9 and 7 of the TV's last address, three times 100 ms
 * apart.
 */
internal object SamsungWakeOnLan {
    const val REPEAT_COUNT: Int = 3
    val INTERVAL: Duration = 100.milliseconds

    /**
     * Parses `aa:bb:cc:dd:ee:ff`, `aa-bb-cc-dd-ee-ff` or `aabbccddeeff` (one kind of separator, any
     * case, surrounding whitespace ignored). All-zero and broadcast addresses are rejected.
     */
    fun parseMac(text: String): MacAddress? {
        val trimmed = SamsungText.trimWhitespace(text)
        val separator: Char? = when (trimmed.length) {
            12 -> null
            17 -> trimmed[2].takeIf { it == ':' || it == '-' } ?: return null
            else -> return null
        }
        val step = if (separator == null) 2 else 3
        val octets = ByteArray(6)
        for (index in 0 until 6) {
            val start = index * step
            if (separator != null && index > 0 && trimmed[start - 1] != separator) return null
            val high = hexValue(trimmed[start]) ?: return null
            val low = hexValue(trimmed[start + 1]) ?: return null
            octets[index] = ((high shl 4) or low).toByte()
        }
        if (octets.all { it == 0x00.toByte() } || octets.all { it == 0xFF.toByte() }) return null
        return MacAddress.of(octets)
    }

    private fun hexValue(char: Char): Int? = when (char) {
        in '0'..'9' -> char - '0'
        in 'a'..'f' -> char - 'a' + 10
        in 'A'..'F' -> char - 'A' + 10
        else -> null
    }
}
