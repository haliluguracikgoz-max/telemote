// Ported from ios/Packages/Discovery/Sources/Discovery/Support/Text.swift.
package app.telemote.discovery

import app.telemote.core.MacAddress
import java.net.URI
import java.net.URISyntaxException
import java.text.BreakIterator
import java.util.Locale

/** Byte values the parsers look for. */
internal object AsciiByte {
    const val TAB = 0x09
    const val LINE_FEED = 0x0A
    const val CARRIAGE_RETURN = 0x0D
    const val SPACE = 0x20
    const val DELETE = 0x7F

    /** True for printable ASCII and every byte of a multi-byte UTF-8 sequence, plus tab, CR and LF. */
    fun isTextByte(byte: Int): Boolean {
        if (byte == TAB || byte == LINE_FEED || byte == CARRIAGE_RETURN) return true
        return byte >= SPACE && byte != DELETE
    }
}

/** Unicode character properties the parsers need, the same on every Android version. */
internal object UnicodeText {
    /** The Unicode `White_Space` property (what Swift's `isWhitespace` checks). */
    fun isWhitespace(codePoint: Int): Boolean = when (codePoint) {
        in 0x09..0x0D, 0x20, 0x85, 0xA0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
        else -> false
    }

    /**
     * The value of a digit of any script (`٣`, `３`, `²`, `③`): a single character whose numeric
     * value is a whole number from 0 to 9, else null. Letters are never digits here.
     */
    fun decimalValue(codePoint: Int): Int? {
        if (codePoint in '0'.code..'9'.code) return codePoint - '0'.code
        return when (Character.getType(codePoint)) {
            Character.DECIMAL_DIGIT_NUMBER.toInt(), Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt() ->
                Character.getNumericValue(codePoint).takeIf { it in 0..9 }
            else -> null
        }
    }

    /** Bidi embedding, override, isolate and mark characters: they could disguise a name. */
    fun isBidiControl(codePoint: Int): Boolean = when (codePoint) {
        0x061C, 0x200E, 0x200F, in 0x202A..0x202E, in 0x2066..0x2069 -> true
        else -> false
    }

    /** Swift's `CharacterSet.whitespacesAndNewlines`: separators (Z*), tab to carriage return, NEL. */
    fun isWhitespaceOrNewline(codePoint: Int): Boolean {
        if (codePoint in 0x09..0x0D || codePoint == 0x85) return true
        return when (Character.getType(codePoint)) {
            Character.SPACE_SEPARATOR.toInt(), Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt(),
            -> true
            else -> false
        }
    }

    /** Swift's `CharacterSet.whitespaces`: space separators (Zs) and tab. */
    fun isHorizontalWhitespace(codePoint: Int): Boolean =
        codePoint == 0x09 || Character.getType(codePoint) == Character.SPACE_SEPARATOR.toInt()

    /** [text] without the leading and trailing code points that match [predicate]. */
    fun trim(text: String, predicate: (Int) -> Boolean): String {
        var start = 0
        while (start < text.length) {
            val codePoint = text.codePointAt(start)
            if (!predicate(codePoint)) break
            start += Character.charCount(codePoint)
        }
        var end = text.length
        while (end > start) {
            val codePoint = text.codePointBefore(end)
            if (!predicate(codePoint)) break
            end -= Character.charCount(codePoint)
        }
        return text.substring(start, end)
    }

    /** The first [count] user-perceived characters (grapheme clusters) of [text]. */
    fun prefixCharacters(text: String, count: Int): String {
        if (text.length <= count) return text
        val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT)
        boundaries.setText(text)
        var end = 0
        repeat(count) {
            val next = boundaries.next()
            if (next == BreakIterator.DONE) return text
            end = next
        }
        return text.substring(0, end)
    }

    /** The first [limit] user-perceived characters (grapheme clusters) of [text], each as a string. */
    fun characters(text: String, limit: Int): List<String> {
        val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT)
        boundaries.setText(text)
        val characters = ArrayList<String>()
        var start = boundaries.first()
        while (characters.size < limit) {
            val end = boundaries.next()
            if (end == BreakIterator.DONE) break
            characters.add(text.substring(start, end))
            start = end
        }
        return characters
    }

    /** The number of user-perceived characters (grapheme clusters) in [text]. */
    fun characterCount(text: String): Int {
        val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT)
        boundaries.setText(text)
        var count = 0
        while (boundaries.next() != BreakIterator.DONE) count += 1
        return count
    }
}

/** Text that TVs report about themselves (names, models), made safe to store and show. */
internal object DisplayText {
    private const val REPLACEMENT_CHARACTER = 0xFFFD

