package app.telemote.protocols.support

import app.telemote.core.TVError
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.serialization.builtins.serializer
import org.junit.jupiter.api.Test

/** Ported from the "JSON fuzzing" suite of ProtocolSupportTests/JSONTests.swift. */
class JsonFuzzTest {
    @Test
    fun randomBytesNeverCrash() {
        val random = Random(0x5EED)
        repeat(2_000) {
            expectParsedOrRejected(random.nextBytes(random.nextInt(0, 257)))
        }
    }

    @Test
    fun mutatedMessagesNeverCrash() {
        val random = Random(42)
        repeat(4_000) {
            val bytes = SEEDS[random.nextInt(SEEDS.size)].toByteArray().toMutableList()
            repeat(random.nextInt(1, 9)) { mutate(bytes, random) }
            expectParsedOrRejected(bytes.toByteArray())
        }
    }

    /**
     * Whatever kotlinx.serialization reads (with a trailing comma allowed, as the iOS decoder does)
     * the reader reads the same, and what it rejects the reader rejects too. Documents with bytes
     * outside printable ASCII are left out: kotlinx keeps raw control characters inside strings,
     * which JSON forbids and the reader refuses.
     */
    @Test
    fun theReaderAgreesWithKotlinxSerialization() {
        val random = Random(0xC0FFEE)
        var compared = 0
        repeat(4_000) {
            val bytes = SEEDS[random.nextInt(SEEDS.size)].toByteArray().toMutableList()
            repeat(random.nextInt(1, 4)) { mutate(bytes, random) }
            if (bytes.any { it < 0x20 || it > 0x7E }) return@repeat
            val text = bytes.toByteArray().toString(Charsets.UTF_8)
            val read = runCatching { JsonValue.parse(text) }.getOrNull()
            val decoded = runCatching { BoundedJson.decode(JsonValueSerializer, text) }.getOrNull()
            assertEquals(decoded, read, text)
            if (decoded != null) compared += 1
        }
        assertTrue(compared > 100, "$compared")
    }

    @Test
    fun nestingBombsAreRejectedBeforeParsing() {
        val bomb = "[".repeat(200_000) + "]".repeat(200_000)
        val limits = JsonLimits(maximumBytes = 1_000_000, maximumDepth = 32)
        val error = assertFailsWith<TVError> { JsonValue.parse(bomb, limits) }
        assertEquals(TVError.ProtocolViolation("JSON nested too deeply"), error)
    }

    @Test
    fun everyTruncatedMessageIsRejected() {
        for (seed in SEEDS) {
            val bytes = seed.toByteArray()
            for (length in 0 until bytes.size) {
                assertFailsWith<TVError.ProtocolViolation>("$length bytes of $seed") {
                    JsonValue.parse(bytes.copyOf(length))
                }
            }
        }
    }

    @Test
    fun oversizedFramesAreRejectedBeforeReading() {
        val tooLarge = TVError.ProtocolViolation("JSON too large")
        for (limits in listOf(JsonLimits.MESSAGE, JsonLimits.DOCUMENT)) {
            val fitting = stringFrame(limits.maximumBytes)
            assertEquals(limits.maximumBytes - 2, JsonValue.parse(fitting, limits).stringValue?.length)
            val oversized = stringFrame(limits.maximumBytes + 1)
            val bytes = oversized.toByteArray()
            assertEquals(tooLarge, assertFailsWith<TVError> { JsonValue.parse(oversized, limits) })
            assertEquals(tooLarge, assertFailsWith<TVError> { JsonValue.parse(bytes, limits) })
            assertEquals(tooLarge, assertFailsWith<TVError> { BoundedJson.decode<String>(oversized, limits) })
            assertEquals(tooLarge, assertFailsWith<TVError> { BoundedJson.decode(String.serializer(), bytes, limits) })
        }
    }

    /**
     * Frames just under the message limit that keep a reader busiest. Each one parses (or is
     * rejected) in a fraction of the time allowed.
     */
    @Test
    fun theHardestFramesUnderTheLimitParseQuickly() {
        val size = JsonLimits.MESSAGE.maximumBytes - 64
        // JSON escapes (a backslash, `u` and four hex digits): one letter, and a surrogate pair.
        val letter = JsonReaderTest.U + "00e9"
        val surrogates = JsonReaderTest.U + "d83d" + JsonReaderTest.U + "de00"
        val keys = (0 until size / 16).joinToString(",") { "\"k$it\":0" }
        val frames = listOf(
            "[${"0,".repeat(size / 2)}0]",
            "[${"[],".repeat(size / 3)}[]]",
            "\"${letter.repeat(size / 6)}\"",
            "\"${surrogates.repeat(size / 12)}\"",
            "\"${"é".repeat(size / 2)}\"",
            "${" ".repeat(size)}null",
            "{$keys}",
        )
        val started = TimeSource.Monotonic.markNow()
        for (frame in frames) {
            assertTrue(frame.toByteArray().size <= JsonLimits.MESSAGE.maximumBytes)
            JsonValue.parse(frame)
        }
        val error = assertFailsWith<TVError> { JsonValue.parse("7".repeat(size)) }
        assertEquals(TVError.ProtocolViolation("JSON number too long"), error)
        val elapsed = started.elapsedNow()
        // Generous for a shared CI runner.
        assertTrue(elapsed < 5.seconds, "$elapsed")
    }

    private fun stringFrame(bytes: Int): String = "\"${"a".repeat(bytes - 2)}\""

    private fun mutate(bytes: MutableList<Byte>, random: Random) {
        when (random.nextInt(4)) {
            0 -> if (bytes.isNotEmpty()) bytes.removeAt(random.nextInt(bytes.size)) else truncate(bytes, random)
            1 -> bytes.add(random.nextInt(bytes.size + 1), ALPHABET[random.nextInt(ALPHABET.size)])
            2 -> if (bytes.isNotEmpty()) {
                bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte()
            } else {
                truncate(bytes, random)
            }
            else -> truncate(bytes, random)
        }
    }

    private fun truncate(bytes: MutableList<Byte>, random: Random) {
        val length = random.nextInt(bytes.size + 1)
        while (bytes.size > length) bytes.removeAt(bytes.size - 1)
    }

    private fun expectParsedOrRejected(bytes: ByteArray) {
        try {
            JsonValue.parse(bytes)
        } catch (_: TVError.ProtocolViolation) {
            // Rejected: fine.
        } catch (error: Throwable) {
            fail("Unexpected error: $error")
        }
    }

    companion object {
        val SEEDS: List<String> = listOf(
            """{"type":"response","id":"1","payload":{"returnValue":true,"volume":12,"muted":false}}""",
            """{"event":"ms.channel.connect","data":{"clients":[{"id":"a","attributes":{"name":"VGVs"}}],""" +
                """"token":"1"}}""",
            """[1,2.5,-3e10,"é\n",null,true,false,{"a":[[],{}]}]""",
            """{"launchPoints":[{"id":"netflix","title":"Netflix","icon":"http://10.0.0.2:3000/r/i.png"}]}""",
        )

        private val ALPHABET: ByteArray = """{}[]",:\0123456789.eE+-truefalsn """.toByteArray()
    }
}
