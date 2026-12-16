// Ported from ios/Packages/Protocols/Sources/ProtocolSupport/BoundedJSON.swift.
package app.telemote.protocols.support

import app.telemote.core.Bytes
import app.telemote.core.TVError
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer

/**
 * Size and nesting limits for JSON from a TV. Input over a limit is rejected before parsing, so a
 * broken or hostile TV cannot exhaust memory or the stack.
 */
data class JsonLimits(
    val maximumBytes: Int,
    /** Deepest allowed nesting of arrays and objects. */
    val maximumDepth: Int,
) {
    companion object {
        /** One control message: a WebSocket frame or a small HTTP body. */
        val MESSAGE: JsonLimits = JsonLimits(maximumBytes = 256 * 1_024, maximumDepth = 32)

        /** A bulk document: an app list with icon URLs, a channel list. */
        val DOCUMENT: JsonLimits = JsonLimits(maximumBytes = 4 * 1_024 * 1_024, maximumDepth = 48)

        /**
         * The longest number accepted, in bytes, under every limit. A `Double` needs about 25 at
         * most (17 significant digits, sign, point and exponent), and no TV sends a longer one;
         * converting a number of thousands of digits takes arbitrary-precision arithmetic, so such a
         * frame is refused before it is read.
         */
        const val MAXIMUM_NUMBER_LENGTH: Int = 128
    }
}

/**
 * Defensive JSON decoding for adapters. Every failure is a [TVError.ProtocolViolation] with a static
 * description (never the payload).
 */
object BoundedJson {
    /**
     * The format [decode] uses by default: unknown keys are ignored and one trailing comma is
     * accepted, as Foundation's `JSONDecoder` does on iOS.
     */
    @OptIn(ExperimentalSerializationApi::class)
    val json: Json = Json {
        ignoreUnknownKeys = true
        allowTrailingComma = true
    }

    /**
     * Checks [bytes] against [limits] without building anything: the size, then the nesting depth
     * (brackets outside strings), bracket balance and the length of every number
     * ([JsonLimits.MAXIMUM_NUMBER_LENGTH]). It does not check full JSON syntax.
     */
    fun validate(bytes: ByteArray, limits: JsonLimits) {
        if (bytes.size > limits.maximumBytes) throw TVError.ProtocolViolation("JSON too large")
        scan(bytes, limits.maximumDepth)?.let { throw TVError.ProtocolViolation(it) }
    }

    /** Decodes a [T] from [bytes] after [validate]. */
    fun <T> decode(
        deserializer: DeserializationStrategy<T>,
        bytes: ByteArray,
        limits: JsonLimits = JsonLimits.MESSAGE,
        json: Json = this.json,
    ): T {
        validate(bytes, limits)
        return decodeValidated(deserializer, String(bytes, Charsets.UTF_8), json)
    }

    /** Decodes a [T] from [bytes] (an HTTP body, a binary frame) after [validate]. */
    fun <T> decode(
        deserializer: DeserializationStrategy<T>,
        bytes: Bytes,
        limits: JsonLimits = JsonLimits.MESSAGE,
        json: Json = this.json,
    ): T {
        if (bytes.size > limits.maximumBytes) throw TVError.ProtocolViolation("JSON too large")
        return decode(deserializer, bytes.toByteArray(), limits, json)
    }

    /** Decodes a [T] from a JSON [text] (a WebSocket text frame) after [validate]. */
    fun <T> decode(
        deserializer: DeserializationStrategy<T>,
        text: String,
        limits: JsonLimits = JsonLimits.MESSAGE,
        json: Json = this.json,
    ): T {
        val bytes = utf8(text, limits)
        validate(bytes, limits)
        return decodeValidated(deserializer, text, json)
    }

    /** Decodes a `@Serializable` [T] from a JSON [text] after [validate]. */
    inline fun <reified T> decode(text: String, limits: JsonLimits = JsonLimits.MESSAGE): T =
        decode(serializer<T>(), text, limits)

    /** Decodes a `@Serializable` [T] from [bytes] after [validate]. */
    inline fun <reified T> decode(bytes: Bytes, limits: JsonLimits = JsonLimits.MESSAGE): T =
        decode(serializer<T>(), bytes, limits)

    /**
     * The UTF-8 bytes of [text], refusing a text over [limits] before encoding it (a UTF-8 encoding
     * is at least as long as the text's UTF-16 length).
     */
    internal fun utf8(text: String, limits: JsonLimits): ByteArray {
        if (text.length > limits.maximumBytes) throw TVError.ProtocolViolation("JSON too large")
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > limits.maximumBytes) throw TVError.ProtocolViolation("JSON too large")
        return bytes
    }

    private fun <T> decodeValidated(deserializer: DeserializationStrategy<T>, text: String, json: Json): T =
        try {
            json.decodeFromString(deserializer, text)
        } catch (_: RuntimeException) {
            // SerializationException, a value a contract type refuses (IllegalArgumentException),
            // or a number that does not fit (NumberFormatException).
            throw TVError.ProtocolViolation("Undecodable JSON")
        }

    private fun scan(bytes: ByteArray, maximumDepth: Int): String? {
        var depth = 0
        var inString = false
        var escaped = false
        var numberLength = 0
        for (signed in bytes) {
            val byte = signed.toInt() and 0xFF
            if (inString) {
                when {
                    escaped -> escaped = false
                    byte == '\\'.code -> escaped = true
                    byte == '"'.code -> inString = false
                }
                continue
            }
            when (byte) {
                '"'.code -> inString = true
                '['.code, '{'.code -> {
                    depth += 1
                    if (depth > maximumDepth) return "JSON nested too deeply"
                }
                ']'.code, '}'.code -> {
                    depth -= 1
                    if (depth < 0) return "Unbalanced JSON"
                }
                else -> {
                    numberLength = if (isNumberByte(byte)) numberLength + 1 else 0
                    if (numberLength > JsonLimits.MAXIMUM_NUMBER_LENGTH) return "JSON number too long"
                    continue
                }
            }
            numberLength = 0
        }
        return if (depth == 0 && !inString) null else "Truncated JSON"
    }

    /** Digits, sign, decimal point and exponent: the bytes a JSON number is made of. */
    private fun isNumberByte(byte: Int): Boolean =
        byte in '0'.code..'9'.code || byte == '+'.code || byte == '-'.code || byte == '.'.code ||
            byte == 'e'.code || byte == 'E'.code
}
