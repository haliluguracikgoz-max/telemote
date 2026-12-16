// Ported from ios/Packages/Protocols/Sources/RokuECP/ECPXML.swift.
package app.telemote.protocols.roku

import app.telemote.core.Bytes
import app.telemote.core.TVError
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** One element of an ECP XML answer. */
internal data class EcpXmlElement(
    val name: String,
    val attributes: Map<String, String> = emptyMap(),
    val children: List<EcpXmlElement> = emptyList(),
    /** Every piece of character data directly inside the element (CDATA included, entities decoded), untrimmed. */
    val text: String = "",
) {
    /** The first child element called [name]: the first occurrence of a repeated element wins. */
    fun child(name: String): EcpXmlElement? = children.firstOrNull { it.name == name }

    /** The trimmed text of the first child called [name]; null when there is no such child. */
    fun childText(name: String): String? = child(name)?.let { EcpText.trimmed(it.text) }

    /** The trimmed value of an attribute; null when the element does not have it. */
    fun attribute(name: String): String? = attributes[name]?.let(EcpText::trimmed)
}

/**
 * A small non-validating XML parser for ECP answers, with the rules of the reference client in
 * `tools/mock-tvs/roku/lib/reference.mjs` (docs/protocols/roku.md section 9.3): UTF-8 only (one
 * leading byte order mark is skipped), no DOCTYPE or other `<!` declarations (so no entity
 * expansion and no external entities), no control characters, at most 64 levels of nesting and
 * 1 MiB, exactly one root element. Every failure is [TVError.ProtocolViolation] with a static
 * reason. The parser is iterative, so hostile nesting cannot exhaust the stack.
 *
 * It works on Unicode scalars (code points), as the iOS parser does, so both platforms and the
 * reference give the same answer for every body.
 */
internal object EcpXml {
    const val MAXIMUM_BYTES: Int = 1_048_576
    const val MAXIMUM_DEPTH: Int = 64

    fun parse(data: Bytes): EcpXmlElement {
        if (data.size > MAXIMUM_BYTES) {
            throw TVError.ProtocolViolation("XML body too large")
        }
        val text = decodeUtf8Strictly(data.toByteArray())
            ?: throw TVError.ProtocolViolation("XML body is not UTF-8")
        val scalars = text.codePoints().toArray()
        val start = if (scalars.isNotEmpty() && scalars[0] == BYTE_ORDER_MARK) 1 else 0
        if (scalars.any { isForbidden(it) }) {
            throw TVError.ProtocolViolation("Control character in XML body")
        }
        return EcpXmlParser(scalars, start).parse()
    }

    /** Control characters XML 1.0 does not allow, and the noncharacters U+FFFE and U+FFFF. */
    fun isForbidden(scalar: Int): Boolean = when (scalar) {
        in 0x00..0x08, 0x0B, 0x0C, in 0x0E..0x1F, 0xFFFE, 0xFFFF -> true
        else -> false
    }

    /**
     * [bytes] as a string, or null when they are not valid UTF-8 (overlong forms, encoded
     * surrogates and truncated sequences included), like Swift's `String(validating:)`.
     */
    fun decodeUtf8Strictly(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (error: CharacterCodingException) {
        null
    }

    private const val BYTE_ORDER_MARK = 0xFEFF
}

/** An element still open: finished elements are attached to their parent on close. */
private class OpenElement(val name: String) {
    val attributes = LinkedHashMap<String, String>()
    val children = ArrayList<EcpXmlElement>()
    val text = StringBuilder()

    fun build(): EcpXmlElement = EcpXmlElement(name, attributes, children, text.toString())
}

/** The parsing state over the Unicode scalars of one document. */
private class EcpXmlParser(private val scalars: IntArray, start: Int) {
    private var index = start

    /** Open elements, innermost last. */
    private val stack = ArrayList<OpenElement>()
    private var root: EcpXmlElement? = null

    fun parse(): EcpXmlElement {
        while (index < scalars.size) {
            step()
        }
        val finished = root
        if (stack.isNotEmpty() || finished == null) {
            throw malformed()
        }
        return finished
    }

    private fun step() {
        if (scalars[index] != '<'.code) {
            readText()
            return
        }
        when {
            starts(PROCESSING_INSTRUCTION) -> index = position(after = PROCESSING_INSTRUCTION_END, from = index + 2)
            starts(COMMENT) -> index = position(after = COMMENT_END, from = index + 4)
            starts(CDATA) -> readCdata()
            starts(DECLARATION) -> throw TVError.ProtocolViolation("XML declarations are refused")
            starts(END_TAG) -> readEndTag()
            else -> readStartTag()
        }
    }

