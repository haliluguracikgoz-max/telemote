// Ported from ios/Packages/Discovery/Sources/Discovery/XML/XMLTree.swift.
package app.telemote.discovery

import java.io.ByteArrayOutputStream

/** One element of a parsed XML document: enough for UPnP device descriptions and Roku ECP answers. */
internal data class XmlNode(
    /** The name as written, including any namespace prefix. */
    val name: String,
    val attributes: Map<String, String>,
    val children: List<XmlNode>,
    /** Character data directly inside the element (entities decoded, CDATA included), untrimmed. */
    val text: String,
) {
    /** The name without its namespace prefix. */
    val localName: String get() = name.substringAfterLast(':')

    /** The text without surrounding whitespace; null when nothing is left. */
    val trimmedText: String?
        get() = UnicodeText.trim(text, UnicodeText::isWhitespaceOrNewline).takeIf { it.isNotEmpty() }

    /** The first child called [localName]: for a repeated element, the first one wins. */
    fun child(localName: String): XmlNode? = children.firstOrNull { it.localName == localName }

    fun children(named: String): List<XmlNode> = children.filter { it.localName == named }

    /** The trimmed text of the first child called [localName]; null when it is missing or empty. */
    fun value(localName: String): String? = child(localName)?.trimmedText
}

internal enum class XmlParseError {
    TooLarge,
    InvalidEncoding,
    ForbiddenCharacter,

    /** A DOCTYPE or other `<!` declaration: refused, so no entity expansion or external entities. */
    DeclarationNotAllowed,
    Malformed,
    TooDeep,
    TooManyElements,
    InvalidEntity,
}

/** The only exception [XmlTree.parse] throws. No stack trace: hostile input is an expected outcome. */
internal class XmlParseException(val error: XmlParseError) : Exception(error.name) {
    override fun fillInStackTrace(): Throwable = this
}

internal data class XmlParserLimits(
    val maximumBytes: Int = 1_048_576,
    val maximumDepth: Int = 64,
    val maximumElements: Int = 20_000,
    val maximumAttributes: Int = 64,
    val maximumNameLength: Int = 256,
)

/**
 * A small, strict, iterative XML parser for answers from devices on the local network. It accepts
 * UTF-8 only (a byte order mark is skipped), refuses DTDs, control characters, undefined entities
 * and anything that is not well-formed, and stops at the limits.
 */
internal object XmlTree {
    /** The root element. Throws [XmlParseException] and nothing else. */
    fun parse(data: ByteArray, limits: XmlParserLimits = XmlParserLimits()): XmlNode {
        if (data.size > limits.maximumBytes) throw XmlParseException(XmlParseError.TooLarge)
        val hasByteOrderMark = data.size >= 3 &&
            data[0] == 0xEF.toByte() && data[1] == 0xBB.toByte() && data[2] == 0xBF.toByte()
        val bytes = if (hasByteOrderMark) data.copyOfRange(3, data.size) else data
        if (Utf8.decode(bytes) == null) throw XmlParseException(XmlParseError.InvalidEncoding)
        if (!bytes.all { AsciiByte.isTextByte(it.toInt() and 0xFF) }) {
            throw XmlParseException(XmlParseError.ForbiddenCharacter)
        }
        return XmlByteParser(bytes, limits).parseDocument()
    }

    /** The root element, or null for anything [parse] refuses. */
    fun parseOrNull(data: ByteArray, limits: XmlParserLimits = XmlParserLimits()): XmlNode? = try {
        parse(data, limits)
    } catch (error: XmlParseException) {
        null
    }
}

private class XmlByteParser(private val bytes: ByteArray, private val limits: XmlParserLimits) {
    private class OpenElement(val name: String, val attributes: Map<String, String>) {
        val children = ArrayList<XmlNode>()
        val text = ByteArrayOutputStream()
    }

    private var index = 0
    private val stack = ArrayList<OpenElement>()
    private var root: XmlNode? = null
    private var elementCount = 0

    fun parseDocument(): XmlNode {
        while (index < bytes.size) {
            if (byteAt(index) == LESS_THAN) parseMarkup() else parseCharacterData()
        }
        val node = root
        if (stack.isNotEmpty() || node == null) fail(XmlParseError.Malformed)
        return node
    }

    // region Markup

    private fun parseMarkup() {
        when {
            matches(INSTRUCTION_START) -> index = position(after = INSTRUCTION_END, from = index + 2)
            matches(COMMENT_START) -> index = position(after = COMMENT_END, from = index + 4)
            matches(CDATA_START) -> {
                val open = stack.lastOrNull() ?: fail(XmlParseError.Malformed)
                val start = index + CDATA_START.size
                val end = position(after = CDATA_END, from = start)
                open.text.write(bytes, start, end - CDATA_END.size - start)
                index = end
            }
            matches(DECLARATION_START) -> fail(XmlParseError.DeclarationNotAllowed)
            matches(END_TAG_START) -> parseEndTag()
            else -> parseStartTag()
        }
    }

