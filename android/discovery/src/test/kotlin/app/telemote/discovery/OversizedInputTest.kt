// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/OversizedInputTests.swift
// (longTypedTextIsRefusedUnread lives in ManualAddressTest).
package app.telemote.discovery

import app.telemote.transport.testing.FixtureJson
import app.telemote.transport.testing.Fixtures
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Input at and past every size and count limit: read when it fits, refused when it does not, and in
 * linear time either way. The parsers are iterative, so hostile nesting cannot exhaust the stack.
 */
class OversizedInputTest {
    @Test
    fun xmlAtTheLimitsIsRead() = runTest {
        val limit = XmlParserLimits().maximumBytes
        val padding = limit - "<a></a>".length
        val attributes = (1..64).joinToString("") { " a$it=\"1\"" }
        val documents = listOf(
            "<a>" + "x".repeat(padding) + "</a>",
            "<a>" + "&amp;".repeat(padding / 5) + "</a>",
            "<a b=\"" + "y".repeat(padding - 6) + "\"/>",
            "<a$attributes/>",
            "<a>" + "<b/>".repeat(19_999) + "</a>",
        )
        for (document in documents) {
            yield()
            expectRead(document, rootName = "a")
        }
        val longName = "n".repeat(256)
        assertEquals(longName, XmlTree.parseOrNull("<$longName/>".toByteArray())?.name)
    }

    @Test
    fun xmlPastTheLimitsIsRefusedQuickly() = runTest {
        val limit = XmlParserLimits().maximumBytes
        val attributes = (1..65).joinToString("") { " a$it=\"1\"" }
        val cases = listOf(
            "<r><!--" + "-".repeat(limit - 16) to XmlParseError.Malformed,
            "<r><![CDATA[" + "]".repeat(limit - 16) to XmlParseError.Malformed,
            "<?" + "?".repeat(limit - 8) to XmlParseError.Malformed,
            "<r/>" + " ".repeat(limit - 8) + "x" to XmlParseError.Malformed,
            "<r>" + "<a>".repeat(100_000) to XmlParseError.TooDeep,
            "<r>" + "<a/>".repeat(30_000) + "</r>" to XmlParseError.TooManyElements,
            "<" + "n".repeat(257) + "/>" to XmlParseError.Malformed,
            "<a$attributes/>" to XmlParseError.Malformed,
            "x".repeat(limit + 1) to XmlParseError.TooLarge,
        )
        for ((document, error) in cases) {
            yield()
            expectRefused(document, error)
        }
    }

    @Test
    fun ssdpDatagramsStopAtTheirLimits() {
        val sender = "192.168.1.134"
        val fitting = searchAnswer(paddedTo = Ssdp.MAXIMUM_DATAGRAM_BYTES)
        assertEquals(Ssdp.MAXIMUM_DATAGRAM_BYTES, fitting.size)
        assertNotNull(SsdpParser.searchResponse(fitting, sender))
        assertNull(SsdpParser.searchResponse(searchAnswer(paddedTo = 8_193), sender))
        assertNull(SsdpParser.searchResponse(ByteArray(65_507) { 0x41 }, sender))
        val headers = (1..62).map { "X-$it: v" }
        assertNotNull(SsdpParser.searchResponse(searchAnswer(extraHeaders = headers), sender))
        assertNull(SsdpParser.searchResponse(searchAnswer(extraHeaders = headers + "X-63: v"), sender))
        val base = "http://192.168.1.134:8060/"
        val location = base + "p".repeat(512 - base.length)
        assertNotNull(SsdpParser.searchResponse(searchAnswer(location = location), sender))
        assertNull(SsdpParser.searchResponse(searchAnswer(location = location + "p"), sender))
    }

