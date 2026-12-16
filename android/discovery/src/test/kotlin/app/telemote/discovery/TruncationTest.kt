// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/TruncationTests.swift.
package app.telemote.discovery

import app.telemote.core.Bytes
import app.telemote.core.TVProtocol
import app.telemote.transport.HttpResponse
import app.telemote.transport.testing.Fixtures
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Recorded answers cut short. A cut-off answer never crashes a parser, a cut-off XML or JSON document
 * is never taken for a whole one, and what a cut-off datagram or TXT record still yields is part of
 * what the whole one says. Cuts fall where an answer looks most whole (after each `>`, line end or
 * JSON value), in its last 32 bytes and at 64 seeded places: every prefix would be quadratic.
 */
class TruncationTest {
    @Test
    fun truncatedXmlIsNeverAWholeDocument() = runTest {
        for (file in XML_BODIES) {
            yield()
            val document = fixtureBytes(FixtureFiles.rokuBody(file))
            assertNotNull(file, XmlTree.parseOrNull(document))
            val cuts = cuts(document, after = ">", below = contentLength(document))
            val accepted = cuts.filter { XmlTree.parseOrNull(document.copyOf(it)) != null }
            assertTrue("$file: ${accepted.take(3)}", accepted.isEmpty())
        }
    }

    @Test
    fun truncatedJsonIsNeverAWholeAnswer() = runTest {
        for (name in SAMSUNG_ANSWERS) {
            yield()
            val document = BrandAnswers.samsungJson(name)
            assertNotNull(name, SamsungDeviceInfo.parse(document))
            val accepted = acceptedPrefixes(document) { SamsungDeviceInfo.parse(it) != null }
            assertTrue("$name: ${accepted.take(3)}", accepted.isEmpty())
        }
        for (name in LG_ANSWERS) {
            yield()
            val document = BrandAnswers.lgMessage(name).toByteArray()
            assertNotNull(name, JsonValue.decode(document))
            val accepted = acceptedPrefixes(document) { prefix ->
                val text = Utf8.decode(prefix) ?: ""
                LgHandshake.parseHello(text) != null || LgHandshake.isSystemInfoReply(text)
            }
            assertTrue("$name: ${accepted.take(3)}", accepted.isEmpty())
        }
    }

    @Test
    fun truncatedDatagramsStillPointAtTheirSender() = runTest {
        var wholeAnswers = 0
        for ((datagram, sender) in recordedDatagrams()) {
            yield()
            if (SsdpParser.advertisement(datagram, sender) != null) wholeAnswers += 1
            for (length in cuts(datagram, after = "\n", below = datagram.size)) {
                val answer = SsdpParser.advertisement(datagram.copyOf(length), sender) ?: continue
                assertEquals("$length", sender, answer.host)
                assertEquals("$length", sender, answer.location.host)
            }
        }
        assertTrue("whole answers $wholeAnswers", wholeAnswers >= 14)
    }

    @Test
    fun truncatedTxtRecordsKeepOnlyWholeEntries() {
        val entries = listOf("md=Example Cast", "fn=Living Room TV", "id=5a2c0011aabb", "bt=02:1A:2B:3C:4D:5E", "flag", "ve=05")
        val wire = java.io.ByteArrayOutputStream()
        for (entry in entries) {
            val bytes = entry.toByteArray()
            wire.write(bytes.size)
            wire.write(bytes)
        }
        val data = wire.toByteArray()
        val whole = required(TxtRecord.fromWireFormat(data))
        assertEquals(entries.size, whole.entries.size)
        for (length in 0 until data.size) {
            val record = TxtRecord.fromWireFormat(data.copyOf(length)) ?: continue
            assertTrue("$length", record.entries.size < whole.entries.size)
            assertTrue("$length", record.entries.all { (key, value) -> whole.entries[key] == value })
        }
    }

