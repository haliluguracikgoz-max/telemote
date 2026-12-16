// Ported from ios/Packages/Discovery/Sources/Discovery/JSON/JSONValue.swift.
package app.telemote.discovery

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A JSON value read by shape rather than by a fixed schema: TV answers mix types and change between
 * firmware versions.
 */
internal sealed interface JsonValue {
    data object Null : JsonValue

    data class Bool(val value: Boolean) : JsonValue

    data class Num(val value: Double) : JsonValue

    data class Str(val value: String) : JsonValue

    data class Arr(val elements: List<JsonValue>) : JsonValue

    data class Obj(val fields: Map<String, JsonValue>) : JsonValue

    operator fun get(key: String): JsonValue? = (this as? Obj)?.fields?.get(key)

    val stringValue: String? get() = (this as? Str)?.value

    val isObject: Boolean get() = this is Obj

    /**
     * `"true"` and `"false"` (any case) or a JSON boolean; null for anything else. Samsung reports its
     * flags as strings.
     */
    val flag: Boolean?
        get() = when (this) {
            is Bool -> value
            is Str -> when (value.lowercase()) {
                "true" -> true
                "false" -> false
                else -> null
            }
            else -> null
        }

    companion object {
        const val MAXIMUM_BYTES = 262_144
        const val MAXIMUM_DEPTH = 32

        private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

        /**
         * Decodes [bytes] when they are at most [maximumBytes] long, valid UTF-8 and nest at most
         * [maximumDepth] deep. The depth is checked before decoding, so hostile input cannot exhaust
         * the stack. Like Swift's decoder it refuses what JSON does not allow: unescaped control
         * characters in strings, lone surrogate escapes, bare words and numbers out of range.
         */
        fun decode(
            bytes: ByteArray,
            maximumBytes: Int = MAXIMUM_BYTES,
            maximumDepth: Int = MAXIMUM_DEPTH,
        ): JsonValue? {
            if (bytes.size > maximumBytes) return null
            val scan = scan(bytes)
            if (scan.deepest > maximumDepth || scan.hasControlInString) return null
            val text = Utf8.decode(bytes) ?: return null
            val element = try {
                Json.parseToJsonElement(text)
            } catch (error: SerializationException) {
                return null
            } catch (error: IllegalArgumentException) {
                return null
            } catch (error: IndexOutOfBoundsException) {
                return null
            }
            return convert(element)
        }

        fun decode(text: String): JsonValue? = decode(text.toByteArray(Charsets.UTF_8))

        /** The deepest array or object nesting in [bytes], not counting brackets inside strings. */
        fun nestingDepth(bytes: ByteArray): Int = scan(bytes).deepest

        private class Scan(val deepest: Int, val hasControlInString: Boolean)

        private fun scan(bytes: ByteArray): Scan {
            var depth = 0
            var deepest = 0
            var isInString = false
            var isEscaped = false
            var hasControlInString = false
            for (raw in bytes) {
                val byte = raw.toInt() and 0xFF
                if (isInString) {
                    when {
                        isEscaped -> isEscaped = false
                        byte == '\\'.code -> isEscaped = true
                        byte == '"'.code -> isInString = false
                    }
                    if (byte < 0x20) hasControlInString = true
                    continue
                }
                when (byte) {
                    '"'.code -> isInString = true
                    '['.code, '{'.code -> {
                        depth += 1
                        deepest = maxOf(deepest, depth)
                    }
                    ']'.code, '}'.code -> depth -= 1
                }
            }
            return Scan(deepest, hasControlInString)
        }

        private fun convert(element: JsonElement): JsonValue? = when (element) {
            is JsonNull -> Null
            is JsonPrimitive -> primitive(element)
            is JsonArray -> Arr(element.map { convert(it) ?: return null })
            is JsonObject -> {
                val fields = LinkedHashMap<String, JsonValue>()
                for ((key, value) in element) {
                    if (hasLoneSurrogate(key)) return null
                    fields[key] = convert(value) ?: return null
                }
                Obj(fields)
            }
        }

        private fun primitive(element: JsonPrimitive): JsonValue? {
            val content = element.content
            if (element.isString) return if (hasLoneSurrogate(content)) null else Str(content)
            return when (content) {
                "true" -> Bool(true)
                "false" -> Bool(false)
                else -> {
                    if (!NUMBER.matches(content)) return null
                    val value = content.toDoubleOrNull() ?: return null
                    if (value.isFinite()) Num(value) else null
                }
            }
        }

        private fun hasLoneSurrogate(text: String): Boolean {
            var index = 0
            while (index < text.length) {
                val char = text[index]
                if (char.isHighSurrogate()) {
                    if (index + 1 >= text.length || !text[index + 1].isLowSurrogate()) return true
                    index += 2
                    continue
                }
                if (char.isLowSurrogate()) return true
                index += 1
            }
            return false
        }
    }
}