    @Test
    fun longSsdpHeaderValuesAreCapped() {
        val headers = listOf(
            "SERVER: " + "s".repeat(1_000),
            "DLNADeviceName.lge.com: " + "%41".repeat(1_000),
            "CACHE-CONTROL: max-age=" + "9".repeat(8),
            "WAKEUP: MAC=" + "0".repeat(500) + ";Timeout=" + "9".repeat(30),
            "USN: uuid:roku:ecp:" + "S".repeat(500),
        )
        val answer = required(SsdpParser.searchResponse(searchAnswer(extraHeaders = headers), "192.168.1.134"))
        assertEquals(200, answer.server?.length)
        assertEquals("A".repeat(100), answer.lgDeviceName)
        assertNull(answer.maxAgeSeconds)
        assertNull(answer.wakeup)
        assertNull(answer.rokuSerial)
        assertNull(answer.deviceUuid)
    }

    @Test
    fun txtRecordsAtTheLimitsGiveBoundedClues() {
        val wire = java.io.ByteArrayOutputStream()
        for (index in 0 until 32) {
            val entry = ("k${index + 10}=" + "v".repeat(251)).toByteArray()
            wire.write(entry.size)
            wire.write(entry)
        }
        assertEquals(8_192, wire.size())
        assertEquals(32, TxtRecord.fromWireFormat(wire.toByteArray())?.entries?.size)
        val long = "x".repeat(100_000)
        val txt = TxtRecord.of(mapOf("fn" to long, "md" to long, "id" to long, "bt" to long, "se" to "http://192.168.1.20:8001/$long"))
        val cast = MdnsService(name = long, type = MdnsServiceType.GOOGLE_CAST, txt = txt)
        val receiver = MdnsClassifier.clue(cast) as? MdnsClue.Receiver ?: throw AssertionError("A Google Cast receiver gives a receiver clue")
        assertEquals(100, receiver.hint.name?.text?.length)
        assertEquals(100, receiver.hint.model?.length)
        assertTrue(receiver.hint.hardwareIds.isEmpty())
        val samsung = MdnsService(name = long, type = MdnsServiceType.SAMSUNG_MULTISCREEN, txt = txt)
        assertEquals(MdnsClue.Samsung(deviceUuid = null, infoHost = null), MdnsClassifier.clue(samsung))
        val androidTv = MdnsService(name = long, type = MdnsServiceType.ANDROID_TV_REMOTE, txt = txt)
        val name = RankedName("x".repeat(100), RankedName.Rank.Announced)
        assertEquals(MdnsClue.AndroidTv(name = name, bluetoothMac = null), MdnsClassifier.clue(androidTv))
    }

    /** NSD attributes are held to the wire-format limit: 8,032 bytes fit, 9,036 do not. */
    @Test
    fun nsdAttributesAtTheLimitsAreReadOrRefused() {
        val value = "v".repeat(1_000).toByteArray()
        val fitting = (0 until 8).associate { "k$it" to value }
        assertEquals(8, TxtRecord.fromAttributes(fitting).entries.size)
        val oversized = (0 until 9).associate { "k$it" to value }
        assertTrue(TxtRecord.fromAttributes(oversized).entries.isEmpty())
        val flags = (0 until 3_000).associate { "f$it" to null as ByteArray? }
        assertTrue(TxtRecord.fromAttributes(flags).entries.isEmpty())
    }

    @Test
    fun jsonAtAndPastTheLimits() {
        val head = """{"pad":""""
        val fitting = head + "p".repeat(JSON_LIMIT - head.length - 2) + "\"}"
        assertEquals(JSON_LIMIT, fitting.length)
        assertNotNull(JsonValue.decode(fitting))
        assertNull(JsonValue.decode("$fitting "))
        val deepest = "[".repeat(32) + "]".repeat(32)
        assertNotNull(JsonValue.decode(deepest))
        assertNull(JsonValue.decode("[$deepest]"))
        val hello = """{"type":"hello","payload":{"deviceType":"tv","pad":""""
        assertNotNull(LgHandshake.parseHello(hello + "\"}}"))
        assertNull(LgHandshake.parseHello(hello + "p".repeat(JSON_LIMIT) + "\"}}"))
        val json = listOf(
            """{"device":{"type":"Samsung SmartTV","name":"""",
            "n".repeat(200_000),
            """","modelName":"""",
            "m".repeat(10_000),
            """"},"isSupport":"""",
            "[".repeat(5_000) + "]".repeat(5_000),
            "\"}",
        ).joinToString("")
        val info = required(SamsungDeviceInfo.parse(json.toByteArray()))
        assertEquals(100, info.name?.length)
        assertEquals(40, info.modelName?.length)
        assertNull(info.hasTouchPad)
    }

