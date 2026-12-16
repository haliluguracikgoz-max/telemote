// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGFuzzTests+Structure.swift.
package app.telemote.protocols.lg

import app.telemote.core.TVError
import app.telemote.protocols.support.JsonValue
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Structural fuzzing: every fixture frame from the TV cut short, and its fields replaced by values of
 * the wrong type. The codec drops what it cannot use, and every parser of TV data keeps the bounds it
 * promises ([LgBounds.brokenBounds]).
 */
internal class LgFuzzStructureTest {
    /** Every fixture frame from the TV cut short: an incomplete frame is never taken for a message. */
    @Test
    fun cutFramesAreNeverMessages() = runTest {
        val frames = SsapCodecTest.mainFrames("tv").map { it.second.jsonText }
        assertTrue(frames.size >= 120)
        val accepted = ArrayList<String>()
        for ((index, frame) in frames.withIndex()) {
            if (index % 8 == 0) yield()
            val scalars = frame.codePoints().toArray()
            for (length in cutLengths(scalars.size)) {
                val cut = String(scalars, 0, length)
                if (LgFuzz.decodeOrNull(cut) != null) accepted.add(cut)
            }
        }
        assertTrue(accepted.isEmpty(), "${accepted.take(3)}")
    }

    /**
     * `type`, `id`, `payload` and `error` of every fixture frame replaced by each wrong value: the
     * codec drops the frame or fails the request it answers, and never passes such a payload on.
     */
    @Test
    fun wrongTypesInFrameFieldsNeverPass() = runTest {
        val broken = ArrayList<String>()
        for ((index, frame) in fixtureFrames().withIndex()) {
            if (index % 8 == 0) yield()
            val type = frame["type"]?.stringValue ?: "?"
            for (key in listOf("type", "id", "payload", "error")) {
                for (value in WRONG_VALUES) {
                    val text = encodeOrNull(replacing(listOf(Step.Key(key)), frame, value)) ?: continue
                    val problem = problem(text, frame, key, value) ?: continue
                    broken.add("$type: $key = ${short(value)}: $problem")
                }
            }
        }
        assertTrue(broken.isEmpty(), "${broken.take(5)}")
    }

    /**
     * Every member of every fixture payload, five levels deep, replaced by each wrong value: every
     * parser of TV data keeps its bounds.
     */
    @Test
    fun wrongTypesInPayloadsKeepEveryParserInBounds() = runTest {
        val payloads = fixtureFrames().mapNotNull { it["payload"] }
        val broken = ArrayList<String>()
        var checked = 0
        for (payload in payloads) {
            for (path in paths(payload)) {
                checked += 1
                if (checked % 32 == 0) yield()
                val label = path.joinToString("")
                for (value in WRONG_VALUES) {
                    val mutated = replacing(path, payload, value).objectValue.orEmpty()
                    LgBounds.brokenBounds(mutated).forEach { broken.add("$label = ${short(value)}: $it") }
                }
            }
        }
        assertTrue(checked >= 400)
        assertTrue(broken.isEmpty(), "${broken.take(5)}")
    }

    /** One step into a JSON value: an object member or an array element. */
    sealed interface Step {
        data class Key(val key: String) : Step {
            override fun toString(): String = ".$key"
        }

        data class Index(val index: Int) : Step {
            override fun toString(): String = "[$index]"
        }
    }

