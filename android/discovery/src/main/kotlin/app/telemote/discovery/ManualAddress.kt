// Ported from ios/Packages/Discovery/Sources/Discovery/Manual/ManualAddress.swift.
package app.telemote.discovery

import app.telemote.transport.HostAddress

/** Why a typed address is refused. */
enum class ManualAddressError {
    Empty,

    /** Not an IPv4 or IPv6 literal. Host names are refused: pairing needs an address it can trust. */
    InvalidFormat,

    /** A public address: TVs are only reached on private, link-local and unique-local addresses. */
    NotLocal,

    /** An address no TV can have: unspecified, multicast, broadcast or (unless allowed) loopback. */
    Reserved,
}

/** What [ManualAddress.parse] made of the typed text. */
sealed interface ManualAddressResult {
    data class Accepted(val address: ManualAddress) : ManualAddressResult

    data class Refused(val error: ManualAddressError) : ManualAddressResult
}

/** A TV address the user typed, checked before anything is sent to it. */
class ManualAddress private constructor(
    /** The literal to connect to: a dotted quad, or a lower-cased IPv6 literal with its zone. */
    val host: String,
    val isIPv6: Boolean,
) {
    override fun equals(other: Any?): Boolean = other is ManualAddress && other.host == host && other.isIPv6 == isIPv6

    override fun hashCode(): Int = 31 * host.hashCode() + isIPv6.hashCode()

    override fun toString(): String = "ManualAddress(host=$host, isIPv6=$isIPv6)"

    companion object {
        /** Input longer than this (in UTF-8 bytes) is refused before it is read: no address comes close. */
        internal const val MAXIMUM_INPUT_BYTES = 1_024

        /** Longer normalized text is refused: an IPv6 literal with brackets and a zone fits in 74. */
        private const val MAXIMUM_LENGTH = 100

        /**
         * Checks typed text. Accepts surrounding whitespace, digits of any script, the decimal
         * separators number pads type (`,` and `٫`) and brackets around an IPv6 literal.
         * [allowsLoopback] also accepts `127.0.0.0/8` and `::1`.
         */
        fun parse(input: String, allowsLoopback: Boolean = false): ManualAddressResult {
            if (input.length > MAXIMUM_INPUT_BYTES || utf8Length(input) > MAXIMUM_INPUT_BYTES) {
                return ManualAddressResult.Refused(ManualAddressError.InvalidFormat)
            }
            val text = normalized(input)
            if (text.isEmpty()) return ManualAddressResult.Refused(ManualAddressError.Empty)
            if (text.codePointCount(0, text.length) > MAXIMUM_LENGTH) {
                return ManualAddressResult.Refused(ManualAddressError.InvalidFormat)
            }
            HostAddress.ipv4Octets(text)?.let { octets ->
                return ipv4Result(octets, allowsLoopback)
            }
            val bytes = if (text.contains(':')) HostAddress.ipv6Bytes(text) else null
            if (bytes == null || !hasValidZone(text)) {
                return ManualAddressResult.Refused(ManualAddressError.InvalidFormat)
            }
            if (bytes.subList(0, 10).all { it == 0 } && bytes[10] == 0xFF && bytes[11] == 0xFF) {
                return ipv4Result(bytes.subList(12, 16), allowsLoopback)
            }
            checkIPv6(bytes, allowsLoopback)?.let { return ManualAddressResult.Refused(it) }
            return ManualAddressResult.Accepted(ManualAddress(text.trim('[', ']').lowercase(), isIPv6 = true))
        }

        /** The address in [input], or null when [parse] refuses it. */
        fun parseOrNull(input: String, allowsLoopback: Boolean = false): ManualAddress? =
            (parse(input, allowsLoopback) as? ManualAddressResult.Accepted)?.address

        private fun ipv4Result(octets: List<Int>, allowsLoopback: Boolean): ManualAddressResult {
            checkIPv4(octets, allowsLoopback)?.let { return ManualAddressResult.Refused(it) }
            return ManualAddressResult.Accepted(ManualAddress(octets.joinToString("."), isIPv6 = false))
        }

        private fun checkIPv4(octets: List<Int>, allowsLoopback: Boolean): ManualAddressError? {
            val address = IPv4Host.of(octets) ?: return ManualAddressError.InvalidFormat
            return when {
                address.isLocalNetwork -> null
                address.isLoopback -> if (allowsLoopback) null else ManualAddressError.Reserved
                octets[0] == 0 || octets[0] >= 224 -> ManualAddressError.Reserved
                else -> ManualAddressError.NotLocal
            }
        }

        private fun checkIPv6(bytes: List<Int>, allowsLoopback: Boolean): ManualAddressError? {
            if (bytes.all { it == 0 } || bytes[0] == 0xFF) return ManualAddressError.Reserved
            if (bytes.subList(0, 15).all { it == 0 } && bytes[15] == 1) {
                return if (allowsLoopback) null else ManualAddressError.Reserved
            }
            val isLinkLocal = bytes[0] == 0xFE && (bytes[1] and 0xC0) == 0x80
            val isUniqueLocal = (bytes[0] and 0xFE) == 0xFC
            return if (isLinkLocal || isUniqueLocal) null else ManualAddressError.NotLocal
        }

        /**
         * Drops whitespace, writes digits of any script as ASCII digits and turns `,` and `٫` (the
         * Arabic decimal separator) into `.`.
         */
        private fun normalized(input: String): String {
            val result = StringBuilder(input.length)
            var index = 0
            while (index < input.length) {
                val codePoint = input.codePointAt(index)
                index += Character.charCount(codePoint)
                if (UnicodeText.isWhitespace(codePoint)) continue
                val digit = UnicodeText.decimalValue(codePoint)
                when {
                    digit != null -> result.append('0' + digit)
                    codePoint == ','.code || codePoint == ARABIC_DECIMAL_SEPARATOR -> result.append('.')
                    else -> result.appendCodePoint(codePoint)
                }
            }
            return result.toString()
        }

        /**
         * A zone (`%wlan0`, inside the brackets of `[fe80::1%wlan0]`) may only hold ASCII letters,
         * digits, `.`, `_` and `-`.
         */
        private fun hasValidZone(text: String): Boolean {
            val percent = text.indexOf('%')
            if (percent < 0) return true
            var zone = text.substring(percent + 1)
            if (text.startsWith("[") && zone.endsWith("]")) {
                zone = zone.dropLast(1)
            }
            return zone.length in 1..32 && zone.all { it.code < 128 && (it.isLetterOrDigit() || it in "._-") }
        }

        /** The UTF-8 size of [text] (a lone surrogate counts 3 bytes). */
        private fun utf8Length(text: String): Int {
            var bytes = 0
            var index = 0
            while (index < text.length) {
                val char = text[index]
                bytes += when {
                    char.code < 0x80 -> 1
                    char.code < 0x800 -> 2
                    char.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate() -> {
                        index += 1
                        4
                    }
                    else -> 3
                }
                index += 1
            }
            return bytes
        }

        private const val ARABIC_DECIMAL_SEPARATOR = 0x066B
    }
}
