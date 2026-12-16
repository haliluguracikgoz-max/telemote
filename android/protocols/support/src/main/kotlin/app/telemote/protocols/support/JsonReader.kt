// Ported from ios/Packages/Protocols/Sources/ProtocolSupport/JSONReader.swift.
package app.telemote.protocols.support

/**
 * Reads UTF-8 JSON into a [JsonValue] in one pass over the bytes.
 *
 * It accepts RFC 8259 plus one trailing comma before a closing `]` or `}`, as the iOS reader (and
 * Foundation's `JSONDecoder`) does. Comments, leading zeros, raw control characters in strings and
 * a number too large for a `Double` fail. It is lenient where a strict parser would fail a whole
 * list over one odd value: invalid UTF-8 and unpaired surrogate escapes in a string become U+FFFD,
 * and a number too small for a `Double` rounds to zero. A leading UTF-8 byte order mark is skipped.
 * Nesting deeper than `maximumDepth` fails (callers check it first with [BoundedJson.validate]).
 */
internal class JsonReader private constructor(private val bytes: ByteArray, private val maximumDepth: Int) {
    private var index = 0
    private var depth = 0

    private fun document(): JsonValue? {
        if (bytes.size >= 3 && unsigned(0) == 0xEF && unsigned(1) == 0xBB && unsigned(2) == 0xBF) {
            index = 3
        }
        val root = value() ?: return null
        skipWhitespace()
        return if (index == bytes.size) root else null
    }

    private fun value(): JsonValue? {
        skipWhitespace()
        if (index >= bytes.size) return null
        return when (unsigned(index)) {
            OPEN_BRACE -> obj()
            OPEN_BRACKET -> array()
            QUOTE -> string()?.let(JsonValue::Str)
            LETTER_T -> literal(TRUE_WORD, JsonValue.Bool(true))
            LETTER_F -> literal(FALSE_WORD, JsonValue.Bool(false))
            LETTER_N -> literal(NULL_WORD, JsonValue.Null)
            else -> number()
        }
    }

    // region Containers

    private fun obj(): JsonValue? {
        if (!enter()) return null
        val members = LinkedHashMap<String, JsonValue>()
        skipWhitespace()
        var closed = consume(CLOSE_BRACE)
        while (!closed) {
            if (peek() != QUOTE) return null
            val key = string() ?: return null
            skipWhitespace()
            if (!consume(COLON)) return null
            val member = value() ?: return null
            val end = separator(CLOSE_BRACE) ?: return null
            // A repeated key keeps the last value, like a dictionary literal.
            members[key] = member
            closed = end
        }
        depth -= 1
        return JsonValue.Obj(members)
    }

    private fun array(): JsonValue? {
        if (!enter()) return null
        val elements = ArrayList<JsonValue>()
        skipWhitespace()
        var closed = consume(CLOSE_BRACKET)
        while (!closed) {
            val element = value() ?: return null
            val end = separator(CLOSE_BRACKET) ?: return null
            elements.add(element)
            closed = end
        }
        depth -= 1
        return JsonValue.Arr(elements)
    }

    /**
     * What follows a value in a container: a comma before the next value (false), or the closing
     * byte, directly or after one trailing comma (true). Null for anything else.
     */
    private fun separator(closing: Int): Boolean? {
        skipWhitespace()
        if (consume(closing)) return true
        if (!consume(COMMA)) return null
        skipWhitespace()
        return consume(closing)
    }

    /** Steps over an opening bracket into one level deeper; false past `maximumDepth`. */
    private fun enter(): Boolean {
        index += 1
        depth += 1
        return depth <= maximumDepth
    }

    // endregion

    // region Strings

    /** The string whose opening quote is at `index`. */
    private fun string(): String? {
        index += 1
        val start = index
        var hasEscapes = false
        while (index < bytes.size) {
            val byte = unsigned(index)
            when {
                byte == QUOTE -> {
                    val end = index
                    index += 1
                    return if (hasEscapes) unescaped(start, end) else String(bytes, start, end - start, Charsets.UTF_8)
                }
                byte == BACKSLASH -> {
                    // The escaped byte is checked by `unescaped`; skipping it keeps `\"` inside.
                    hasEscapes = true
                    index += 2
                }
                byte < 0x20 -> return null
                else -> index += 1
            }
        }
        return null
    }

    /** The text between [start] and the closing quote at [end], with its escapes resolved. */
    private fun unescaped(start: Int, end: Int): String? {
        val text = StringBuilder(end - start)
        var position = start
        var run = start
        while (position < end) {
            if (unsigned(position) != BACKSLASH) {
                position += 1
                continue
            }
            // Raw bytes up to here are decoded as one run; an escape never completes a UTF-8
            // sequence (its own encoding starts with a leading byte), so runs decode as a whole would.
            text.append(String(bytes, run, position - run, Charsets.UTF_8))
            if (position + 1 >= end) return null
            val code = unsigned(position + 1)
            position += 2
            if (code == LETTER_U) {
                val unit = hexUnit(position, end) ?: return null
                position += 4
                val codePoint = when (unit) {
                    in 0xD800..0xDBFF -> {
                        val low = if (position + 6 <= end && unsigned(position) == BACKSLASH &&
                            unsigned(position + 1) == LETTER_U
                        ) {
                            hexUnit(position + 2, end)
                        } else {
                            null
                        }
                        if (low != null && low in 0xDC00..0xDFFF) {
                            position += 6
                            0x10000 + ((unit - 0xD800) shl 10) + (low - 0xDC00)
                        } else {
                            REPLACEMENT
                        }
                    }
                    in 0xDC00..0xDFFF -> REPLACEMENT
                    else -> unit
                }
                text.appendCodePoint(codePoint)
            } else {
                text.append(simpleEscape(code) ?: return null)
            }
            run = position
        }
        text.append(String(bytes, run, end - run, Charsets.UTF_8))
        return text.toString()
    }