    @Test
    fun truncatedRokuAnswersGiveNoDetails() {
        val body = fixtureBytes(FixtureFiles.rokuBody("bodies/device-info-tv.xml"))
        val headers = mapOf("server" to "Roku/16.1.0 UPnP/1.0 Roku/16.1.0")
        for (length in cuts(body, after = ">", below = contentLength(body))) {
            val response = HttpResponse(status = 200, headers = headers, body = Bytes.wrap(body.copyOf(length)))
            val candidate = BrandProber.rokuCandidate(response, "192.168.1.134")
            assertEquals("$length", TVProtocol.RokuEcp, candidate?.tvProtocol)
            assertEquals("$length", true, candidate?.hardwareIds?.isEmpty())
            assertNull("$length", candidate?.name)
        }
    }

    private companion object {
        /** The Roku bodies discovery reads: device-info answers and the UPnP root description. */
        val XML_BODIES = listOf(
            "bodies/device-info-tv.xml",
            "bodies/device-info-tv-limited.xml",
            "bodies/device-info-tv-standby.xml",
            "bodies/device-info-tv-no-ecp-setting-mode.xml",
            "bodies/device-info-stick.xml",
            "bodies/root-description-tv.xml",
        )
        val SAMSUNG_ANSWERS = listOf("2015-unsupported", "2016", "2017", "2020", "2020-standby", "frame-2022")
        val LG_ANSWERS = listOf("hello.webos26", "hello.webos6", "hello.legacy", "getSystemInfo.before-register")

        /** The length of [data] without trailing whitespace: every shorter prefix cuts into the content. */
        fun contentLength(data: ByteArray): Int {
            var length = data.size
            while (length > 0 && data[length - 1].toInt() in setOf(0x09, 0x0A, 0x0D, 0x20)) length -= 1
            return length
        }

        /**
         * Where to cut the first [below] bytes of [data]: right after each of the [after] bytes, at
         * each of the last 32 bytes and at 64 seeded places, never at [below] itself.
         */
        fun cuts(data: ByteArray, after: String, below: Int): List<Int> {
            if (below <= 0) return emptyList()
            val marks = after.map { it.code.toByte() }.toSet()
            val cuts = (maxOf(0, below - 32) until below).toMutableSet()
            for (offset in 0 until below) {
                if (data[offset] in marks && offset + 1 < below) cuts.add(offset + 1)
            }
            val random = SeededGenerator(below.toLong())
            repeat(64) { cuts.add(random.nextInt(below)) }
            return cuts.sorted()
        }

        /** The cuts, short of the whole content, that the JSON reader or [reads] accepts. */
        fun acceptedPrefixes(document: ByteArray, reads: (ByteArray) -> Boolean): List<Int> =
            cuts(document, after = ",}]\"", below = contentLength(document)).filter { length ->
                val prefix = document.copyOf(length)
                JsonValue.decode(prefix) != null || reads(prefix)
            }

        /** Recorded search answers, valid and invalid, with the address each came from. */
        fun recordedDatagrams(): List<Pair<ByteArray, String>> {
            val datagrams = ArrayList<Pair<ByteArray, String>>()
            for (response in required(Fixtures.json(FixtureFiles.ROKU)["ssdp"]?.get("responses")?.arrayValue)) {
                datagrams.add(response.bytes("datagram", "datagramBase64") to required(response["from"]?.stringValue))
            }
            val lgCases = required(Fixtures.json(FixtureFiles.LG_SSDP)["cases"])
            for (name in listOf("response.second-screen", "response.dlna-renderer")) {
                val text = required(lgCases.element("name", name)?.get("steps")?.get(0)?.get("text")?.stringValue, name)
                datagrams.add(text.toByteArray() to "192.168.1.50")
            }
            for (response in required(Fixtures.json(FixtureFiles.SAMSUNG_DISCOVERY)["ssdp"]?.get("responses")?.arrayValue)) {
                val raw = required(response["raw"]?.stringValue)
                datagrams.add(raw.toByteArray() to required(response["expect"]?.get("host")?.stringValue))
            }
            return datagrams
        }
    }
}