    private fun readText() {
        var end = index
        while (end < scalars.size && scalars[end] != '<'.code) {
            end += 1
        }
        val start = index
        index = end
        val open = stack.lastOrNull()
        if (open == null) {
            for (position in start until end) {
                if (!EcpText.isWhitespace(scalars[position])) {
                    throw TVError.ProtocolViolation("Text outside the root element")
                }
            }
            return
        }
        open.text.append(EcpXmlEntities.decode(scalars, start, end))
    }

    private fun readCdata() {
        val open = stack.lastOrNull() ?: throw TVError.ProtocolViolation("CDATA outside the root element")
        val start = index + CDATA.size
        val end = position(after = CDATA_END, from = start)
        open.text.append(EcpText.string(scalars, start, end - CDATA_END.size))
        index = end
    }

    private fun readEndTag() {
        index += 2
        val name = readName()
        skipWhitespace()
        if (index >= scalars.size || scalars[index] != '>'.code) {
            throw malformed()
        }
        index += 1
        val element = stack.removeLastOrNull()
        if (element == null || element.name != name) {
            throw malformed()
        }
        attach(element.build())
    }

    private fun readStartTag() {
        index += 1
        if (root != null) {
            throw TVError.ProtocolViolation("Content after the root element")
        }
        val element = OpenElement(readName())
        while (true) {
            val before = index
            skipWhitespace()
            if (starts(EMPTY_ELEMENT_END)) {
                index += 2
                attach(element.build())
                return
            }
            if (index < scalars.size && scalars[index] == '>'.code) {
                index += 1
                stack.add(element)
                if (stack.size > EcpXml.MAXIMUM_DEPTH) {
                    throw TVError.ProtocolViolation("XML nested too deeply")
                }
                return
            }
            if (index == before) {
                throw malformed()
            }
            readAttribute(element)
        }
    }

    private fun readAttribute(element: OpenElement) {
        val name = readName()
        skipWhitespace()
        if (index >= scalars.size || scalars[index] != '='.code) {
            throw malformed()
        }
        index += 1
        skipWhitespace()
        if (index >= scalars.size || (scalars[index] != '"'.code && scalars[index] != '\''.code)) {
            throw malformed()
        }
        val quote = scalars[index]
        var end = index + 1
        while (end < scalars.size && scalars[end] != quote) {
            end += 1
        }
        if (end >= scalars.size) {
            throw malformed()
        }
        for (position in index + 1 until end) {
            if (scalars[position] == '<'.code) {
                throw malformed()
            }
        }
        if (element.attributes.containsKey(name)) {
            throw malformed()
        }
        element.attributes[name] = EcpXmlEntities.decode(scalars, index + 1, end)
        index = end + 1
    }

    /** Adds a finished element to its parent, or makes it the root. */
    private fun attach(element: EcpXmlElement) {
        val parent = stack.lastOrNull()
        if (parent == null) {
            root = element
        } else {
            parent.children.add(element)
        }
    }

    private fun readName(): String {
        val start = index
        if (index >= scalars.size || !isNameStart(scalars[index])) {
            throw malformed()
        }
        index += 1
        while (index < scalars.size && isNameCharacter(scalars[index])) {
            index += 1
        }
        return EcpText.string(scalars, start, index)
    }

    private fun skipWhitespace() {
        while (index < scalars.size && EcpText.isWhitespace(scalars[index])) {
            index += 1
        }
    }

    private fun starts(literal: IntArray): Boolean {
        if (index + literal.size > scalars.size) {
            return false
        }
        for (offset in literal.indices) {
            if (scalars[index + offset] != literal[offset]) {
                return false
            }
        }
        return true
    }

    /** The index just past the first [after] at or after [from]. */
    private fun position(after: IntArray, from: Int): Int {
        var candidate = from
        while (candidate + after.size <= scalars.size) {
            var matches = true
            for (offset in after.indices) {
                if (scalars[candidate + offset] != after[offset]) {
                    matches = false
                    break
                }
            }
            if (matches) {
                return candidate + after.size
            }
            candidate += 1
        }
        throw malformed()
    }

    private companion object {
        val PROCESSING_INSTRUCTION = scalarsOf("<?")
        val PROCESSING_INSTRUCTION_END = scalarsOf("?>")
        val COMMENT = scalarsOf("<!--")
        val COMMENT_END = scalarsOf("-->")
        val CDATA = scalarsOf("<![CDATA[")
        val CDATA_END = scalarsOf("]]>")
        val DECLARATION = scalarsOf("<!")
        val END_TAG = scalarsOf("</")
        val EMPTY_ELEMENT_END = scalarsOf("/>")

        fun scalarsOf(literal: String): IntArray = literal.codePoints().toArray()

        fun malformed(): TVError = TVError.ProtocolViolation("Malformed XML")

        /** ASCII letters, `_`, `:` and every scalar from U+00C0 up (as in the reference). */
        fun isNameStart(scalar: Int): Boolean = when (scalar) {
            in 0x41..0x5A, in 0x61..0x7A, 0x5F, 0x3A -> true
            else -> scalar >= 0xC0
        }

        /** Name start characters, ASCII digits, `-`, `.` and U+00B7. */
        fun isNameCharacter(scalar: Int): Boolean = when (scalar) {
            in 0x30..0x39, 0x2D, 0x2E, 0xB7 -> true
            else -> isNameStart(scalar)
        }
    }
}

/**
 * Entity references: the five predefined entities and numeric character references. Anything else,
 * a bare `&` included, is refused (there is no DTD that could define entities).
 */
private object EcpXmlEntities {
    private const val MAXIMUM_NAME_LENGTH = 10

