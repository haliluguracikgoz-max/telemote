package app.telemote.protocols.samsung

import java.text.BreakIterator
import java.util.Locale

/**
 * Text rules shared by the Samsung parsers, written to give the same results as the iOS adapter:
 * "characters" are user-perceived characters (extended grapheme clusters, as Swift counts them),
 * and whitespace is the set Swift's `CharacterSet.whitespacesAndNewlines` names.
 */
internal object SamsungText {
    private const val REPLACEMENT = '�'

    /**
     * Text from the TV, safe to show: control characters become spaces, bidi controls are dropped
     * (they could disguise a name), the ends are trimmed and the length is capped at [maximumLength]
     * characters. Only the first `4 * maximumLength` code points are read. Null when nothing is left.
     */
    fun displayText(text: String?, maximumLength: Int): String? {
        if (text == null) return null
        val limit = maximumLength * 4
        val cleaned = StringBuilder()
        var offset = 0
        var read = 0
        while (offset < text.length && read < limit) {
            val codePoint = text.codePointAt(offset)
            offset += Character.charCount(codePoint)
            read += 1
            when {
                isBidiControl(codePoint) -> Unit
                Character.getType(codePoint) == Character.CONTROL.toInt() -> cleaned.append(' ')
                // A lone surrogate: a Swift string holds U+FFFD in its place.
                Character.getType(codePoint) == Character.SURROGATE.toInt() -> cleaned.append(REPLACEMENT)
                else -> cleaned.appendCodePoint(codePoint)
            }
        }
        val trimmed = trimWhitespace(cleaned.toString())
        if (trimmed.isEmpty()) return null
        return prefix(trimmed, maximumLength)
    }

    /** U+061C, U+200E, U+200F, U+202A to U+202E and U+2066 to U+2069. */
    fun isBidiControl(codePoint: Int): Boolean =
        codePoint == 0x061C || codePoint == 0x200E || codePoint == 0x200F ||
            codePoint in 0x202A..0x202E || codePoint in 0x2066..0x2069

    /** Tab, line breaks (U+000A to U+000D, U+0085) and the separators (Zs, Zl, Zp). */
    fun isWhitespaceOrNewline(codePoint: Int): Boolean = codePoint in 0x09..0x0D || codePoint == 0x85 ||
        when (Character.getType(codePoint).toByte()) {
            Character.SPACE_SEPARATOR, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true
            else -> false
        }

    /** Tab and the space separators (Zs): Swift's `CharacterSet.whitespaces`. */
    fun isHorizontalWhitespace(codePoint: Int): Boolean =
        codePoint == 0x09 || Character.getType(codePoint).toByte() == Character.SPACE_SEPARATOR

    /** [text] without leading and trailing [isWhitespaceOrNewline] code points. */
    fun trimWhitespace(text: String): String = trim(text, ::isWhitespaceOrNewline)

    /** [text] without leading and trailing [isHorizontalWhitespace] code points. */
    fun trimHorizontalWhitespace(text: String): String = trim(text, ::isHorizontalWhitespace)

    /** The number of characters (extended grapheme clusters) in [text]. */
    fun characterCount(text: String): Int {
        val boundaries = characterBoundaries(text)
        var count = 0
        while (boundaries.next() != BreakIterator.DONE) count += 1
        return count
    }

    /** The first [count] characters of [text]. */
    fun prefix(text: String, count: Int): String {
        val boundaries = characterBoundaries(text)
        var end = 0
        repeat(count) {
            val next = boundaries.next()
            if (next == BreakIterator.DONE) return text
            end = next
        }
        return text.substring(0, end)
    }

    /** [text] without its last [count] characters. */
    fun dropLast(text: String, count: Int): String {
        val boundaries = characterBoundaries(text)
        var end = boundaries.last()
        repeat(count) {
            val previous = boundaries.previous()
            if (previous == BreakIterator.DONE) return ""
            end = previous
        }
        return text.substring(0, end)
    }

    /**
     * The UTF-8 bytes of [text], with U+FFFD for a lone surrogate (as a Swift string holds it;
     * `String.toByteArray` would write `?`).
     */
    fun utf8(text: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(text.length)
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            index += Character.charCount(codePoint)
            val scalar = if (Character.getType(codePoint) == Character.SURROGATE.toInt()) 0xFFFD else codePoint
            when {
                scalar < 0x80 -> out.write(scalar)
                scalar < 0x800 -> {
                    out.write(0xC0 or (scalar shr 6))
                    out.write(0x80 or (scalar and 0x3F))
                }
                scalar < 0x10000 -> {
                    out.write(0xE0 or (scalar shr 12))
                    out.write(0x80 or ((scalar shr 6) and 0x3F))
                    out.write(0x80 or (scalar and 0x3F))
                }
                else -> {
                    out.write(0xF0 or (scalar shr 18))
                    out.write(0x80 or ((scalar shr 12) and 0x3F))
                    out.write(0x80 or ((scalar shr 6) and 0x3F))
                    out.write(0x80 or (scalar and 0x3F))
                }
            }
        }
        return out.toByteArray()
    }

    /** The size of [text] in UTF-8, counting a lone surrogate as the three bytes of U+FFFD. */
    fun utf8Length(text: String): Long {
        var bytes = 0L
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

    private fun characterBoundaries(text: String): BreakIterator =
        BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }

    private inline fun trim(text: String, isTrimmed: (Int) -> Boolean): String {
        var start = 0
        while (start < text.length) {
            val codePoint = text.codePointAt(start)
            if (!isTrimmed(codePoint)) break
            start += Character.charCount(codePoint)
        }
        var end = text.length
        while (end > start) {
            val codePoint = text.codePointBefore(end)
            if (!isTrimmed(codePoint)) break
            end -= Character.charCount(codePoint)
        }
        return text.substring(start, end)
    }
}