    private fun parseStartTag() {
        if (root != null) fail(XmlParseError.Malformed)
        if (stack.size >= limits.maximumDepth) fail(XmlParseError.TooDeep)
        elementCount += 1
        if (elementCount > limits.maximumElements) fail(XmlParseError.TooManyElements)
        index += 1
        val name = parseName()
        val attributes = LinkedHashMap<String, String>()
        val isEmptyElement = parseAttributes(attributes)
        if (isEmptyElement) {
            close(XmlNode(name, attributes, emptyList(), ""))
        } else {
            stack.add(OpenElement(name, attributes))
        }
    }

    /** Reads attributes up to the end of a start tag. Returns whether the tag was empty (`/>`). */
    private fun parseAttributes(attributes: MutableMap<String, String>): Boolean {
        while (true) {
            val hadSpace = skipWhitespace()
            if (index >= bytes.size) fail(XmlParseError.Malformed)
            if (byteAt(index) == GREATER_THAN) {
                index += 1
                return false
            }
            if (matches(EMPTY_TAG_END)) {
                index += 2
                return true
            }
            if (!hadSpace || attributes.size >= limits.maximumAttributes) fail(XmlParseError.Malformed)
            val name = parseName()
            val value = parseAttributeValue()
            if (attributes.containsKey(name)) fail(XmlParseError.Malformed)
            attributes[name] = value
        }
    }

    private fun parseAttributeValue(): String {
        skipWhitespace()
        if (index >= bytes.size || byteAt(index) != EQUALS) fail(XmlParseError.Malformed)
        index += 1
        skipWhitespace()
        if (index >= bytes.size || (byteAt(index) != DOUBLE_QUOTE && byteAt(index) != SINGLE_QUOTE)) {
            fail(XmlParseError.Malformed)
        }
        val quote = byteAt(index)
        index += 1
        val value = ByteArrayOutputStream()
        while (index < bytes.size && byteAt(index) != quote) {
            when (byteAt(index)) {
                LESS_THAN -> fail(XmlParseError.Malformed)
                AMPERSAND -> value.write(parseEntity())
                else -> {
                    value.write(byteAt(index))
                    index += 1
                }
            }
        }
        if (index >= bytes.size) fail(XmlParseError.Malformed)
        index += 1
        return string(value.toByteArray())
    }

    private fun parseEndTag() {
        index += END_TAG_START.size
        val name = parseName()
        skipWhitespace()
        if (index >= bytes.size || byteAt(index) != GREATER_THAN) fail(XmlParseError.Malformed)
        val open = stack.removeLastOrNull() ?: fail(XmlParseError.Malformed)
        if (open.name != name) fail(XmlParseError.Malformed)
        index += 1
        val text = string(open.text.toByteArray())
        close(XmlNode(open.name, open.attributes, open.children.toList(), text))
    }

    private fun close(node: XmlNode) {
        val parent = stack.lastOrNull()
        if (parent == null) root = node else parent.children.add(node)
    }

    // endregion

    // region Character data

    private fun parseCharacterData() {
        val open = stack.lastOrNull()
        if (open == null) {
            // Outside the root element only whitespace may appear.
            while (index < bytes.size && byteAt(index) != LESS_THAN) {
                if (!isWhitespace(byteAt(index))) fail(XmlParseError.Malformed)
                index += 1
            }
            return
        }
        while (index < bytes.size && byteAt(index) != LESS_THAN) {
            if (byteAt(index) == AMPERSAND) {
                open.text.write(parseEntity())
            } else {
                open.text.write(byteAt(index))
                index += 1
            }
        }
    }

    /** Decodes the entity or character reference at [index] (which points at `&`) to UTF-8. */
    private fun parseEntity(): ByteArray {
        val start = index + 1
        var end = start
        while (end < bytes.size && byteAt(end) != SEMICOLON && end - start <= 10) {
            end += 1
        }
        if (end >= bytes.size || byteAt(end) != SEMICOLON || end <= start) fail(XmlParseError.InvalidEntity)
        val name = Utf8.decode(bytes, start, end) ?: fail(XmlParseError.InvalidEntity)
        index = end + 1
        return when (name) {
            "lt" -> byteArrayOf(LESS_THAN.toByte())
            "gt" -> byteArrayOf(GREATER_THAN.toByte())
            "amp" -> byteArrayOf(AMPERSAND.toByte())
            "quot" -> byteArrayOf(DOUBLE_QUOTE.toByte())
            "apos" -> byteArrayOf(SINGLE_QUOTE.toByte())
            else -> characterReference(name)
        }
    }