    /**
     * Control characters become spaces, bidi embedding, override, isolate and mark characters are
     * dropped (they could disguise a name), a lone surrogate becomes U+FFFD, the ends are trimmed
     * and the length is capped (in user-perceived characters). Null when nothing is left.
     */
    fun clean(text: String?, maximumLength: Int = 100): String? {
        if (text == null) return null
        val result = StringBuilder()
        var index = 0
        var scalars = 0
        val scalarLimit = maximumLength * 4
        while (index < text.length && scalars < scalarLimit) {
            val codePoint = text.codePointAt(index)
            index += Character.charCount(codePoint)
            scalars += 1
            when {
                UnicodeText.isBidiControl(codePoint) -> Unit
                Character.getType(codePoint) == Character.CONTROL.toInt() -> result.append(' ')
                codePoint in 0xD800..0xDFFF -> result.appendCodePoint(REPLACEMENT_CHARACTER)
                else -> result.appendCodePoint(codePoint)
            }
        }
        val trimmed = UnicodeText.trim(result.toString(), UnicodeText::isWhitespaceOrNewline)
        if (trimmed.isEmpty()) return null
        return UnicodeText.prefixCharacters(trimmed, maximumLength)
    }
}

/**
 * Identifiers that de-duplicate discovery results ([app.telemote.core.TVDevice.hardwareIds]). Each
 * kind has a prefix so values of different kinds never collide; values are lower-cased.
 */
internal object HardwareId {
    private const val UUID_PREFIX = "uuid:"

    fun uuid(value: String): String = UUID_PREFIX + value.lowercase()

    /** Whether [id], as in [app.telemote.core.TVDevice.hardwareIds], is a UUID. */
    fun isUuid(id: String): Boolean = id.startsWith(UUID_PREFIX)

    fun serial(value: String): String = "serial:" + value.lowercase()

    fun mac(value: MacAddress): String = "mac:" + value.toString().lowercase()

    /** A Bluetooth address (Android TV's `bt` TXT key): a match hint only, never used for Wake-on-LAN. */
    fun bluetooth(value: MacAddress): String = "bt:" + value.toString().lowercase()

    /**
     * The UUID of `uuid:<uuid>`, `uuid:<uuid>::<type>` or a bare UUID, lower-cased; null when the
     * value is not a plain hexadecimal UUID (Roku's `uuid:roku:ecp:<serial>`, for example).
     */
    fun uuidValue(text: String?): String? {
        if (text == null) return null
        var body = UnicodeText.trim(text, UnicodeText::isHorizontalWhitespace)
        if (body.startsWith(UUID_PREFIX, ignoreCase = true)) {
            body = body.substring(UUID_PREFIX.length)
        }
        val separator = body.indexOf("::")
        if (separator >= 0) {
            body = body.substring(0, separator)
        }
        if (body.length !in 8..64 || !body.all { it.isAsciiHexDigit() || it == '-' }) return null
        return body.lowercase()
    }

    private fun Char.isAsciiHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}

/** The few Swift string operations the parsers were written against, with the same results. */
internal object SwiftText {
    /**
     * Swift's `split(separator:maxSplits:)`: empty pieces are dropped (and do not count as splits);
     * after [maxSplits] splits the rest, separators included, is the last piece.
     */
    fun split(text: String, separator: Char, maxSplits: Int = Int.MAX_VALUE): List<String> {
        val pieces = ArrayList<String>()
        var start = 0
        var index = 0
        while (index < text.length) {
            if (text[index] == separator) {
                val appended = index > start
                if (appended) pieces.add(text.substring(start, index))
                index += 1
                start = index
                if (appended && pieces.size == maxSplits) break
                continue
            }
            index += 1
        }
        if (start < text.length) pieces.add(text.substring(start))
        return pieces
    }

    /** Swift's `Int(String)`: an optional `+` or `-`, then ASCII digits only; null on overflow. */
    fun int(text: String): Int? {
        val digits = if (text.startsWith("+") || text.startsWith("-")) text.substring(1) else text
        if (digits.isEmpty() || !digits.all { it in '0'..'9' }) return null
        return text.toIntOrNull()
    }

    /**
     * Swift's `removingPercentEncoding`: `%XX` sequences decoded as UTF-8; null when a `%` is not
     * followed by two hex digits or the result is not UTF-8.
     */
    fun removingPercentEncoding(text: String): String? {
        if (!text.contains('%')) return text
        val raw = text.toByteArray(Charsets.UTF_8)
        val out = java.io.ByteArrayOutputStream(raw.size)
        var index = 0
        while (index < raw.size) {
            val byte = raw[index].toInt() and 0xFF
            if (byte != '%'.code) {
                out.write(byte)
                index += 1
                continue
            }
            if (index + 2 >= raw.size) return null
            val high = Character.digit(raw[index + 1].toInt(), 16)
            val low = Character.digit(raw[index + 2].toInt(), 16)
            if (high < 0 || low < 0 || raw[index + 1] < 0 || raw[index + 2] < 0) return null
            out.write(high * 16 + low)
            index += 3
        }
        return Utf8.decode(out.toByteArray())
    }
}

/** URLs for a host literal: IPv6 literals get brackets and an escaped zone. */
internal object UrlBuilder {
    fun url(scheme: String, host: String, port: Int, path: String): URI? {
        val authority = if (host.contains(':')) "[" + host.replace("%", "%25") + "]" else host
        return try {
            URI("$scheme://$authority:$port$path")
        } catch (error: URISyntaxException) {
            null
        }
    }
}