    companion object {
        /** Values a TV could send where another type belongs, and strings that must be cleaned or refused. */
        val WRONG_VALUES: List<JsonValue> = listOf(
            JsonValue.Null,
            JsonValue.Bool(true),
            JsonValue.Bool(false),
            JsonValue.Num(0.0),
            JsonValue.Num(-1.0),
            JsonValue.Num(0.5),
            JsonValue.Num(-0.0),
            JsonValue.Num(1e308),
            JsonValue.Num(-1e308),
            JsonValue.Num(9_007_199_254_740_993.0),
            JsonValue.Str(""),
            JsonValue.Str(" "),
            JsonValue.Str("x"),
            JsonValue.Str("-1"),
            JsonValue.Str("true"),
            JsonValue.Str("\u0000\u001B[2J‮ "),
            JsonValue.Str("‮gnp.exe⁦"),
            JsonValue.Str("A".repeat(4_096)),
            JsonValue.Str("http://203.0.113.7/icon.png"),
            JsonValue.Str("wss://203.0.113.7:3001/resources/abc/netinput.pointer.sock"),
            JsonValue.Arr(emptyList()),
            JsonValue.Arr(listOf(JsonValue.Null)),
            JsonValue.Arr(listOf(JsonValue.Str("x"), JsonValue.Num(1.0))),
            JsonValue.Obj(emptyMap()),
            JsonValue.Obj(mapOf("" to JsonValue.Null)),
            JsonValue.Obj(mapOf("id" to JsonValue.Num(1.0), "title" to JsonValue.Obj(emptyMap()))),
            nested(depth = 40),
        )

        /** The fixture frames from the TV on the main socket, as the codec reads them. */
        fun fixtureFrames(): List<JsonValue> =
            SsapCodecTest.mainFrames("tv").map { JsonValue.parse(it.second.jsonText, SsapCodec.LIMITS) }

        /**
         * Every length below [count] up to 1,024 characters; for longer frames about 1,024 lengths
         * spread evenly, and the last 64, where the closing brackets are.
         */
        fun cutLengths(count: Int): List<Int> {
            if (count <= 1_024) return (0 until count).toList()
            val spread = (0 until count step (count / 1_024 + 1)).toSet()
            return (spread + ((count - 64) until count)).sorted()
        }

        /** Arrays nested [depth] deep, deeper than `SsapCodec` reads. */
        fun nested(depth: Int): JsonValue {
            var value: JsonValue = JsonValue.Arr(emptyList())
            repeat(depth) { value = JsonValue.Arr(listOf(value)) }
            return value
        }

        /** Paths to the members of [value], five levels deep; in arrays, the first and the last element. */
        fun paths(value: JsonValue, depth: Int = 0): List<List<Step>> {
            if (depth >= 5) return emptyList()
            val children: List<Pair<Step, JsonValue>> = when (value) {
                is JsonValue.Obj -> value.members.entries.sortedBy { it.key }.map { Step.Key(it.key) to it.value }
                is JsonValue.Arr -> if (value.elements.isEmpty()) {
                    emptyList()
                } else {
                    setOf(0, value.elements.size - 1).sorted().map { Step.Index(it) to value.elements[it] }
                }
                else -> emptyList()
            }
            val result = ArrayList<List<Step>>()
            for ((step, child) in children) {
                result.add(listOf(step))
                paths(child, depth + 1).forEach { result.add(listOf(step) + it) }
            }
            return result
        }

        /** [value] with the member at [path] replaced by [replacement]. */
        fun replacing(path: List<Step>, value: JsonValue, replacement: JsonValue): JsonValue {
            val step = path.firstOrNull() ?: return replacement
            val rest = path.drop(1)
            return when {
                step is Step.Key && value is JsonValue.Obj -> {
                    val member = replacing(rest, value.members[step.key] ?: JsonValue.Null, replacement)
                    JsonValue.Obj(value.members + (step.key to member))
                }
                step is Step.Index && value is JsonValue.Arr && step.index in value.elements.indices -> {
                    val elements = value.elements.toMutableList()
                    elements[step.index] = replacing(rest, elements[step.index], replacement)
                    JsonValue.Arr(elements)
                }
                else -> value
            }
        }

        /** The JSON text, or null when the value cannot be written. */
        fun encodeOrNull(value: JsonValue): String? = try {
            value.jsonString()
        } catch (_: TVError) {
            null
        }

        /** A value for a failure message: its JSON, cut to 40 characters. */
        fun short(value: JsonValue): String = (encodeOrNull(value) ?: "?").take(40)

        /**
         * What is wrong with how the codec read [text], which is [frame] with [key] set to [value];
         * null when nothing is.
         */
        fun problem(text: String, frame: JsonValue, key: String, value: JsonValue): String? {
            val decoded = LgFuzz.decodeOrNull(text)
            val id = decoded?.testId
            if (id != null && LgText.utf8Length(id) > SsapCodec.MAXIMUM_ID_LENGTH) {
                return "an id of ${LgText.utf8Length(id)} bytes"
            }
            if (decoded is SsapInbound.Error &&
                LgText.characterCount(decoded.error.message) > SsapError.MAXIMUM_MESSAGE_LENGTH
            ) {
                return "an error message of ${LgText.characterCount(decoded.error.message)} characters"
            }
            val dropped = decoded == null || decoded is SsapInbound.Invalid
            val passes = when (key) {
                "type" -> decoded == null || (value.stringValue != null && decoded == SsapInbound.Ignored)
                "id" -> isUsableId(value) || decoded == null
                "payload" -> value.objectValue != null || value.isNull || dropped
                else -> frame["type"]?.stringValue != "error" || value.stringValue != null || dropped
            }
            return if (passes) null else "read as ${decoded?.let(SsapCodecTest::kind) ?: "nothing"}"
        }

        /** An id `SsapCodec` takes: none, a string of 64 bytes at most, or a whole number. */
        fun isUsableId(value: JsonValue): Boolean = when (value) {
            JsonValue.Null -> true
            is JsonValue.Str -> LgText.utf8Length(value.value) <= SsapCodec.MAXIMUM_ID_LENGTH
            is JsonValue.Num -> value.longValue != null
            else -> false
        }
    }
}
