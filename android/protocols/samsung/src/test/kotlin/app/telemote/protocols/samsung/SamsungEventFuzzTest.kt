// Ported from ios/Packages/Protocols/Tests/SamsungTizenTests/SamsungEventFuzzTests.swift.
package app.telemote.protocols.samsung

import app.telemote.core.Bytes
import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.protocols.samsung.SamsungTestTv.Companion.PAIRED_CREDENTIALS
import app.telemote.protocols.support.JsonLimits
import app.telemote.protocols.support.JsonValue
import app.telemote.protocols.support.toTVError
import app.telemote.transport.WebSocketMessage
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import org.junit.jupiter.api.Test

/**
 * Fixed-seed fuzz of the event decoder (channel events, the `ms.channel.connect` token, app lists,
 * base64 field text) and of the handshake: every message cut at every position, every value given a
 * wrong type or removed, strange characters, random text, oversized and deeply nested messages
 * (docs/protocols/samsung.md §8).
 */
class SamsungEventFuzzTest {
    /** The decoder's answer to one message, and how long it took. */
    private data class TimedAnswer(val event: SamsungEvent?, val error: TVError?, val time: Duration)

    /** A message cut anywhere is never read as an event, and the handshake keeps waiting for more. */
    @Test
    fun everyCutMessageIsIgnored() {
        val findings = FuzzFindings()
        var cuts = 0
        for (text in texts()) {
            val scalars = text.codePoints().toArray().toList()
            for (end in cutPoints(scalars.size)) {
                val cut = FuzzText.codePointString(scalars.subList(0, end))
                cuts += 1
                val event = try {
                    SamsungEvent.decode(cut)
                } catch (_: TVError) {
                    null
                }
                findings.note(event?.let { "read as $it" }, cut)
                findings.note(SamsungHandshake().receive(WebSocketMessage.Text(cut))?.let { "pairing result $it" }, cut)
            }
        }
        assertTrue(cuts > 5_000)
        assertTrue(findings.isEmpty, findings.summary)
    }

    /**
     * Any value given another type or removed never breaks the limits: tokens stay printable ASCII,
     * app ids and names stay within their limits and clean, and only a refusal is ever thrown.
     */
    @Test
    fun wrongTypesAnywhereKeepTheLimits() {
        val findings = FuzzFindings()
        var variants = 0
        for (message in messages()) {
            for (path in message.paths(limit = 48)) {
                for (edit in FuzzJson.edits) {
                    val text = message.applying(edit, path).jsonString()
                    variants += 1
                    check(text, findings)
                }
            }
        }
        assertTrue(variants > 5_000)
        assertTrue(findings.isEmpty, findings.summary)
    }

    /**
     * Controls, separators, bidi and format characters and noncharacters put into real messages
     * never break the limits.
     */
    @Test
    fun strangeCharactersKeepTheLimits() {
        val random = SplitMix64(0x00BE_EF00_D1CE)
        val texts = texts()
        val findings = FuzzFindings()
        repeat(4_000) {
            check(FuzzText.damage(random.pick(texts), random), findings)
        }
        assertTrue(findings.isEmpty, findings.summary)
    }

    /** Random text of any scalars is never taken for an event or a pairing result. */
    @Test
    fun randomTextIsIgnored() {
        val random = SplitMix64(0x0000_7E57_7E57)
        val findings = FuzzFindings()
        repeat(3_000) {
            val text = FuzzText.string(random, maximumLength = 300)
            findings.note(if (SessionEffect.of(text) == SessionEffect.Ignored) null else "not ignored", text)
            findings.note(SamsungHandshake().receive(WebSocketMessage.Text(text))?.let { "pairing result $it" }, text)
        }
        assertTrue(findings.isEmpty, findings.summary)
    }

    /**
     * Oversized, deeply nested and maximal messages end in bounded time: the size check comes first,
     * nesting stops at depth 32, and a message of exactly 1 MiB is still read.
     */
    @Test
    fun hugeMessagesEndQuickly() {
        val limit = SamsungEvent.MAXIMUM_MESSAGE_BYTES
        val connect = """{"data":{"token":"48213750"},"event":"ms.channel.connect"}"""
        val atLimit = connect + " ".repeat(limit - connect.length)
        val longEvent = """{"event":"""" + "a".repeat(limit - 12) + """"}"""
        val deep = "[".repeat(limit / 2) + "]".repeat(limit / 2)
        val emoji = "😀".repeat(limit / 4 + 1)
        val answers = listOf(atLimit, longEvent, "$atLimit ", emoji, deep).map(::timed)
        assertTrue(answers.all { it.time < PATIENCE }, answers.map { it.time }.toString())
        val expected = listOf(SamsungEvent.Connected(SamsungTestTv.TOKEN), SamsungEvent.Ignored, null, null, null)
        assertEquals(expected, answers.map { it.event })
        val errors = answers.map { it.error }
        assertNull(errors[0])
        assertNull(errors[1])
        assertEquals(SamsungEvent.MESSAGE_TOO_LARGE, errors[2])
        assertEquals(SamsungEvent.MESSAGE_TOO_LARGE, errors[3])
        assertTrue(errors[4] is TVError.ProtocolViolation)
        assertNotEquals(SamsungEvent.MESSAGE_TOO_LARGE, errors[4])
    }

