// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/FuzzTests.swift.
package app.telemote.discovery

import app.telemote.transport.testing.Fixtures
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parsers of what devices on the network send must survive any input and keep their guarantees.
 * Every iteration yields, so other coroutines on the test dispatcher get their turn.
 */
class FuzzTest {
    @Test
    fun xmlParsersSurviveMutatedAnswers() = runTest {
        val random = SeededGenerator(0x5EED_0001)
        val seeds = listOf("bodies/device-info-tv.xml", "bodies/root-description-tv.xml").map {
            fixtureBytes(FixtureFiles.rokuBody(it))
        }
        for (iteration in 0 until 1_500) {
            yield()
            val input = Mutator.mutate(seeds[iteration % seeds.size], random)
            XmlTree.parseOrNull(input)
            DeviceDescription.parse(input)
            RokuDeviceInfo.parse(input)?.let { info ->
                assertTrue(Guarantees.isDisplaySafe(info.displayName))
            }
        }
        repeat(500) {
            yield()
            XmlTree.parseOrNull(Mutator.randomBytes(512, random))
        }
    }

    @Test
    fun ssdpAnswersKeepPointingAtTheirSender() = runTest {
        val random = SeededGenerator(0x5EED_0002)
        val responses = required(Fixtures.json(FixtureFiles.ROKU)["ssdp"]?.get("responses")?.arrayValue)
        val seeds = responses.take(12).map { it.bytes("datagram", "datagramBase64") }
        var accepted = 0
        for (iteration in 0 until 3_000) {
            yield()
            val input = Mutator.mutate(seeds[iteration % seeds.size], random)
            val advertisement = SsdpParser.advertisement(input, SENDER) ?: continue
            accepted += 1
            assertEquals(SENDER, advertisement.host)
            assertTrue(advertisement.port in 1..65_535)
            assertEquals("http", advertisement.location.scheme?.lowercase())
            assertTrue(advertisement.rokuSerial?.let { it.length in 1..32 } ?: true)
        }
        assertTrue(accepted > 0)
    }

    @Test
    fun txtRecordsSurviveRandomBytes() = runTest {
        val random = SeededGenerator(0x5EED_0003)
        repeat(3_000) {
            yield()
            val bytes = Mutator.randomBytes(300, random)
            val record = TxtRecord.fromWireFormat(bytes) ?: return@repeat
            assertTrue(record.entries.size <= bytes.size)
            assertTrue(record.entries.keys.all { it.isNotEmpty() && it == it.lowercase() })
        }
    }

    /** NSD hands over TXT attributes as a map: any keys and values give a clean record. */
    @Test
    fun txtAttributesSurviveRandomBytes() = runTest {
        val random = SeededGenerator(0x5EED_0009)
        repeat(2_000) {
            yield()
            val attributes = LinkedHashMap<String, ByteArray?>()
            repeat(random.nextInt(6)) {
                val key = Utf8.decode(Mutator.randomBytes(12, random)) ?: "k"
                attributes[key] = if (random.nextInt(5) == 0) null else Mutator.randomBytes(40, random)
            }
            val record = TxtRecord.fromAttributes(attributes)
            assertTrue(record.entries.size <= attributes.size)
            assertTrue(record.entries.keys.all { key -> key.isNotEmpty() && key == key.lowercase() && key.all { it.code in 0x20..0x7E } })
        }
    }

    @Test
    fun jsonParsersSurviveMutatedAnswers() = runTest {
        val random = SeededGenerator(0x5EED_0004)
        val samsung = BrandAnswers.samsungJson()
        val hello = BrandAnswers.lgMessage("hello.webos26").toByteArray()
        for (iteration in 0 until 2_000) {
            yield()
            val input = Mutator.mutate(if (iteration % 2 == 0) samsung else hello, random)
            SamsungDeviceInfo.parse(input)?.let { info ->
                assertTrue(info.name?.let { UnicodeText.characterCount(it) <= 100 } ?: true)
            }
            Utf8.decode(input)?.let { text ->
                LgHandshake.parseHello(text)
                LgHandshake.modelName(text)
            }
        }
        val deep = "[".repeat(100_000) + "]".repeat(100_000)
        assertNull(JsonValue.decode(deep))
    }

    // manualAddressesNormalizeConsistently lives in ManualAddressTest.

    @Test
    fun displayTextIsAlwaysSafe() = runTest {
        val random = SeededGenerator(0x5EED_0006)
        val pool = listOf(
            "a", "Z", " ", "\u0000", "\u0007", "\u001B", "\u007F", "\u0085", "‮", "⁦", "İ", "\uD800",
            "\uDC00", "📺",
        )
        repeat(2_000) {
            yield()
            val text = buildString { repeat(random.nextInt(301)) { append(pool.pick(random)) } }
            val cleaned = DisplayText.clean(text, maximumLength = 50) ?: return@repeat
            assertTrue(cleaned, Guarantees.isDisplaySafe(cleaned, maximumLength = 50))
        }
    }

    private companion object {
        const val SENDER = "192.168.1.134"
    }
}