    /** The scalars from [start] (inclusive) to [end] (exclusive) with their references resolved. */
    fun decode(input: IntArray, start: Int, end: Int): String {
        var hasReference = false
        for (position in start until end) {
            if (input[position] == '&'.code) {
                hasReference = true
                break
            }
        }
        if (!hasReference) {
            return EcpText.string(input, start, end)
        }
        val output = StringBuilder(end - start)
        var index = start
        while (index < end) {
            val scalar = input[index]
            index += 1
            if (scalar != '&'.code) {
                output.appendCodePoint(scalar)
                continue
            }
            val nameStart = index
            while (index < end && index - nameStart <= MAXIMUM_NAME_LENGTH && isNameScalar(input[index])) {
                index += 1
            }
            val nameLength = index - nameStart
            val isTerminated = index < end && input[index] == ';'.code
            val resolved = if (isTerminated && nameLength in 1..MAXIMUM_NAME_LENGTH) {
                resolve(EcpText.string(input, nameStart, index))
            } else {
                null
            }
            output.appendCodePoint(resolved ?: throw TVError.ProtocolViolation("Bad entity reference in XML"))
            index += 1
        }
        return output.toString()
    }

    private fun isNameScalar(scalar: Int): Boolean =
        !(scalar == ';'.code || scalar == '&'.code || scalar == '<'.code || EcpText.isWhitespace(scalar))

    private fun resolve(name: String): Int? = when (name) {
        "amp" -> '&'.code
        "lt" -> '<'.code
        "gt" -> '>'.code
        "quot" -> '"'.code
        "apos" -> '\''.code
        else -> numericReference(name)
    }

    /**
     * `#123` (1 to 7 decimal digits) or `#x1F` (1 to 6 hexadecimal digits, lowercase `x`) for a
     * character XML allows.
     */
    private fun numericReference(name: String): Int? {
        if (!name.startsWith("#")) {
            return null
        }
        var digits = name.substring(1)
        var isHexadecimal = false
        if (digits.startsWith("x")) {
            digits = digits.substring(1)
            isHexadecimal = true
        }
        val maximumLength = if (isHexadecimal) 6 else 7
        val areDigits = digits.all {
            if (isHexadecimal) EcpText.isAsciiHexDigit(it.code) else EcpText.isAsciiDigit(it.code)
        }
        if (digits.length !in 1..maximumLength || !areDigits) {
            return null
        }
        val value = digits.toIntOrNull(if (isHexadecimal) 16 else 10) ?: return null
        return value.takeIf { isAllowedCharacter(it) }
    }

    private fun isAllowedCharacter(value: Int): Boolean = when (value) {
        0x9, 0xA, 0xD, in 0x20..0xD7FF, in 0xE000..0xFFFD, in 0x1_0000..0x10_FFFF -> true
        else -> false
    }
}

/** Text helpers with the semantics of the reference client (JavaScript `\s` and `trim()`). */
internal object EcpText {
    /**
     * JavaScript whitespace: tab, line feed, vertical tab, form feed, carriage return, space,
     * no-break space, the Unicode space separators, line and paragraph separators and U+FEFF.
     */
    fun isWhitespace(scalar: Int): Boolean = when (scalar) {
        in 0x09..0x0D, 0x20, 0xA0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF -> true
        else -> false
    }

    fun isAsciiDigit(scalar: Int): Boolean = scalar in 0x30..0x39

    fun isAsciiHexDigit(scalar: Int): Boolean = when (scalar) {
        in 0x30..0x39, in 0x41..0x46, in 0x61..0x66 -> true
        else -> false
    }

    /** [text] without leading and trailing whitespace ([isWhitespace]; all of it is in the BMP). */
    fun trimmed(text: String): String = text.trim { isWhitespace(it.code) }

    /** Null for null and for the empty string. */
    fun nonEmpty(text: String?): String? = text?.takeIf { it.isNotEmpty() }

    /** The scalars from [start] (inclusive) to [end] (exclusive) as a string. */
    fun string(scalars: IntArray, start: Int, end: Int): String = String(scalars, start, end - start)
}