    /** A message nested deeper than 32 is refused whole, even a valid event, without reading it. */
    @Test
    fun tooDeepAMessageIsRefused() {
        val nested = "[".repeat(40) + "]".repeat(40)
        val answer = timed("""{"data":{"token":"48213750","x":$nested},"event":"ms.channel.connect"}""")
        assertNull(answer.event)
        assertTrue(answer.error is TVError.ProtocolViolation)
        assertNotEquals(SamsungEvent.MESSAGE_TOO_LARGE, answer.error)
    }

    /** An app list and a field text that fill 1 MiB are read whole, in bounded time. */
    @Test
    fun fullSizeAppListsAndTextAreRead() {
        val limit = SamsungEvent.MAXIMUM_MESSAGE_BYTES
        val entry = """{"appId":"111299001912","name":"YouTube"}"""
        val head = """{"data":{"data":["""
        val tail = """]},"event":"ed.installedApp.get"}"""
        val entries = (limit - head.length - tail.length) / (entry.length + 1)
        val list = head + List(entries) { entry }.joinToString(",") + tail
        val groups = (limit - 64) / 4
        val field = """{"data":"""" + "YWFh".repeat(groups) + """","event":"ms.remote.imeUpdate"}"""
        assertTrue(list.length <= limit && field.length <= limit)
        val apps = timed(list)
        assertTrue(apps.time < PATIENCE)
        val decoded = (apps.event as? SamsungEvent.InstalledApps)?.apps ?: fail("No app list: ${apps.error}")
        val youTube = SamsungApp("111299001912", "YouTube", SamsungLaunchType.DeepLink)
        assertTrue(decoded.size == entries && decoded.all { it == youTube })
        val text = timed(field)
        assertTrue(text.time < PATIENCE)
        val value = (text.event as? SamsungEvent.TextInputUpdated)?.text ?: fail("No field text: ${text.error}")
        assertTrue(value.length == groups * 3 && value.all { it == 'a' })
    }

    /**
     * Oversized text and binary frames during pairing count as skipped messages: the handshake gives
     * up after 32 of them and takes no result from them.
     */
    @Test
    fun oversizedAndBinaryFramesEndThePairing() {
        val oversized = " ".repeat(SamsungEvent.MAXIMUM_MESSAGE_BYTES + 1)
        val handshake = SamsungHandshake()
        var outcome: SamsungHandshake.Outcome? = null
        var steps = 0
        while (outcome == null && steps < 100) {
            steps += 1
            val message = if (steps % 2 == 0) {
                WebSocketMessage.Text(oversized)
            } else {
                WebSocketMessage.Binary(Bytes.of(0xFF, 0x00))
            }
            outcome = handshake.receive(message)
        }
        assertEquals(SamsungHandshake.Outcome.GaveUp, outcome)
        assertEquals(SamsungHandshake.MAXIMUM_SKIPPED_MESSAGES + 1, steps)
    }

    /**
     * Random pairing traffic (damaged and strange messages, binary and oversized frames) always ends
     * within the limit, and a pairing result taken from it carries a valid token.
     */
    @Test
    fun randomPairingTrafficEndsWithinTheLimit() {
        val random = SplitMix64(0x0000_5EED_0F00)
        val texts = texts()
        val oversized = " ".repeat(SamsungEvent.MAXIMUM_MESSAGE_BYTES + 1)
        val findings = FuzzFindings()
        repeat(300) { attempt ->
            val handshake = SamsungHandshake()
            var outcome: SamsungHandshake.Outcome? = null
            var steps = 0
            while (outcome == null && steps <= SamsungHandshake.MAXIMUM_SKIPPED_MESSAGES) {
                steps += 1
                outcome = handshake.receive(pairingMessage(texts, oversized, random))
            }
            findings.note(if (outcome == null) "no end" else null, "attempt $attempt")
            val result = if (outcome == SamsungHandshake.Outcome.GaveUp) null else outcome
            findings.note(SamsungParserRules.outcomeViolation(result), "attempt $attempt")
        }
        assertTrue(findings.isEmpty, findings.summary)
    }

