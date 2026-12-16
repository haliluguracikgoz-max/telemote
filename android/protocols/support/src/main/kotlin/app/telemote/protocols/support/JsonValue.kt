// Ported from ios/Packages/Protocols/Sources/ProtocolSupport/JSONValue.swift.
package app.telemote.protocols.support

import app.telemote.core.Bytes
import app.telemote.core.TVError
import app.telemote.core.encodeUtf8
import kotlin.math.abs
import kotlin.math.floor
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A parsed JSON value, for loosely structured TV messages (SSAP payloads, Samsung events), and for
 * building outgoing frames:
 * ```
 * val frame = jsonObject {
 *     put("type", "request")
 *     put("id", id)
 *     put("uri", "ssap://audio/volumeUp")
 * }
 * ```
 * Numbers are `Double`, so integers above 2^53 lose precision. Parse untrusted input with [parse],
 * which checks size and depth limits first and then reads the bytes in one pass, so large lists
 * parse quickly. Inside a `@Serializable` type, a property of this type takes any JSON value.
 */
@Serializable(with = JsonValueSerializer::class)
sealed interface JsonValue {
    data object Null : JsonValue

    data class Bool(val value: Boolean) : JsonValue

    /** A number. Equality is numeric, so `-0` equals `0`, as in JSON. */
    class Num(val value: Double) : JsonValue {
        constructor(value: Int) : this(value.toDouble())

        constructor(value: Long) : this(value.toDouble())

        override fun equals(other: Any?): Boolean = other is Num && other.value == value

        override fun hashCode(): Int = if (value == 0.0) 0 else value.hashCode()

        override fun toString(): String = "Num($value)"
    }

    data class Str(val value: String) : JsonValue

    data class Arr(val elements: List<JsonValue>) : JsonValue {
        constructor(vararg elements: JsonValue) : this(elements.toList())
    }

    /** An object. A repeated key keeps the last value. */
    data class Obj(val members: Map<String, JsonValue>) : JsonValue

    /** The member [key] of an object; null for other values or a missing key. */
    operator fun get(key: String): JsonValue? = (this as? Obj)?.members?.get(key)

    /** The element at [index] of an array; null for other values or an index out of range. */
    operator fun get(index: Int): JsonValue? = (this as? Arr)?.elements?.getOrNull(index)

    val stringValue: String? get() = (this as? Str)?.value

    val doubleValue: Double? get() = (this as? Num)?.value

    /** The number when it is a whole number that fits in [Int]. */
    val intValue: Int?
        get() {
            val value = doubleValue ?: return null
            return if (JsonNumbers.isWhole(value) && value >= Int.MIN_VALUE && value <= Int.MAX_VALUE) {
                value.toInt()
            } else {
                null
            }
        }

    /** The number when it is a whole number that fits in [Long] (Swift's 64-bit `Int`). */
    val longValue: Long?
        get() {
            val value = doubleValue ?: return null
            return if (JsonNumbers.isWhole(value) && value >= -JsonNumbers.TWO_TO_63 && value < JsonNumbers.TWO_TO_63) {
                value.toLong()
            } else {
                null
            }
        }

    val boolValue: Boolean? get() = (this as? Bool)?.value

    val arrayValue: List<JsonValue>? get() = (this as? Arr)?.elements

    val objectValue: Map<String, JsonValue>? get() = (this as? Obj)?.members

    val isNull: Boolean get() = this == Null

    /** Compact JSON with sorted keys, so frames are deterministic in tests and fixtures. */
    fun jsonString(): String = StringBuilder().also { JsonWriter.write(this, it) }.toString()

    /** [jsonString] as UTF-8 bytes. */
    fun jsonBytes(): Bytes = jsonString().encodeUtf8()

    companion object {
        /** Parses untrusted UTF-8 JSON after checking [limits]. Fails with [TVError.ProtocolViolation]. */
        fun parse(bytes: ByteArray, limits: JsonLimits = JsonLimits.MESSAGE): JsonValue {
            BoundedJson.validate(bytes, limits)
            return JsonReader.read(bytes, limits.maximumDepth) ?: throw TVError.ProtocolViolation("Undecodable JSON")
        }

        /** Parses untrusted UTF-8 JSON (a WebSocket binary frame, an HTTP body) after checking [limits]. */
        fun parse(bytes: Bytes, limits: JsonLimits = JsonLimits.MESSAGE): JsonValue {
            if (bytes.size > limits.maximumBytes) throw TVError.ProtocolViolation("JSON too large")
            return parse(bytes.toByteArray(), limits)
        }

        /** Parses an untrusted JSON text (a WebSocket text frame) after checking [limits]. */
        fun parse(text: String, limits: JsonLimits = JsonLimits.MESSAGE): JsonValue =
            parse(BoundedJson.utf8(text, limits), limits)
    }
}

internal object JsonNumbers {
    /** 2^63: the first whole number past [Long.MAX_VALUE]. */
    const val TWO_TO_63 = 9.223372036854775807E18

    /** 2^53: every whole number up to it is exact in a `Double`. */
    private const val MAXIMUM_SAFE_INTEGER = 9_007_199_254_740_992.0

    fun isWhole(value: Double): Boolean = value.isFinite() && value == floor(value)

    /** Whether [value] goes out as a whole number without a fraction ("5", not "5.0"). */
    fun isPlainInteger(value: Double): Boolean = abs(value) <= MAXIMUM_SAFE_INTEGER && isWhole(value)
}