    /**
     * LG's corpus of malformed, deep, huge and oversized TV messages: none passes for a hello, a
     * system-info reply or a Samsung device-info answer, and each is turned down quickly.
     */
    @Test
    fun brandFuzzMessagesNeverPassForATv() = runTest {
        val cases = required(Fixtures.json(LG_FUZZ_MESSAGES)["cases"]?.arrayValue)
        assertTrue(cases.size >= 30)
        for (fuzzCase in cases) {
            yield()
            val name = fuzzCase["name"]?.stringValue ?: "?"
            expectNoTv(message(fuzzCase), name)
        }
    }

    private companion object {
        /** Generous for any machine: parsing a megabyte in linear time takes milliseconds. */
        val BUDGET = 10.seconds

        /** `JsonValue.decode`'s default size limit. */
        const val JSON_LIMIT = 262_144
        const val LG_FUZZ_MESSAGES = "shared/protocol-fixtures/lg/fuzz-messages.json"

        /** Expects [document] to parse, within the budget, to a root named [rootName]. */
        fun expectRead(document: String, rootName: String) {
            var name: String? = null
            val time = measureTime { name = XmlTree.parseOrNull(document.toByteArray())?.name }
            assertEquals(rootName, name)
            assertTrue(time < BUDGET)
        }

        /** Expects [document] to be refused with [error] within the budget. */
        fun expectRefused(document: String, error: XmlParseError) {
            var refusal: XmlParseError? = null
            val time = measureTime {
                refusal = try {
                    XmlTree.parse(document.toByteArray())
                    null
                } catch (exception: XmlParseException) {
                    exception.error
                }
            }
            assertEquals(document.take(40), error, refusal)
            assertTrue(time < BUDGET)
        }

        /**
         * Expects [text] to pass for no TV message (an LG hello or system-info reply, or a Samsung
         * device-info answer) and to be turned down within the budget.
         */
        fun expectNoTv(text: String, name: String) {
            var passed = true
            val time = measureTime {
                val isLg = LgHandshake.parseHello(text) != null || LgHandshake.isSystemInfoReply(text)
                passed = isLg || SamsungDeviceInfo.parse(text.toByteArray()) != null
            }
            assertFalse(name, passed)
            assertTrue(name, time < BUDGET)
        }

        /**
         * A Roku search answer from 192.168.1.134 with [extraHeaders], padded to [paddedTo] bytes with
         * an `X-PAD` header when given.
         */
        fun searchAnswer(
            location: String = "http://192.168.1.134:8060/",
            extraHeaders: List<String> = emptyList(),
            paddedTo: Int? = null,
        ): ByteArray {
            val lines = mutableListOf("HTTP/1.1 200 OK", "ST: roku:ecp", "LOCATION: $location") + extraHeaders
            val padded = if (paddedTo != null) {
                val unpadded = (lines + listOf("X-PAD: ", "", "")).joinToString("\r\n").toByteArray().size
                lines + ("X-PAD: " + "p".repeat(maxOf(0, paddedTo - unpadded)))
            } else {
                lines
            }
            return (padded + listOf("", "")).joinToString("\r\n").toByteArray()
        }

        /** A corpus message: its `text`, or its generator's `prefix`, `repeat` × `count` and `suffix`. */
        fun message(fuzzCase: FixtureJson): String {
            fuzzCase["text"]?.stringValue?.let { return it }
            val generator = required(fuzzCase["generator"])
            val prefix = required(generator["prefix"]?.stringValue)
            val piece = required(generator["repeat"]?.stringValue)
            val count = required(generator["count"]?.intValue)
            val suffix = required(generator["suffix"]?.stringValue)
            return prefix + piece.repeat(count) + suffix
        }
    }
}