    companion object {
        /** Far longer than any message takes; a hang or a quadratic blow-up on 1 MiB takes minutes. */
        private val PATIENCE: Duration = 20.seconds

        /**
         * Distinct JSON objects: every TV frame of the session fixtures and every fuzz payload that is
         * an object under 4 KiB.
         */
        fun messages(): List<JsonValue> {
            val texts = ArrayList<String>()
            for (name in SAMSUNG_SESSION_FIXTURES) {
                texts += SamsungFixtures.frames(SamsungFixtures.load(name), "tv")
            }
            for (fuzzCase in SamsungFixtures.load("fuzz-payloads")["cases"]?.arrayValue.orEmpty()) {
                val text = SamsungFixtures.payload(fuzzCase)
                if (SamsungText.utf8Length(text) < 4_096) texts.add(text)
            }
            val seen = HashSet<String>()
            val result = ArrayList<JsonValue>()
            for (text in texts) {
                val value = try {
                    JsonValue.parse(text, JsonLimits.DOCUMENT)
                } catch (_: TVError) {
                    continue
                }
                if (value.objectValue != null && seen.add(value.jsonString())) result.add(value)
            }
            return result
        }

        /** The messages as compact JSON text, so no cut of one is complete. */
        fun texts(): List<String> = messages().map { it.jsonString() }

        /** Every cut of a short message; of a long one, the first and last 512 and every 7th between. */
        fun cutPoints(count: Int): List<Int> {
            if (count <= 1_024) return (0 until count).toList()
            return (0 until 512).toList() + (512 until count - 512 step 7).toList() + (count - 512 until count).toList()
        }

        /** Decodes [text] as the session and the handshake do, noting what breaks the limits. */
        fun check(text: String, findings: FuzzFindings) {
            try {
                findings.note(SamsungParserRules.eventViolation(SamsungEvent.decode(text)), text)
            } catch (error: Exception) {
                findings.note(if (error.toTVError() is TVError.ProtocolViolation) null else "threw $error", text)
            }
            findings.note(SamsungParserRules.outcomeViolation(SamsungHandshake().receive(WebSocketMessage.Text(text))), text)
        }

        private fun timed(text: String): TimedAnswer {
            var event: SamsungEvent? = null
            var failure: TVError? = null
            val time = measureTime {
                try {
                    event = SamsungEvent.decode(text)
                } catch (error: Exception) {
                    failure = error.toTVError()
                }
            }
            return TimedAnswer(event, failure, time)
        }

        /** One random message of pairing traffic. */
        fun pairingMessage(texts: List<String>, oversized: String, random: SplitMix64): WebSocketMessage {
            val seed = random.pick(texts)
            return when (random.below(8)) {
                0 -> WebSocketMessage.Binary(Bytes.wrap(ByteArray(random.below(64)) { random.byte() }))
                1 -> WebSocketMessage.Text(oversized)
                2, 3 -> WebSocketMessage.Text(FuzzText.damage(seed, random))
                else -> WebSocketMessage.Text(SamsungEventTest.mutate(seed, random))
            }
        }
    }
}

/** A live session under a flood of messages it must drop. */
class SamsungSessionFuzzTest {
    /**
     * The flood never ends or stalls the session: the reader keeps the order, the touch event after
     * it still counts, and a key press still goes out.
     */
    @Test
    fun aFloodOfBadMessagesKeepsTheSession() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired("ws-unsolicited-events")
        for (message in flood()) socket.receive(message)
        socket.receive(WebSocketMessage.Text(SamsungFixtures.tvFrame("ws-pointer", "ms.remote.touchEnable")))
        tv.waitForState { Capability.Pointer in it.capabilities }
        assertEquals(ConnectionState.Connected, tv.controller.state.value.connection)
        tv.controller.perform(Command.Key(RemoteKey.Home, KeyAction.Tap))
        assertTrue(socket.sentText.any { it.contains("KEY_HOME") })
    }

    /**
     * The info request tells the transport to stop reading at the body limit, so an endless body is
     * never buffered whole.
     */
    @Test
    fun theInfoRequestStopsAtTheBodyLimit() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        tv.connectPaired()
        val requests = tv.http.requests
        assertTrue(requests.isNotEmpty())
        assertTrue(requests.all { it.maximumResponseBytes == SamsungDeviceInfo.MAXIMUM_BODY_BYTES })
    }

    companion object {
        /**
         * 400 messages the session drops: what the decoder ignores or refuses, binary frames, an
         * oversized and a deeply nested frame, and pairing events that come after the handshake.
         */
        fun flood(): List<WebSocketMessage> {
            val random = SplitMix64(0x0000_F100_D000L)
            val texts = SamsungEventFuzzTest.texts()
            val deep = "[".repeat(100_000) + "]".repeat(100_000)
            val oversized = " ".repeat(SamsungEvent.MAXIMUM_MESSAGE_BYTES + 1)
            val flood = mutableListOf<WebSocketMessage>(
                WebSocketMessage.Text(oversized), WebSocketMessage.Text(deep), WebSocketMessage.Binary(Bytes.of(0xFF, 0x00)),
            )
            while (flood.size < 400) {
                val seed = random.pick(texts)
                val damaged = random.below(3) == 0
                val text = if (damaged) FuzzText.damage(seed, random) else SamsungEventTest.mutate(seed, random)
                if (SessionEffect.of(text) is SessionEffect.Event) continue
                flood.add(WebSocketMessage.Text(text))
            }
            return flood
        }
    }
}
