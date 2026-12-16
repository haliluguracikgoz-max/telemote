// Ported from ios/Packages/Protocols/Tests/SamsungTizenTests/SamsungEventTests.swift.
package app.telemote.protocols.samsung

import app.telemote.core.Bytes
import app.telemote.core.TVError
import app.telemote.protocols.support.JsonValue
import app.telemote.protocols.support.toTVError
import app.telemote.transport.WebSocketMessage
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

/**
 * What a TV message does once the session is open: the controller drops oversized and malformed
 * messages and ignores pairing events.
 */
internal sealed interface SessionEffect {
    data object Ignored : SessionEffect

    /** Over [SamsungEvent.MAXIMUM_MESSAGE_BYTES]. */
    data object Rejected : SessionEffect

    data class Event(val event: SamsungEvent) : SessionEffect

    companion object {
        fun of(text: String): SessionEffect = try {
            when (val event = SamsungEvent.decode(text)) {
                is SamsungEvent.Connected, SamsungEvent.Unauthorized, SamsungEvent.PairingTimedOut, SamsungEvent.Ignored -> Ignored
                else -> Event(event)
            }
        } catch (error: Exception) {
            if (error.toTVError() == SamsungEvent.MESSAGE_TOO_LARGE) Rejected else Ignored
        }
    }
}

