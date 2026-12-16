// Ported from ios/Packages/Transport/Sources/Transport/HTTPSupport.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import java.io.ByteArrayOutputStream
import java.util.Locale

/** HTTP header rules shared by the HTTP and WebSocket clients. */
object HttpHeaderRules {
    private const val TOKEN_SYMBOLS = "!#$%&'*+-.^_`|~"

    /**
     * Header names lower-cased. Values of names that differ only in case are joined with ", " in the
     * sorted order of the original names, so the result is deterministic.
     */
    fun normalized(fields: Map<String, String>): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (name in fields.keys.sorted()) {
            val value = fields[name] ?: continue
            val key = name.lowercase(Locale.ROOT)
            val existing = result[key]
            result[key] = if (existing == null) value else "$existing, $value"
        }
        return result
    }

    /** True for an RFC 9110 field name: one or more token characters. */
    fun isValidName(name: String): Boolean = name.isNotEmpty() && name.all(::isTokenCharacter)

    /**
     * True when [value] cannot break the request framing: no CR, LF, NUL or other control characters
     * except horizontal tab.
     */
    fun isValidValue(value: String): Boolean = value.all { it == '\t' || (it >= ' ' && it != '\u007F') }

    /**
     * Throws [TransportError.InvalidUrl] (the request cannot be sent as given) when a header could
     * inject another header or break the request.
     */
    fun validate(headers: Map<String, String>) {
        for ((name, value) in headers) {
            if (!isValidName(name) || !isValidValue(value)) throw TransportError.InvalidUrl
        }
    }

    private fun isTokenCharacter(char: Char): Boolean =
        char in '0'..'9' || char in 'A'..'Z' || char in 'a'..'z' || char in TOKEN_SYMBOLS
}

/**
 * Collects a response body up to a byte limit, so a misbehaving TV cannot make us buffer more
 * ([HttpRequest.maximumResponseBytes]).
 */
class ResponseBodyAccumulator(limit: Int) {
    val limit: Int = limit.coerceAtLeast(0)
    private val buffer = ByteArrayOutputStream()

    /** The bytes collected so far. */
    val body: Bytes get() = Bytes.wrap(buffer.toByteArray())

    /** How many bytes were collected. */
    val size: Int get() = buffer.size()

    /**
     * Throws [TransportError.ResponseTooLarge] before any byte is read when the declared
     * Content-Length is over the limit (-1, unknown, passes).
     */
    fun checkDeclaredLength(length: Long) {
        if (length > limit) throw TransportError.ResponseTooLarge
    }

    /**
     * Appends [count] bytes of [chunk] from [offset]. Throws [TransportError.ResponseTooLarge], and
     * keeps nothing of the chunk, when the body would pass the limit.
     */
    fun append(chunk: ByteArray, offset: Int = 0, count: Int = chunk.size - offset) {
        if (count > limit - buffer.size()) throw TransportError.ResponseTooLarge
        buffer.write(chunk, offset, count)
    }

    /** Appends one byte (0..255), with the same limit. */
    fun appendByte(byte: Int) {
        if (buffer.size() >= limit) throw TransportError.ResponseTooLarge
        buffer.write(byte)
    }
}
