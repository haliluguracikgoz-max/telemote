// Ported from ios/Packages/Protocols/Tests/SamsungTizenTests/SamsungFuzzSupport.swift.
package app.telemote.protocols.samsung

import app.telemote.protocols.support.JsonValue

/**
 * The limits every Samsung parser promises for any input, checked on fuzzed output
 * (docs/protocols/samsung.md §8).
 */
internal object SamsungParserRules {
    /** 1 to 256 printable ASCII characters ([SamsungEvent.normalizedToken]). */
    fun isToken(text: String): Boolean {
        val bytes = SamsungText.utf8(text)
        if (bytes.size !in 1..SamsungEvent.MAXIMUM_TOKEN_LENGTH) return false
        return bytes.all { it.toInt() in 0x21..0x7E }
    }

    /** The bidi controls [SamsungText.displayText] drops. */
    fun isBidiControl(codePoint: Int): Boolean = codePoint == 0x061C || codePoint == 0x200E ||
        codePoint == 0x200F || codePoint in 0x202A..0x202E || codePoint in 0x2066..0x2069

    fun isSpace(codePoint: Int?): Boolean = codePoint != null && SamsungText.isWhitespaceOrNewline(codePoint)

    /**
     * Safe to show: not empty, at most [maximumLength] characters, no control or bidi character and
     * no space first (a capped text may end in one).
     */
    fun isShowable(text: String, maximumLength: Int): Boolean {
        if (text.isEmpty() || SamsungText.characterCount(text) > maximumLength) return false
        if (isSpace(text.codePointAt(0))) return false
        return text.codePoints().allMatch { Character.getType(it) != Character.CONTROL.toInt() && !isBidiControl(it) }
    }

    /** An id of 1 to 128 UTF-16 code units and a clean name of at most 256 characters. */
    fun isApp(app: SamsungApp): Boolean = app.id.length in 1..SamsungEvent.MAXIMUM_APP_ID_LENGTH &&
        isShowable(app.name, SamsungEvent.MAXIMUM_APP_NAME_LENGTH) &&
        !isSpace(app.name.codePointBefore(app.name.length))

    /** What in a decoded event breaks the limits, or null. */
    fun eventViolation(event: SamsungEvent): String? = when {
        event is SamsungEvent.Connected && event.token != null && !isToken(event.token) -> "token"
        event is SamsungEvent.InstalledApps -> if (event.apps.all(::isApp)) null else "app"
        else -> null
    }

    /** What in the handshake's answer to its first message breaks the limits, or null. */
    fun outcomeViolation(outcome: SamsungHandshake.Outcome?): String? = when {
        outcome is SamsungHandshake.Outcome.Connected && outcome.token != null && !isToken(outcome.token) ->
            "handshake token"
        outcome == SamsungHandshake.Outcome.GaveUp -> "gave up after one message"
        else -> null
    }
}

/** Counts rule breaks and keeps the first three, so a broken rule fails once, with examples. */
class FuzzFindings {
    var count: Int = 0
        private set
    private val examples = ArrayList<String>()

    val isEmpty: Boolean get() = examples.isEmpty()

    val summary: String get() = "$count rule breaks, for example ${examples.joinToString("; ")}"

    /** Records [finding] for [input]; null records nothing. */
    fun note(finding: String?, input: String) {
        if (finding == null) return
        count += 1
        if (examples.size < 3) {
            examples.add("$finding: ${debugText(SamsungText.prefix(input, 160))}")
        }
    }

    private fun debugText(text: String): String = buildString {
        append('"')
        text.codePoints().forEach { codePoint ->
            if (codePoint in 0x20..0x7E) appendCodePoint(codePoint) else append("\\u{%X}".format(codePoint))
        }
        append('"')
    }
}

/** A step into a JSON value. */
sealed interface JsonStep {
    data class Key(val key: String) : JsonStep

    data class Index(val index: Int) : JsonStep
}

/** What a structural mutation does at a path. */
sealed interface JsonEdit {
    data object Remove : JsonEdit

    data class Put(val value: JsonValue) : JsonEdit
}

/**
 * Wrong types for any position: every JSON type, the edges the decoders check (200, 4, "true",
 * 2^53, 257 characters) and text that needs cleaning.
 */
object FuzzJson {
    val strangers: List<JsonValue> = listOf(
        JsonValue.Null, JsonValue.Bool(true), JsonValue.Bool(false), JsonValue.Num(0), JsonValue.Num(-1),
        JsonValue.Num(4), JsonValue.Num(200), JsonValue.Num(0.5), JsonValue.Num(1e300),
        JsonValue.Num(9_007_199_254_740_992.0), JsonValue.Str(""), JsonValue.Str(" "), JsonValue.Str("200"),
        JsonValue.Str("4"), JsonValue.Str("true"), JsonValue.Str("\u0000"), JsonValue.Str("7".repeat(257)),
        JsonValue.Str("\u202Ex\u0007\n"), JsonValue.Arr(emptyList()), JsonValue.Arr(JsonValue.Null, JsonValue.Str("x")),
        JsonValue.Obj(emptyMap()), JsonValue.Obj(mapOf("token" to JsonValue.Str("1"), "id" to JsonValue.Str("x"))),
    )

    /** Removal, then every stranger. */
    val edits: List<JsonEdit> = listOf(JsonEdit.Remove) + strangers.map(JsonEdit::Put)
}

/**
 * Paths to the values inside, the shallow ones first, at most [limit] and at most eight elements of
 * each array.
 */
