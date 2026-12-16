package app.telemote.core.android

import app.telemote.core.Bytes
import app.telemote.core.testing.mutate
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The format of the credentials file, fuzzed like the iOS decoders: random, mutated, truncated and
 * deeply nested input never breaks it. Seeds are fixed, so a failure always reproduces.
 */
class SealedCredentialsTest {
    private val sample = SealedCredentials(
        mapOf(
            "tv-1" to Bytes.of(ByteArray(60) { it.toByte() }),
            "0f2c4e1a-7b3d-4c5e-9f60-1a2b3c4d5e6f" to Bytes.of(ByteArray(90) { (255 - it).toByte() }),
        ),
    )

    private fun decode(text: String): SealedCredentials? =
        SealedCredentialsSerializer.decode(text.toByteArray(Charsets.UTF_8))

    @Test
    fun theFileIsAVersionedJsonObject() {
        val text = SealedCredentialsSerializer.encode(SealedCredentials.EMPTY).toString(Charsets.UTF_8)
        assertEquals("""{"version":1,"entries":{}}""", text)
        assertEquals(sample, SealedCredentialsSerializer.decode(SealedCredentialsSerializer.encode(sample)))
    }

    @Test
    fun entriesThatDoNotDecodeAreSkipped() {
        val decoded = decode(
            """{"version":2,"entries":{"a":"AAEC","b":5,"":"AAEC","c":"%%%","d":"","e":null,"f":["AAEC"]}}""",
        )
        assertEquals(setOf("a"), decoded?.entries?.keys)
        assertEquals(Bytes.of(0, 1, 2), decoded?.entries?.get("a"))
        val longId = "x".repeat(257)
        assertEquals(emptySet<String>(), decode("""{"version":1,"entries":{"$longId":"AAEC"}}""")?.entries?.keys)
    }

    @Test
    fun otherDocumentsAreDamaged() {
        val others = listOf(
            "",
            "null",
            "[]",
            "{}",
            """{"version":1}""",
            """{"version":"1","entries":{}}""",
            """{"version":1,"entries":[]}""",
            "{ not json",
        )
        for (text in others) {
            assertNull(text, decode(text))
        }
    }

    @Test
    fun randomBytesNeverBreakTheDecoder() {
        val random = Random(0x7E1E_0021)
        repeat(1_000) {
            SealedCredentialsSerializer.decode(random.nextBytes(random.nextInt(0, 513)))
        }
    }

    @Test
    fun mutatedFilesNeverBreakTheDecoder() {
        val valid = SealedCredentialsSerializer.encode(sample)
        val random = Random(0x7E1E_0022)
        var decoded = 0
        repeat(2_000) {
            val result = SealedCredentialsSerializer.decode(mutate(valid, random)) ?: return@repeat
            decoded += 1
            assertTrue(result.entries.keys.all { it.isNotEmpty() && it.length <= 256 })
            assertTrue(result.entries.values.none { it.isEmpty() })
        }
        assertTrue(decoded > 0)
    }

    @Test
    fun truncatedFilesNeverDecode() {
        val valid = SealedCredentialsSerializer.encode(sample)
        for (length in 0 until valid.size) {
            assertNull("length $length", SealedCredentialsSerializer.decode(valid.copyOf(length)))
        }
    }

    @Test
    fun deepNestingAndOversizedFilesAreRefused() {
        val nested = ByteArray(100_000) { '['.code.toByte() } + ByteArray(100_000) { ']'.code.toByte() }
        assertNull(SealedCredentialsSerializer.decode(nested))
        val objects = "{\"a\":".repeat(50_000).toByteArray(Charsets.UTF_8)
        assertNull(SealedCredentialsSerializer.decode(objects))
        val oversized = """{"version":1,"entries":{"a":"${"A".repeat(SealedCredentialsSerializer.MAXIMUM_BYTES)}"}}"""
        assertNull(decode(oversized))
    }

    @Test
    fun entriesNeverShowInText() {
        assertEquals("SealedCredentials(2 entries)", sample.toString())
    }
}
