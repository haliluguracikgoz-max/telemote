// Ported from the helpers in ios/Packages/Discovery/Tests/DiscoveryTests/DiscoveryTests.swift and
// RandomInputTests.swift (Guarantees).
package app.telemote.discovery

import kotlin.random.Random

/** SplitMix64: the same sequence on every run, so seeded fuzz tests repeat exactly. */
class SeededGenerator(seed: Long) : Random() {
    private var state = seed

    fun nextRaw(): Long {
        state += GOLDEN_GAMMA
        var value = state
        value = (value xor (value ushr 30)) * MIX_1
        value = (value xor (value ushr 27)) * MIX_2
        return value xor (value ushr 31)
    }

    override fun nextBits(bitCount: Int): Int =
        if (bitCount == 0) 0 else (nextRaw() ushr (64 - bitCount)).toInt()

    private companion object {
        val GOLDEN_GAMMA = 0x9E37_79B9_7F4A_7C15uL.toLong()
        val MIX_1 = 0xBF58_476D_1CE4_E5B9uL.toLong()
        val MIX_2 = 0x94D0_49BB_1331_11EBuL.toLong()
    }
}

fun <T> List<T>.pick(random: Random): T = this[random.nextInt(size)]

/** What the parsers promise about what they accept. */
internal object Guarantees {
    /** A UUID as `HardwareId.uuidValue` returns it: 8 to 64 lower-case hex digits and dashes. */
    fun isCanonicalUuid(text: String): Boolean = text.length in 8..64 && text.all { it in "0123456789abcdef-" }

    /** Text as `DisplayText.clean` returns it: not empty, capped, no control, bidi or lone surrogate. */
    fun isDisplaySafe(text: String, maximumLength: Int = 100): Boolean {
        if (text.isEmpty() || UnicodeText.characterCount(text) > maximumLength) return false
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            index += Character.charCount(codePoint)
            if (Character.getType(codePoint) == Character.CONTROL.toInt()) return false
            if (UnicodeText.isBidiControl(codePoint) || codePoint in 0xD800..0xDFFF) return false
        }
        return true
    }

    fun isSafeName(name: RankedName?): Boolean = name == null || isDisplaySafe(name.text)

    /** A hardware id of a known kind with a lower-cased value. */
    fun isHardwareId(id: String): Boolean {
        val kind = listOf("uuid:", "serial:", "mac:", "bt:").firstOrNull { id.startsWith(it) } ?: return false
        val value = id.substring(kind.length)
        return value.isNotEmpty() && value == value.lowercase()
    }

    fun keepsGuarantees(info: SamsungDeviceInfo): Boolean {
        val texts = listOf(info.name to 100, info.modelName to 40, info.modelCode to 40, info.powerState to 20)
        for ((text, limit) in texts) {
            if (text != null && !isDisplaySafe(text, limit)) return false
        }
        val isYearValid = info.modelYear?.let { it in 2010..2099 } ?: true
        return isYearValid && (info.deviceUuid?.let(::isCanonicalUuid) ?: true)
    }

    /**
     * A host of the subnet of [address] ([netmask] when it is a prefix of /22 or longer, else the /22
     * that holds [address]), and never the network or broadcast address of that subnet.
     */
    fun isSweepable(host: String, address: IPv4Host, netmask: IPv4Host?): Boolean {
        val parsed = IPv4Host.parse(host) ?: return false
        if (netmask == null) return false
        val inverted = netmask.value.inv() and 0xFFFF_FFFFL
        val isPrefix = inverted and (inverted + 1) == 0L && java.lang.Long.bitCount(netmask.value) >= 22
        val mask = if (isPrefix) netmask.value else 0xFFFF_FC00L
        val network = address.value and mask
        val broadcast = network or (mask.inv() and 0xFFFF_FFFFL)
        return parsed.value and mask == network && parsed.value != network && parsed.value != broadcast
    }

    /** [text] with its ASCII digits written in the script whose zero is [zero]. */
    fun written(text: String, zero: Int): String {
        val out = StringBuilder()
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            index += Character.charCount(codePoint)
            val digit = codePoint - '0'.code
            out.appendCodePoint(if (digit in 0..9) zero + digit else codePoint)
        }
        return out.toString()
    }
}