    /** `#NNN` or `#xHHH`, limited to the characters XML allows (so `&#0;` is refused). */
    private fun characterReference(name: String): ByteArray {
        if (!name.startsWith("#")) fail(XmlParseError.InvalidEntity)
        var digits = name.substring(1)
        var radix = 10
        if (digits.startsWith("x")) {
            digits = digits.substring(1)
            radix = 16
        }
        val allDigits = digits.all { if (radix == 16) it.isAsciiHexDigit() else it in '0'..'9' }
        if (digits.isEmpty() || !allDigits) fail(XmlParseError.InvalidEntity)
        val value = digits.toLongOrNull(radix) ?: fail(XmlParseError.InvalidEntity)
        if (!isXmlCharacter(value)) fail(XmlParseError.InvalidEntity)
        return String(Character.toChars(value.toInt())).toByteArray(Charsets.UTF_8)
    }

    private fun isXmlCharacter(value: Long): Boolean =
        value == 0x9L || value == 0xAL || value == 0xDL || value in 0x20L..0xD7FFL ||
            value in 0xE000L..0xFFFDL || value in 0x10000L..0x10FFFFL

    // endregion

    // region Names and helpers

    private fun parseName(): String {
        val start = index
        while (index < bytes.size && isNameByte(byteAt(index), isFirst = index == start)) {
            index += 1
        }
        if (index <= start || index - start > limits.maximumNameLength) fail(XmlParseError.Malformed)
        return Utf8.decode(bytes, start, index) ?: fail(XmlParseError.InvalidEncoding)
    }

    /** ASCII letters, `_` and `:` (digits, `-` and `.` after the first byte), and any non-ASCII byte. */
    private fun isNameByte(byte: Int, isFirst: Boolean): Boolean = when (byte) {
        in 0x41..0x5A, in 0x61..0x7A, 0x5F, 0x3A, in 0x80..0xFF -> true
        in 0x30..0x39, 0x2D, 0x2E -> !isFirst
        else -> false
    }

    private fun isWhitespace(byte: Int): Boolean =
        byte == AsciiByte.SPACE || byte == AsciiByte.TAB || byte == AsciiByte.LINE_FEED ||
            byte == AsciiByte.CARRIAGE_RETURN

    private fun skipWhitespace(): Boolean {
        val start = index
        while (index < bytes.size && isWhitespace(byteAt(index))) {
            index += 1
        }
        return index > start
    }

    private fun byteAt(position: Int): Int = bytes[position].toInt() and 0xFF

    private fun matches(pattern: ByteArray, at: Int = index): Boolean {
        if (at + pattern.size > bytes.size) return false
        for (offset in pattern.indices) {
            if (bytes[at + offset] != pattern[offset]) return false
        }
        return true
    }

    /** The index just past the first [after] pattern at or after [from]. */
    private fun position(after: ByteArray, from: Int): Int {
        var position = from
        while (position + after.size <= bytes.size) {
            if (matches(after, position)) return position + after.size
            position += 1
        }
        fail(XmlParseError.Malformed)
    }

    private fun string(value: ByteArray): String = Utf8.decode(value) ?: fail(XmlParseError.InvalidEncoding)

    private fun fail(error: XmlParseError): Nothing = throw XmlParseException(error)

    private fun Char.isAsciiHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private companion object {
        val INSTRUCTION_START = "<?".toByteArray(Charsets.US_ASCII)
        val INSTRUCTION_END = "?>".toByteArray(Charsets.US_ASCII)
        val COMMENT_START = "<!--".toByteArray(Charsets.US_ASCII)
        val COMMENT_END = "-->".toByteArray(Charsets.US_ASCII)
        val CDATA_START = "<![CDATA[".toByteArray(Charsets.US_ASCII)
        val CDATA_END = "]]>".toByteArray(Charsets.US_ASCII)
        val DECLARATION_START = "<!".toByteArray(Charsets.US_ASCII)
        val END_TAG_START = "</".toByteArray(Charsets.US_ASCII)
        val EMPTY_TAG_END = "/>".toByteArray(Charsets.US_ASCII)
        const val LESS_THAN = '<'.code
        const val GREATER_THAN = '>'.code
        const val AMPERSAND = '&'.code
        const val SEMICOLON = ';'.code
        const val EQUALS = '='.code
        const val DOUBLE_QUOTE = '"'.code
        const val SINGLE_QUOTE = '\''.code
    }

    // endregion
}
