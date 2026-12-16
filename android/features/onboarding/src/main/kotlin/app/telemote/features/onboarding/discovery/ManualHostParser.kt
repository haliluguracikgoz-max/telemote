package app.telemote.features.onboarding.discovery

import app.telemote.discovery.ManualAddress
import app.telemote.discovery.ManualAddressError
import app.telemote.discovery.ManualAddressResult

/** A TV address the user typed, normalized. */
data class ManualHost(
    /** The literal to connect to, for example `192.168.1.20` or `fe80::1%wlan0`. */
    val address: String,
    val family: Family,
) {
    enum class Family { IPv4, IPv6 }
}

/** Why a typed address cannot be a TV on the local network. */
enum class ManualHostError {
    /** Nothing typed. */
    Empty,

    /** Not an IPv4 or IPv6 address. */
    InvalidFormat,

    /**
     * A valid address outside the local network: the public internet or carrier NAT. TVs are only
     * paired on private, link-local and unique-local addresses (TOFU pinning rule).
     */
    NotLocal,

    /** An address no TV can have: unspecified, broadcast, multicast, reserved or loopback. */
    Reserved,
}

/** What [ManualHostParser.parse] made of the text. */
sealed interface ManualHostParseResult {
    data class Valid(val host: ManualHost) : ManualHostParseResult

    data class Invalid(val error: ManualHostError) : ManualHostParseResult
}

/**
 * Turns what the user typed into an IP literal. Keyboards type the decimal separator of the language
 * (`,` in French, Spanish and Turkish, `٫` in Arabic) and digits of any script, so both are accepted;
 * host names are not, because TV pairing needs an address it can trust.
 *
 * The address rules are discovery's [ManualAddress], so every address this field accepts is one
 * `DiscoveryService.identify` accepts too.
 */
object ManualHostParser {
    /** The example address shown in the field and in the format error. */
    const val EXAMPLE = "192.168.1.20"

    private val separators = setOf(','.code, 0x066B, 0xFF0E, 0x3002)
    private const val MAXIMUM_LENGTH = 64

    fun parse(input: String, allowsLoopback: Boolean = false): ManualHostParseResult {
        val text = withoutLeadingZeros(normalized(input))
        if (text.isEmpty()) return ManualHostParseResult.Invalid(ManualHostError.Empty)
        if (text.length > MAXIMUM_LENGTH || !hasOnlyAddressCharacters(text)) {
            return ManualHostParseResult.Invalid(ManualHostError.InvalidFormat)
        }
        return when (val checked = ManualAddress.parse(text, allowsLoopback)) {
            is ManualAddressResult.Accepted -> {
                val family = if (checked.address.isIPv6) ManualHost.Family.IPv6 else ManualHost.Family.IPv4
                ManualHostParseResult.Valid(ManualHost(checked.address.host, family))
            }
            is ManualAddressResult.Refused -> ManualHostParseResult.Invalid(error(checked.error))
        }
    }

    private fun error(error: ManualAddressError): ManualHostError = when (error) {
        ManualAddressError.Empty -> ManualHostError.Empty
        ManualAddressError.InvalidFormat -> ManualHostError.InvalidFormat
        ManualAddressError.NotLocal -> ManualHostError.NotLocal
        ManualAddressError.Reserved -> ManualHostError.Reserved
    }

    /**
     * Drops whitespace, maps decimal digits of any script to ASCII and the decimal separators of
     * keyboards to `.`.
     */
    fun normalized(input: String): String {
        val result = StringBuilder(input.length)
        var index = 0
        while (index < input.length) {
            val codePoint = input.codePointAt(index)
            index += Character.charCount(codePoint)
            val digit = asciiDigit(codePoint)
            when {
                Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) -> Unit
                digit != null -> result.append(digit)
                codePoint in separators -> result.append('.')
                else -> result.appendCodePoint(codePoint)
            }
        }
        return result.toString()
    }

    private fun asciiDigit(codePoint: Int): Char? {
        if (Character.getType(codePoint) != Character.DECIMAL_DIGIT_NUMBER.toInt()) return null
        val value = Character.digit(codePoint, 10)
        return if (value in 0..9) '0' + value else null
    }

    /**
     * TV network menus often show each part of the address in a three-digit box (`192.168.001.020`),
     * so padded parts of a dotted quad are read as decimal, which is what people mean, never as octal.
     */
    private fun withoutLeadingZeros(text: String): String {
        val parts = text.split(".")
        if (parts.size != 4 || !parts.all(::isDecimalPart)) return text
        return parts.joinToString(".") { part -> part.trimStart('0').ifEmpty { "0" } }
    }

    private fun isDecimalPart(part: String): Boolean = part.length in 1..3 && part.all { it in '0'..'9' }

    /**
     * Hex digits, `.`, `:` and brackets before the zone: a sign (`fe80::+1`) or any other character
     * is refused here, whatever a later reader would make of it.
     */
    private fun hasOnlyAddressCharacters(text: String): Boolean =
        text.substringBefore('%').all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it in ".:[]" }
}