/** Builds a JSON object: `jsonObject { put("type", "request"); put("id", 7) }`. */
fun jsonObject(build: JsonObjectBuilder.() -> Unit): JsonValue.Obj = JsonObjectBuilder().apply(build).build()

/** A JSON array of [elements]. */
fun jsonArray(vararg elements: JsonValue): JsonValue.Arr = JsonValue.Arr(elements.toList())

/** Collects the members of [jsonObject]. A repeated key keeps the last value. */
class JsonObjectBuilder internal constructor() {
    private val members = LinkedHashMap<String, JsonValue>()

    fun put(key: String, value: JsonValue) {
        members[key] = value
    }

    fun put(key: String, value: String) = put(key, JsonValue.Str(value))

    fun put(key: String, value: Int) = put(key, JsonValue.Num(value))

    fun put(key: String, value: Long) = put(key, JsonValue.Num(value))

    fun put(key: String, value: Double) = put(key, JsonValue.Num(value))

    fun put(key: String, value: Boolean) = put(key, JsonValue.Bool(value))

    /** Adds a nested object. */
    fun putObject(key: String, build: JsonObjectBuilder.() -> Unit) = put(key, jsonObject(build))

    internal fun build(): JsonValue.Obj = JsonValue.Obj(LinkedHashMap(members))
}

/** Writes compact JSON with sorted keys, without escaping `/`. */
internal object JsonWriter {
    private const val HEX = "0123456789abcdef"

    fun write(value: JsonValue, out: StringBuilder) {
        when (value) {
            JsonValue.Null -> out.append("null")
            is JsonValue.Bool -> out.append(if (value.value) "true" else "false")
            is JsonValue.Num -> writeNumber(value.value, out)
            is JsonValue.Str -> writeString(value.value, out)
            is JsonValue.Arr -> {
                out.append('[')
                value.elements.forEachIndexed { index, element ->
                    if (index > 0) out.append(',')
                    write(element, out)
                }
                out.append(']')
            }
            is JsonValue.Obj -> {
                out.append('{')
                value.members.keys.sorted().forEachIndexed { index, key ->
                    if (index > 0) out.append(',')
                    writeString(key, out)
                    out.append(':')
                    write(value.members.getValue(key), out)
                }
                out.append('}')
            }
        }
    }

    private fun writeNumber(value: Double, out: StringBuilder) {
        if (!value.isFinite()) throw TVError.ProtocolViolation("Unencodable JSON")
        // Whole numbers go out without a fraction ("5", not "5.0"): some TVs reject "5.0".
        if (JsonNumbers.isPlainInteger(value)) out.append(value.toLong()) else out.append(value.toString())
    }

    fun writeString(text: String, out: StringBuilder) {
        out.append('"')
        for (char in text) {
            when {
                char == '"' -> out.append("\\\"")
                char == '\\' -> out.append("\\\\")
                char == '\n' -> out.append("\\n")
                char == '\r' -> out.append("\\r")
                char == '\t' -> out.append("\\t")
                char == '\b' -> out.append("\\b")
                char.code == 0x0C -> out.append("\\f")
                char.code < 0x20 -> {
                    out.append("\\u00").append(HEX[char.code ushr 4]).append(HEX[char.code and 0x0F])
                }
                else -> out.append(char)
            }
        }
        out.append('"')
    }
}

/**
 * Reads and writes a [JsonValue] through kotlinx.serialization's JSON format, so it can be a
 * property of a `@Serializable` message type. JSON only. A bare literal that is not `true`,
 * `false`, `null` or a JSON number fails, as it does in [JsonValue.parse].
 */
object JsonValueSerializer : KSerializer<JsonValue> {
    override val descriptor: SerialDescriptor = JsonElement.serializer().descriptor

    override fun serialize(encoder: Encoder, value: JsonValue) {
        val output = encoder as? JsonEncoder ?: throw SerializationException("JsonValue is JSON only")
        output.encodeJsonElement(toElement(value))
    }

    override fun deserialize(decoder: Decoder): JsonValue {
        val input = decoder as? JsonDecoder ?: throw SerializationException("JsonValue is JSON only")
        return fromElement(input.decodeJsonElement())
    }

    private fun toElement(value: JsonValue): JsonElement = when (value) {
        JsonValue.Null -> JsonNull
        is JsonValue.Bool -> JsonPrimitive(value.value)
        is JsonValue.Num -> when {
            !value.value.isFinite() -> throw SerializationException("Unencodable JSON")
            JsonNumbers.isPlainInteger(value.value) -> JsonPrimitive(value.value.toLong())
            else -> JsonPrimitive(value.value)
        }
        is JsonValue.Str -> JsonPrimitive(value.value)
        is JsonValue.Arr -> JsonArray(value.elements.map(::toElement))
        is JsonValue.Obj -> JsonObject(value.members.toSortedMap().mapValues { toElement(it.value) })
    }

    private fun fromElement(element: JsonElement): JsonValue = when (element) {
        JsonNull -> JsonValue.Null
        is JsonPrimitive -> when {
            element.isString -> JsonValue.Str(element.content)
            element.content == "true" -> JsonValue.Bool(true)
            element.content == "false" -> JsonValue.Bool(false)
            else -> JsonReader.number(element.content)?.let(JsonValue::Num)
                ?: throw SerializationException("Not a JSON value")
        }
        is JsonArray -> JsonValue.Arr(element.map(::fromElement))
        is JsonObject -> JsonValue.Obj(element.mapValues { fromElement(it.value) })
    }
}
