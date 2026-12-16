// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/BonjourTests.swift.
package app.telemote.discovery

import app.telemote.core.MacAddress
import app.telemote.transport.testing.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MdnsTest {
    @Test
    fun readsTxtRecordsFromTheWireFormat() {
        val wire = java.io.ByteArrayOutputStream()
        for (entry in listOf("se=http://192.168.1.20:8001/api/v2/", "FN=Living Room", "flag", "fn=ignored", "=nokey", "v=")) {
            val bytes = entry.toByteArray(Charsets.UTF_8)
            wire.write(bytes.size)
            wire.write(bytes)
        }
        val record = required(TxtRecord.fromWireFormat(wire.toByteArray()))
        assertEquals("http://192.168.1.20:8001/api/v2/", record["se"])
        assertEquals("Living Room", record["fn"])
        assertEquals("Living Room", record["FN"])
        assertEquals("", record["flag"])
        assertEquals("", record["v"])
        assertEquals(4, record.entries.size)
    }

    @Test
    fun refusesTruncatedOrOversizedTxtRecords() {
        assertNull(TxtRecord.fromWireFormat(byteArrayOf(5, 0x61, 0x62)))
        assertNull(TxtRecord.fromWireFormat(ByteArray(8193)))
        assertTrue(required(TxtRecord.fromWireFormat(ByteArray(0))).entries.isEmpty())
        val invalidUtf8 = TxtRecord.fromWireFormat(byteArrayOf(4, 0x6B, 0x3D, 0xC3.toByte(), 0x28))
        assertTrue(required(invalidUtf8).entries.isEmpty())
    }

    @Test
    fun keysAreCaseInsensitive() {
        val record = TxtRecord.of(mapOf("Manufacturer" to "Samsung", "model" to "Q80"))
        assertEquals("Samsung", record["manufacturer"])
        assertEquals("Q80", record["MODEL"])
        assertEquals("first", TxtRecord.of(mapOf("MD" to "first", "md" to "second"))["md"])
    }

    /** NSD hands over the TXT record as a map of raw values. */
    @Test
    fun readsNsdAttributes() {
        val record = TxtRecord.fromAttributes(
            mapOf(
                "SE" to "http://192.168.1.20:8001/api/v2/".toByteArray(),
                "flag" to null,
                "bad" to byteArrayOf(0xC3.toByte(), 0x28),
                "se" to "ignored".toByteArray(),
                "" to "x".toByteArray(),
                "té" to "x".toByteArray(),
            ),
        )
        assertEquals("http://192.168.1.20:8001/api/v2/", record["se"])
        assertEquals("", record["flag"])
        assertNull(record["bad"])
        assertEquals(2, record.entries.size)
        val merged = TxtRecord.merged(record, TxtRecord.of(mapOf("se" to "older", "fn" to "Den")))
        assertEquals("http://192.168.1.20:8001/api/v2/", merged["se"])
        assertEquals("Den", merged["fn"])
    }

    /** shared/protocol-fixtures/samsung/discovery.json `bonjour`. */
    @Test
    fun classifiesTheSamsungFixtures() {
        val entries = required(Fixtures.json(FixtureFiles.SAMSUNG_DISCOVERY)["bonjour"]?.arrayValue)
        var checked = 0
        for (entry in entries) {
            val type = entry["serviceType"]?.stringValue ?: continue
            val name = entry["instanceName"]?.stringValue ?: continue
            val id = entry["id"]?.stringValue ?: "?"
            val txt = entry["txt"]?.objectValue.orEmpty().mapNotNull { (key, value) -> value.stringValue?.let { key to it } }.toMap()
            val clue = MdnsClassifier.clue(MdnsService(name = name, type = type, txt = TxtRecord.of(txt)))
            assertEquals(id, entry["expect"]?.get("samsungCandidate")?.boolValue, pointsAtSamsung(clue))
            if (clue is MdnsClue.Samsung) {
                assertEquals(id, entry["expect"]?.get("deviceId")?.stringValue, clue.deviceUuid?.let(HardwareId::uuid))
                assertEquals(id, "192.168.1.20", clue.infoHost)
            }
            checked += 1
        }
        assertEquals(3, checked)
    }

    @Test
    fun classifiesAndroidTvAndGoogleCast() {
        val android = MdnsService(
            name = "Living Room TV",
            type = "_androidtvremote2._tcp.",
            txt = TxtRecord.of(mapOf("bt" to "02:11:22:33:44:55")),
        )
        val androidClue = MdnsClassifier.clue(android) as? MdnsClue.AndroidTv ?: throw AssertionError("expected an Android TV clue")
        assertEquals("Living Room TV", androidClue.name?.text)
        assertEquals(MacAddress.parse("02:11:22:33:44:55"), androidClue.bluetoothMac)

        val cast = MdnsService(
            name = "Cast-abc",
            type = "_googlecast._tcp",
            txt = TxtRecord.of(mapOf("fn" to "Bedroom TV", "md" to "Example 4K", "id" to "0123456789abcdef0123456789abcdef")),
        )
        val castClue = MdnsClassifier.clue(cast) as? MdnsClue.Receiver ?: throw AssertionError("expected a receiver clue")
        assertEquals(ProbeBrand.EVERY_BRAND, castClue.brands)
        assertEquals("Bedroom TV", castClue.hint.name?.text)
        assertEquals("Example 4K", castClue.hint.model)
        assertEquals(setOf("uuid:0123456789abcdef0123456789abcdef"), castClue.hint.hardwareIds)
    }

    @Test
    fun ignoresAppleAirPlayReceiversAndUnknownTypes() {
        val withoutMaker = MdnsService(name = "Den", type = "_airplay._tcp", txt = TxtRecord.of(mapOf("model" to "X14,1")))
        assertNull(MdnsClassifier.clue(withoutMaker))
        val apple = MdnsService(name = "Kitchen", type = "_airplay._tcp", txt = TxtRecord.of(mapOf("manufacturer" to "Apple Inc.")))
        assertNull(MdnsClassifier.clue(apple))
        assertNull(MdnsClassifier.clue(MdnsService(name = "Printer", type = "_ipp._tcp")))
        val lg = MdnsService(name = "OLED", type = "_airplay._tcp", txt = TxtRecord.of(mapOf("manufacturer" to "LG Electronics")))
        val clue = MdnsClassifier.clue(lg) as? MdnsClue.Receiver ?: throw AssertionError("expected a receiver clue")
        assertEquals(setOf(ProbeBrand.Lg), clue.brands)
    }

    @Test
    fun samsungInfoHostMustBeAPrivateAddress() {
        assertEquals("192.168.1.20", MdnsClassifier.infoHost("http://192.168.1.20:8001/api/v2/"))
        assertEquals("10.0.0.5", MdnsClassifier.infoHost("https://10.0.0.5:8002/api/v2/"))
        assertNull(MdnsClassifier.infoHost("http://203.0.113.9:8001/api/v2/"))
        assertNull(MdnsClassifier.infoHost("http://tv.local:8001/"))
        assertNull(MdnsClassifier.infoHost("ftp://192.168.1.20/"))
        assertNull(MdnsClassifier.infoHost(null))
    }

    @Test
    fun listsTheServiceTypes() {
        val expected = listOf("_androidtvremote2._tcp", "_samsungmsf._tcp", "_airplay._tcp", "_googlecast._tcp")
        assertEquals(expected, MdnsServiceType.ALL)
    }

    private fun pointsAtSamsung(clue: MdnsClue?): Boolean = when (clue) {
        is MdnsClue.Samsung -> true
        is MdnsClue.Receiver -> clue.brands == setOf(ProbeBrand.Samsung)
        is MdnsClue.AndroidTv, null -> false
    }
}