    /** The UTF-16 unit of the four hex digits at [position], or null when one is not hex. */
    private fun hexUnit(position: Int, end: Int): Int? {
        if (position + 4 > end) return null
        var unit = 0
        for (offset in 0 until 4) {
            val digit = hexDigit(unsigned(position + offset)) ?: return null
            unit = (unit shl 4) or digit
        }
        return unit
    }

    // endregion

    // region Numbers and literals

    /**
     * A number in JSON's grammar: `-`, an integer part without leading zeros, an optional fraction
     * and an optional exponent. It must not overflow a `Double`.
     */
    private fun number(): JsonValue? {
        val start = index
        consume(MINUS)
        if (!integerPart() || !fractionPart() || !exponentPart()) return null
        val parsed = String(bytes, start, index - start, Charsets.US_ASCII).toDoubleOrNull() ?: return null
        return if (parsed.isFinite()) JsonValue.Num(parsed) else null
    }

    private fun integerPart(): Boolean = consume(DIGIT_ZERO) || skipDigits() > 0

    private fun fractionPart(): Boolean = !consume(DOT) || skipDigits() > 0

    private fun exponentPart(): Boolean {
        if (!consume(LETTER_E) && !consume(CAPITAL_E)) return true
        if (!consume(PLUS)) consume(MINUS)
        return skipDigits() > 0
    }

    private fun skipDigits(): Int {
        val start = index
        while (index < bytes.size && unsigned(index) in DIGIT_ZERO..DIGIT_NINE) {
            index += 1
        }
        return index - start
    }

    private fun literal(word: ByteArray, result: JsonValue): JsonValue? {
        if (bytes.size - index < word.size) return null
        for (offset in word.indices) {
            if (bytes[index + offset] != word[offset]) return null
        }
        index += word.size
        return result
    }

    // endregion

    // region Bytes

    private fun skipWhitespace() {
        while (index < bytes.size) {
            when (unsigned(index)) {
                0x20, 0x09, 0x0A, 0x0D -> index += 1
                else -> return
            }
        }
    }

    private fun peek(): Int? = if (index < bytes.size) unsigned(index) else null

    private fun consume(byte: Int): Boolean {
        if (index >= bytes.size || unsigned(index) != byte) return false
        index += 1
        return true
    }

    private fun unsigned(position: Int): Int = bytes[position].toInt() and 0xFF

    // endregion

    companion object {
        private const val QUOTE = '"'.code
        private const val BACKSLASH = '\\'.code
        private const val SLASH = '/'.code
        private const val OPEN_BRACE = '{'.code
        private const val CLOSE_BRACE = '}'.code
        private const val OPEN_BRACKET = '['.code
        private const val CLOSE_BRACKET = ']'.code
        private const val COLON = ':'.code
        private const val COMMA = ','.code
        private const val MINUS = '-'.code
        private const val PLUS = '+'.code
        private const val DOT = '.'.code
        private const val DIGIT_ZERO = '0'.code
        private const val DIGIT_NINE = '9'.code
        private const val LETTER_E = 'e'.code
        private const val CAPITAL_E = 'E'.code
        private const val LETTER_F = 'f'.code
        private const val LETTER_N = 'n'.code
        private const val LETTER_T = 't'.code
        private const val LETTER_U = 'u'.code
        private const val REPLACEMENT = 0xFFFD
        private const val FORM_FEED = '\u000C'
        private val TRUE_WORD = "true".toByteArray(Charsets.US_ASCII)
        private val FALSE_WORD = "false".toByteArray(Charsets.US_ASCII)
        private val NULL_WORD = "null".toByteArray(Charsets.US_ASCII)

        /** The JSON value [bytes] hold, or null when they are not exactly one JSON value. */
        fun read(bytes: ByteArray, maximumDepth: Int): JsonValue? = JsonReader(bytes, maximumDepth).document()

        /** [text] as a JSON number (strict grammar, finite), or null. */
        fun number(text: String): Double? {
            val reader = JsonReader(text.toByteArray(Charsets.UTF_8), maximumDepth = 0)
            val value = reader.number() ?: return null
            return if (reader.index == reader.bytes.size) value.doubleValue else null
        }

        private fun hexDigit(byte: Int): Int? = when (byte) {
            in '0'.code..'9'.code -> byte - '0'.code
            in 'a'.code..'f'.code -> byte - 'a'.code + 10
            in 'A'.code..'F'.code -> byte - 'A'.code + 10
            else -> null
        }

        private fun simpleEscape(code: Int): Char? = when (code) {
            QUOTE, BACKSLASH, SLASH -> code.toChar()
            'b'.code -> '\b'
            'f'.code -> FORM_FEED
            'n'.code -> '\n'
            'r'.code -> '\r'
            't'.code -> '\t'
            else -> null
        }
    }
}