class SamsungEventTest {
    @Nested
    inner class Decoding {
        @Test
        fun fuzzPayloadsDecodeAsTheFixtureSays() {
            val cases = SamsungFixtures.load("fuzz-payloads")["cases"]?.arrayValue.orEmpty()
            assertTrue(cases.size > 60)
            for (fuzzCase in cases) {
                val id = fuzzCase["id"]?.stringValue ?: ""
                val text = SamsungFixtures.payload(fuzzCase)
                fuzzCase["expectedBytes"]?.intValue?.let { assertEquals(it.toLong(), SamsungText.utf8Length(text), id) }
                val expect = fuzzCase["expect"]
                val outcome = SamsungHandshake().receive(WebSocketMessage.Text(text))
                val effect = SessionEffect.of(text)
                val result = expect?.get("result")?.stringValue ?: ""
                when {
                    result == "any" -> continue
                    fuzzCase["context"]?.stringValue == "handshake" ->
                        assertEquals(outcome(result, expect?.get("token")?.stringValue), outcome, id)
                    else -> assertEquals(effect(expect), effect, id)
                }
            }
        }

        @ParameterizedTest
        @MethodSource("app.telemote.protocols.samsung.SamsungTizenTest#sessionFixtures")
        fun handshakesFollowTheFixtures(name: String) {
            val fixture = SamsungFixtures.load(name)
            val expect = fixture["expect"]
            val handshake = SamsungHandshake()
            var outcome: SamsungHandshake.Outcome? = null
            for (frame in SamsungFixtures.handshakeFrames(fixture)) {
                if (outcome != null) break
                outcome = handshake.receive(WebSocketMessage.Text(frame))
            }
            when (expect?.get("outcome")?.stringValue ?: "") {
                "denied" -> assertEquals(SamsungHandshake.Outcome.Denied, outcome, name)
                "prompt-timeout" -> assertEquals(SamsungHandshake.Outcome.TimedOut, outcome, name)
                "failed" -> assertEquals(SamsungHandshake.Outcome.GaveUp, outcome, name)
                "closed-before-connect" -> assertNull(outcome, name)
                else -> {
                    val connected = outcome as? SamsungHandshake.Outcome.Connected
                        ?: fail("$name: no ms.channel.connect in the handshake")
                    val action = expect?.get("token")?.get("action")?.stringValue ?: return
                    val expected = tokenAction(action, expect["token"]?.get("value")?.stringValue ?: "")
                    assertEquals(expected, SamsungTokenAction.of(received = connected.token, stored = queryToken(fixture)), name)
                }
            }
        }

        @Test
        fun touchEventsBeforeTheResultAreKept() {
            val handshake = SamsungHandshake()
            var outcome: SamsungHandshake.Outcome? = null
            for (frame in SamsungFixtures.handshakeFrames(SamsungFixtures.load("ws-connect-pre-events"))) {
                outcome = handshake.receive(WebSocketMessage.Text(frame))
            }
            assertEquals(SamsungHandshake.Outcome.Connected(SamsungTestTv.TOKEN), outcome)
            assertEquals(false, handshake.touchEnabled)
            assertEquals(3, handshake.skippedMessages)
        }

        @Test
        fun binaryAndEndlessNoiseEndTheHandshake() {
            val handshake = SamsungHandshake()
            var outcome = handshake.receive(WebSocketMessage.Binary(Bytes.of(0x01, 0x02)))
            assertNull(outcome)
            repeat(SamsungHandshake.MAXIMUM_SKIPPED_MESSAGES - 1) {
                outcome = handshake.receive(WebSocketMessage.Text("""{"event":"ms.channel.ready"}"""))
            }
            assertNull(outcome)
            outcome = handshake.receive(WebSocketMessage.Text("{}"))
            assertEquals(SamsungHandshake.Outcome.GaveUp, outcome)
        }

        @Test
        fun tokensAreNormalised() {
            assertEquals("48213750", SamsungEvent.normalizedToken(JsonValue.Str("48213750")))
            assertEquals("48213750", SamsungEvent.normalizedToken(JsonValue.Num(48_213_750)))
            assertNull(SamsungEvent.normalizedToken(JsonValue.Num(1e30)))
            assertNull(SamsungEvent.normalizedToken(JsonValue.Num(-1)))
            assertNull(SamsungEvent.normalizedToken(JsonValue.Str("")))
            assertNull(SamsungEvent.normalizedToken(JsonValue.Str("48 13")))
            assertNull(SamsungEvent.normalizedToken(JsonValue.Str("7".repeat(257))))
            assertNull(SamsungEvent.normalizedToken(JsonValue.Bool(true)))
            assertNull(SamsungEvent.normalizedToken(null))
        }

        @Test
        fun strictBase64() {
            assertEquals("Hello", SamsungEvent.decodeBase64Utf8("SGVsbG8="))
            assertNull(SamsungEvent.decodeBase64Utf8("SGVsbG8"))
            assertNull(SamsungEvent.decodeBase64Utf8("SGVs=G8="))
            assertNull(SamsungEvent.decodeBase64Utf8("SGV\nbG8="))
            assertNull(SamsungEvent.decodeBase64Utf8("//79"))
            // Canonical only: QR== has unused bits set (QQ== is "A"); a leading U+FEFF is kept.
            assertEquals("A", SamsungEvent.decodeBase64Utf8("QQ=="))
            assertNull(SamsungEvent.decodeBase64Utf8("QR=="))
            assertEquals("﻿Hi", SamsungEvent.decodeBase64Utf8("77u/SGk="))
            assertNull(SamsungEvent.decodeBase64Utf8(null))
        }

        /** The handshake outcome a fuzz case expects; null keeps the handshake waiting ("ignore"). */
        private fun outcome(result: String, token: String?): SamsungHandshake.Outcome? = when (result) {
            "connected" -> SamsungHandshake.Outcome.Connected(token)
            "denied" -> SamsungHandshake.Outcome.Denied
            "prompt-timeout" -> SamsungHandshake.Outcome.TimedOut
            else -> null
        }

        private fun effect(expect: JsonValue?): SessionEffect = when (expect?.get("result")?.stringValue ?: "") {
            "app-list" -> SessionEffect.Event(
                SamsungEvent.InstalledApps(
                    expect?.get("apps")?.arrayValue.orEmpty().map { entry ->
                        val type = assertNotNull(SamsungLaunchType.entries.firstOrNull { it.wireName == entry["launchType"]?.stringValue })
                        SamsungApp(assertNotNull(entry["appId"]?.stringValue), assertNotNull(entry["name"]?.stringValue), type)
                    },
                ),
            )
            "app-list-invalid" -> SessionEffect.Event(SamsungEvent.InvalidInstalledApps)
            "launch-ack" -> SessionEffect.Event(SamsungEvent.LaunchResult(expect?.get("ok") == JsonValue.Bool(true)))
            "error" -> SessionEffect.Event(SamsungEvent.Error(expect?.get("message")?.stringValue))
            "ime-update" -> SessionEffect.Event(SamsungEvent.TextInputUpdated(expect?.get("text")?.stringValue ?: ""))
            "reject-oversized" -> SessionEffect.Rejected
            else -> SessionEffect.Ignored
        }

        /** A fixture's `token.action` as a [SamsungTokenAction]. */
        private fun tokenAction(action: String, value: String): SamsungTokenAction = when (action) {
            "store" -> SamsungTokenAction.Store(value)
            "replace" -> SamsungTokenAction.Replace(value)
            "keep" -> SamsungTokenAction.Keep
            else -> SamsungTokenAction.None
        }

        /** The token the app sent in the fixture's channel URL. */
        private fun queryToken(fixture: JsonValue): String? =
            fixture["connection"]?.get("query")?.arrayValue.orEmpty()
                .firstOrNull { it[0]?.stringValue == "token" }?.get(1)?.stringValue
    }

