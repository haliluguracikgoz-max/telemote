// Ported from ios/Packages/Transport/Sources/TransportTesting/FixtureJSON.swift.
package app.telemote.transport.testing

import app.telemote.core.Bytes
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A JSON value for fixtures and scripted conversations. Equality is semantic: object key order,
 * whitespace and number spelling (`1` and `1.0`) do not matter. Numbers are doubles, exact for
 * integers up to 2^53. A separate type from the adapters' JSON model, so a test can use both.
 */
sealed class FixtureJson {
    data object Null : FixtureJson()

    data class Bool(val value: Boolean) : FixtureJson()

    /** A number; `-0` is stored as `0`, so the two compare equal as in JSON. */
    class Num(value: Double) : FixtureJson() {
        val value: Double = value + 0.0

        override fun equals(other: Any?): Boolean = other is Num && other.value == value

        override fun hashCode(): Int = value.hashCode()
    }

    data class Str(val value: String) : FixtureJson()

    data class Arr(val elements: List<FixtureJson>) : FixtureJson()

    data class Obj(val fields: Map<String, FixtureJson>) : FixtureJson()

    /** Compact JSON with sorted object keys: the same text for semantically equal values. */
    val jsonText: String
        get() = StringBuilder().also { write(it, this) }.toString()

    final override fun toString(): String = jsonText

    /**
     * True when every key and value of [pattern] appears here: objects may have extra keys, arrays
     * must have the same length and match element by element, scalars must be equal.
     */
    fun contains(pattern: FixtureJson): Boolean = when {
        this is Obj && pattern is Obj -> pattern.fields.all { (key, value) -> fields[key]?.contains(value) ?: false }
        this is Arr && pattern is Arr ->
            elements.size == pattern.elements.size &&
                elements.indices.all { elements[it].contains(pattern.elements[it]) }
        else -> this == pattern
    }

    operator fun get(key: String): FixtureJson? = (this as? Obj)?.fields?.get(key)

    operator fun get(index: Int): FixtureJson? = (this as? Arr)?.elements?.getOrNull(index)

    val stringValue: String? get() = (this as? Str)?.value

    val doubleValue: Double? get() = (this as? Num)?.value

    /** The number as a [Long] when it is integral and in range. */
    val longValue: Long?
        get() {
            val value = (this as? Num)?.value ?: return null
            if (value.isNaN() || value.isInfinite() || value % 1.0 != 0.0) return null
            if (value < -9.223372036854775808E18 || value >= 9.223372036854775808E18) return null
            return value.toLong()
        }

    /** The number as an [Int] when it is integral and in range. */
    val intValue: Int? get() = longValue?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

    val boolValue: Boolean? get() = (this as? Bool)?.value

    val arrayValue: List<FixtureJson>? get() = (this as? Arr)?.elements

    val objectValue: Map<String, FixtureJson>? get() = (this as? Obj)?.fields

    companion object {
        private val parser = Json
        private val numberPattern = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

        /** Parses JSON text (any value, not only objects and arrays). Null when it is not valid JSON. */
        fun parse(text: String): FixtureJson? {
            val element = try {
                parser.parseToJsonElement(text)
            } catch (_: IllegalArgumentException) {
                return null
            }
            return convert(element)
        }

        /** Parses UTF-8 JSON. Null when it is not valid UTF-8 or not valid JSON. */
        fun parse(bytes: Bytes): FixtureJson? {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val text = try {
                decoder.decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
            } catch (_: CharacterCodingException) {
                return null
            }
            return parse(text)
        }

        /**
         * A value from Kotlin values: null, [Boolean], [Number], [String], [FixtureJson], maps with
         * string keys, lists and arrays of those. Anything else throws [IllegalArgumentException].
         */
        fun of(value: Any?): FixtureJson = when (value) {
            null -> Null
            is FixtureJson -> value
            is Boolean -> Bool(value)
            is Number -> Num(value.toDouble())
            is String -> Str(value)
            is Map<*, *> -> Obj(
                value.entries.associate { (key, element) ->
                    require(key is String) { "JSON object keys are strings, not $key" }
                    key to of(element)
                },
            )
            is Iterable<*> -> Arr(value.map { of(it) })
            is Array<*> -> Arr(value.map { of(it) })
            else -> throw IllegalArgumentException("not a JSON value: ${value::class.simpleName}")
        }

        /** An object; a repeated key keeps its last value. */
        fun obj(vararg fields: Pair<String, Any?>): Obj = Obj(fields.associate { (key, value) -> key to of(value) })

        fun arr(vararg elements: Any?): Arr = Arr(elements.map { of(it) })

        private fun convert(element: JsonElement): FixtureJson? = when (element) {
            is JsonNull -> Null
            is JsonPrimitive -> if (element.isString) Str(element.content) else literal(element.content)
            is JsonArray -> Arr(element.map { convert(it) ?: return null })
            is JsonObject -> Obj(element.mapValues { (_, value) -> convert(value) ?: return null })
        }

        /** An unquoted token: kotlinx reads any bare word, so only JSON's literals and numbers pass. */
        private fun literal(token: String): FixtureJson? = when {
            token == "true" -> Bool(true)
            token == "false" -> Bool(false)
            numberPattern.matches(token) -> token.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { Num(it) }
            else -> null
        }

        private fun write(out: StringBuilder, value: FixtureJson) {
            when (value) {
                Null -> out.append("null")
                is Bool -> out.append(value.value)
                is Num -> out.append(number(value.value))
                is Str -> quote(out, value.value)
                is Arr -> {
                    out.append('[')
                    value.elements.forEachIndexed { index, element ->
                        if (index > 0) out.append(',')
                        write(out, element)
                    }
                    out.append(']')
                }
                is Obj -> {
                    out.append('{')
                    value.fields.keys.sorted().forEachIndexed { index, key ->
                        if (index > 0) out.append(',')
                        quote(out, key)
                        out.append(':')
                        write(out, value.fields.getValue(key))
                    }
                    out.append('}')
                }
            }
        }

        /** Whole numbers stay integers (`1`, not `1.0`), as a TV sends them. */
        private fun number(value: Double): String = when {
            !value.isFinite() -> "null"
            value % 1.0 == 0.0 && kotlin.math.abs(value) <= 9_007_199_254_740_992.0 -> value.toLong().toString()
            else -> value.toString()
        }

        private fun quote(out: StringBuilder, text: String) {
            out.append('"')
            for (char in text) {
                when (char) {
                    '"' -> out.append("\\\"")
                    '\\' -> out.append("\\\\")
                    '\n' -> out.append("\\n")
                    '\r' -> out.append("\\r")
                    '\t' -> out.append("\\t")
                    '\b' -> out.append("\\b")
                    '\u000C' -> out.append("\\f")
                    else -> if (char.code < 0x20) out.append("\\u%04x".format(char.code)) else out.append(char)
                }
            }
            out.append('"')
        }
    }
}

/** Re-decodes this value as [T] (for example a fixture section into a `@Serializable` test type). */
inline fun <reified T> FixtureJson.decode(): T = Fixtures.decoder.decodeFromString(jsonText)