fun JsonValue.paths(limit: Int): List<List<JsonStep>> {
    val result = ArrayList<List<JsonStep>>()
    val queue = ArrayList<Pair<JsonValue, List<JsonStep>>>()
    queue.add(this to emptyList())
    var next = 0
    while (next < queue.size && result.size < limit) {
        val (value, path) = queue[next]
        next += 1
        val children: List<Pair<JsonStep, JsonValue>> = when (value) {
            is JsonValue.Obj -> value.members.keys.sorted().map { JsonStep.Key(it) to value.members.getValue(it) }
            is JsonValue.Arr -> value.elements.take(8).mapIndexed { index, element -> JsonStep.Index(index) to element }
            else -> emptyList()
        }
        for ((step, child) in children) {
            result.add(path + step)
            queue.add(child to path + step)
        }
    }
    return result.take(limit)
}

/** A copy with [edit] applied at [path]; unchanged when the path leads nowhere. */
fun JsonValue.applying(edit: JsonEdit, path: List<JsonStep>): JsonValue {
    val step = path.firstOrNull() ?: return if (edit is JsonEdit.Put) edit.value else this
    val rest = path.drop(1)
    return when {
        this is JsonValue.Obj && step is JsonStep.Key -> {
            val member = members[step.key] ?: return this
            val copy = LinkedHashMap(members)
            if (rest.isEmpty() && edit == JsonEdit.Remove) copy.remove(step.key) else copy[step.key] = member.applying(edit, rest)
            JsonValue.Obj(copy)
        }
        this is JsonValue.Arr && step is JsonStep.Index && step.index in elements.indices -> {
            val copy = ArrayList(elements)
            if (rest.isEmpty() && edit == JsonEdit.Remove) {
                copy.removeAt(step.index)
            } else {
                copy[step.index] = elements[step.index].applying(edit, rest)
            }
            JsonValue.Arr(copy)
        }
        else -> this
    }
}

/** Random text for the decoders. */
object FuzzText {
    /**
     * Scalars parsers trip over: controls, separators, bidi and format characters, a combining mark,
     * noncharacters, private use, emoji, the last scalar and the characters JSON and URLs treat
     * specially.
     */
    val exotic: List<Int> = listOf(
        0x0, 0x1, 0x8, 0x9, 0xA, 0xD, 0x1F, 0x7F, 0x85, 0xA0, 0xAD,
        0x61C, 0x200B, 0x200D, 0x200E, 0x200F, 0x2028, 0x2029, 0x202A, 0x202E,
        0x2066, 0x2069, 0x3000, 0xFEFF, 0xFFFD, 0xFFFE, 0xFFFF, 0xE000, 0x301,
        0x1F600, 0x10FFFF,
    ) + "\"\\{}[]:,/=+%&#?".map { it.code }

    /** Half exotic, the rest printable ASCII or any scalar at all (never a lone surrogate). */
    fun scalar(random: SplitMix64): Int = when (random.below(4)) {
        0, 1 -> random.pick(exotic)
        2 -> 0x20 + random.below(0x5F)
        else -> random.below(0x11_0000).let { if (it in 0xD800..0xDFFF) 0xFFFD else it }
    }

    /** Up to [maximumLength] random scalars. */
    fun string(random: SplitMix64, maximumLength: Int): String {
        val result = StringBuilder()
        repeat(random.below(maximumLength + 1)) { result.appendCodePoint(scalar(random)) }
        return result.toString()
    }

    /** One to four exotic scalars put into [seed], replacing or between its scalars. */
    fun damage(seed: String, random: SplitMix64): String {
        val scalars = seed.codePoints().toArray().toMutableList()
        repeat(random.below(4) + 1) {
            val index = random.below(scalars.size + 1)
            val scalar = random.pick(exotic)
            if (index < scalars.size && random.below(2) == 0) scalars[index] = scalar else scalars.add(index, scalar)
        }
        return codePointString(scalars)
    }

    fun codePointString(codePoints: List<Int>): String {
        val result = StringBuilder(codePoints.size)
        codePoints.forEach { result.appendCodePoint(it) }
        return result.toString()
    }
}

/** Random damage to raw bytes (an HTTP body). */
object FuzzBytes {
    /**
     * NUL, quotes, brackets, lone continuation bytes, lead bytes without their continuation,
     * overlong and surrogate leads, and bytes never valid in UTF-8.
     */
    val nasty: List<Byte> = listOf(
        0x00, 0x22, 0x5C, 0x7B, 0x7D, 0x5B, 0x5D, 0x80, 0xBF, 0xC0,
        0xC1, 0xC3, 0xE2, 0xED, 0xF0, 0xF4, 0xF5, 0xFE, 0xFF,
    ).map { it.toByte() }

    /**
     * One to four edits: replace, insert, delete or repeat a run, cut the rest, or put a byte order
     * mark first.
     */
    fun damage(seed: ByteArray, random: SplitMix64): ByteArray {
        val bytes = seed.toMutableList()
        repeat(random.below(4) + 1) {
            val index = random.below(bytes.size + 1)
            val byte = if (random.below(2) == 0) random.pick(nasty) else random.byte()
            when (random.below(6)) {
                0 -> if (index < bytes.size) bytes[index] = byte else repeatRun(bytes, index, random)
                1 -> bytes.add(index, byte)
                2 -> if (index < bytes.size) {
                    bytes.subList(index, minOf(bytes.size, index + 1 + random.below(8))).clear()
                } else {
                    repeatRun(bytes, index, random)
                }
                3 -> bytes.subList(index, bytes.size).clear()
                4 -> bytes.addAll(0, listOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                else -> repeatRun(bytes, index, random)
            }
        }
        return bytes.toByteArray()
    }

    /** Repeats up to 31 bytes from [index] (the Swift switch's `default`). */
    private fun repeatRun(bytes: MutableList<Byte>, index: Int, random: SplitMix64) {
        val end = minOf(bytes.size, index + random.below(32))
        bytes.addAll(index, ArrayList(bytes.subList(index, end)))
    }
}