    @Nested
    inner class Fuzzing {
        @Test
        fun mutatedMessagesNeverCrashTheDecoders() {
            val random = SplitMix64(0x5A4D_5355_4E47)
            val seeds = seeds()
            assertTrue(seeds.size > 50)
            repeat(3_000) {
                val text = mutate(random.pick(seeds), random)
                SessionEffect.of(text)
                SamsungHandshake().receive(WebSocketMessage.Text(text))
            }
        }

        @Test
        fun randomHandshakesEndWithinTheLimit() {
            val random = SplitMix64(0x00C0_FFEE)
            val seeds = seeds()
            repeat(200) {
                val handshake = SamsungHandshake()
                var outcome: SamsungHandshake.Outcome? = null
                var steps = 0
                while (outcome == null) {
                    outcome = handshake.receive(WebSocketMessage.Text(mutate(random.pick(seeds), random)))
                    steps += 1
                }
                assertTrue(steps <= SamsungHandshake.MAXIMUM_SKIPPED_MESSAGES + 1)
            }
        }

        @Test
        fun mutatedDeviceInfoNeverCrashesTheParser() {
            val random = SplitMix64(0x1F0_2020)
            val bodies = INFO_FIXTURES.map { SamsungFixtures.infoBody(it).decodeUtf8() }
            repeat(1_000) {
                val body = mutate(random.pick(bodies), random)
                try {
                    SamsungDeviceInfo.parse(Bytes.wrap(SamsungText.utf8(body)))
                } catch (_: TVError) {
                    // Refused: fine. Anything else fails the test.
                }
            }
        }

        @Test
        fun randomMacTextNeverCrashesTheParser() {
            val random = SplitMix64(0x0200_0012_3456)
            repeat(2_000) {
                SamsungWakeOnLan.parseMac(mutate("02:00:00:12:34:56", random))
            }
        }
    }

    companion object {
        private val INFO_FIXTURES = listOf(
            SamsungTizenTest.INFO_2015, SamsungTizenTest.INFO_2016, SamsungTizenTest.INFO_2017,
            SamsungTizenTest.INFO_2020, SamsungTizenTest.INFO_2020_STANDBY, SamsungTizenTest.INFO_FRAME_2022,
        )

        private val ALPHABET: List<Int> = """{}[]":,\0123456789eE+-.truefalsenull é€😀""".codePoints().toArray().toList()

        /** Every TV frame of the session fixtures and every fuzz payload under 64 KiB. */
        fun seeds(): List<String> {
            val seeds = ArrayList<String>()
            for (name in SAMSUNG_SESSION_FIXTURES) {
                seeds += SamsungFixtures.frames(SamsungFixtures.load(name), "tv")
            }
            for (fuzzCase in SamsungFixtures.load("fuzz-payloads")["cases"]?.arrayValue.orEmpty()) {
                val text = SamsungFixtures.payload(fuzzCase)
                if (SamsungText.utf8Length(text) < 65_536) seeds.add(text)
            }
            return seeds
        }

        /** One to four edits: replace, insert, delete, truncate or duplicate a run of scalars. */
        fun mutate(seed: String, random: SplitMix64): String {
            val scalars = seed.codePoints().toArray().toMutableList()
            repeat(random.below(4) + 1) {
                val index = if (scalars.isEmpty()) 0 else random.below(scalars.size)
                val scalar = random.pick(ALPHABET)
                when (random.below(5)) {
                    0 -> if (scalars.isNotEmpty()) scalars[index] = scalar else duplicateRun(scalars, index, random)
                    1 -> scalars.add(index, scalar)
                    2 -> if (scalars.isNotEmpty()) {
                        scalars.subList(index, minOf(scalars.size, index + random.below(8) + 1)).clear()
                    } else {
                        duplicateRun(scalars, index, random)
                    }
                    3 -> if (scalars.isNotEmpty()) scalars.subList(index, scalars.size).clear() else duplicateRun(scalars, index, random)
                    else -> duplicateRun(scalars, index, random)
                }
            }
            return FuzzText.codePointString(scalars)
        }

        private fun duplicateRun(scalars: MutableList<Int>, index: Int, random: SplitMix64) {
            val end = minOf(scalars.size, index + random.below(16))
            scalars.addAll(index, ArrayList(scalars.subList(index, end)))
        }
    }
}
