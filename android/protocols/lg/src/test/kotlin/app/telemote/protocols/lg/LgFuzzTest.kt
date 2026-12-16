// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGFuzzTests.swift.
package app.telemote.protocols.lg

import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.TVError
import app.telemote.core.VolumeState
import app.telemote.protocols.support.JsonValue
import java.net.URI
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** One entry of `fuzz-messages.json`, with its generator expanded. */
internal data class FuzzMessage(val name: String, val text: String, val expect: String) {
    companion object {
        fun corpus(): List<FuzzMessage> = LgFixtures.cases("fuzz-messages.json").map { entry ->
            val name = entry["name"]?.stringValue ?: fail("a corpus entry has a name")
            val expect = entry["expect"]?.stringValue ?: fail(name)
            val text = entry["text"]?.stringValue ?: run {
                val generator = entry["generator"] ?: fail(name)
                val unit = generator["repeat"]?.stringValue ?: fail(name)
                val count = generator["count"]?.intValue ?: fail(name)
                generator["prefix"]?.stringValue.orEmpty() + unit.repeat(count) + generator["suffix"]?.stringValue.orEmpty()
            }
            FuzzMessage(name, text, expect)
        }
    }
}

/**
 * Fuzzing with fixed seeds, so every run sees the same inputs: a bounded number of rounds that yield
 * now and then. A decoder may throw only [TVError]; anything else fails the test.
 */
internal class LgFuzzTest {
    @Test
    fun theCorpusIsHandledAsDocumented() {
        val corpus = FuzzMessage.corpus()
        assertTrue(corpus.size >= 35)
        for (message in corpus) {
            check(message, LgFuzz.decodeOrNull(message.text))
        }
    }

    @Test
    fun mutatedFixtureFramesNeverCrash() = runTest {
        val frames = SsapCodecTest.mainFrames("tv").map { it.second.jsonText }
        assertTrue(frames.size >= 120)
        val generator = SplitMix64(0x4C47_5753_5341_5000)
        var decoded = 0
        for (round in 0 until LgFuzz.ROUNDS) {
            if (round % LgFuzz.YIELD_INTERVAL == 0) yield()
            val mutated = LgFuzz.mutate(frames[round % frames.size], generator)
            val inbound = LgFuzz.decodeOrNull(mutated) ?: continue
            decoded += 1
            LgFuzz.exercise(inbound)
        }
        assertTrue(decoded > 0)
    }

    @Test
    fun randomTextNeverCrashes() = runTest {
        val generator = SplitMix64(2_026)
        val alphabet = "{}[]\":,.-+eE0123456789truefalsnl \\".codePoints().toArray().toList()
        var overlongNames = 0
        for (round in 0 until LgFuzz.ROUNDS) {
            if (round % LgFuzz.YIELD_INTERVAL == 0) yield()
            val builder = StringBuilder()
            repeat(generator.nextInt(97)) {
                builder.appendCodePoint(if (generator.nextBoolean()) generator.pick(alphabet) else LgFuzz.latin1(generator))
            }
            val text = builder.toString()
            LgFuzz.decodeOrNull(text)?.let { LgFuzz.exercise(it) }
            val name = LgText.displayName(text)
            if (name != null && LgText.characterCount(name) > LgText.MAXIMUM_NAME_LENGTH) {
                overlongNames += 1
            }
            LgText.identifier(text)
            LgHelloInfo.majorVersion(text)
            SsapError.parse(text)
            LgPointerSocket.isValidPath(text)
            LgIcons.url(text, LgFixtures.TV_HOST)
            LgHost.isSame(text, LgFixtures.TV_HOST)
            LgClientKey.isUsable(text)
        }
        assertEquals(0, overlongNames)
    }

    @Test
    fun pointerPathsStayOnTheTV() = runTest {
        val generator = SplitMix64(0x5054_5253)
        val escapes = ArrayList<String>()
        for (round in 0 until LgFuzz.ROUNDS) {
            if (round % LgFuzz.YIELD_INTERVAL == 0) yield()
            val path = LgFuzz.mutate(LgPointerTest.SOCKET_PATH, generator)
            val url = LgPointerSocket.url(path, LgFixtures.TV_HOST, LgFuzz.MAIN) ?: continue
            if (!LgFuzz.staysOnTheTV(url)) escapes.add(path)
        }
        assertTrue(escapes.isEmpty(), "${escapes.take(5)}")
    }

    @Test
    fun theControllerSurvivesTheCorpus() = runTest {
        val (tv, controller) = FakeLgTv.connected(this, timing = LgTiming(commandTimeout = 30.seconds))
        for (message in FuzzMessage.corpus()) {
            tv.core.send(message.text)
        }
        controller.perform(Command.SetMute(false))
        val state = controller.state.value
        assertEquals(ConnectionState.Connected, state.connection)
        assertEquals(VolumeState(level = 9, isMuted = false), state.volume)
        assertEquals(false, tv.core.latestMain?.closed)
    }

    @Test
    fun anUnusableReplyFailsTheRequest() = runTest {
        val (tv, controller) = FakeLgTv.connected(this)
        val unusable = obj("type" to "response", "id" to "0", "payload" to "yes")
        tv.core.update { it.replies = it.replies + (LgUri.SET_MUTE to unusable) }
        val error = assertThrows<TVError> { controller.perform(Command.SetMute(true)) }
        assertEquals(TVError.ProtocolViolation("SSAP request failed"), error)
        assertEquals(ConnectionState.Connected, controller.state.value.connection)
    }

    /** What `expect` promises for one corpus entry, checked on the decoded frame. */
    private fun check(message: FuzzMessage, decoded: SsapInbound?) {
        val label = message.name
        val host = LgFixtures.TV_HOST
        val payload = decoded?.testPayload.orEmpty()
        when (message.expect) {
            "ignore-frame" -> when (decoded) {
                null, SsapInbound.Ignored -> Unit
                // An id this client never uses.
                is SsapInbound.Response -> assertNull(decoded.id.toIntOrNull(), label)
                else -> fail(label)
            }
            "ignore-frame-or-parse" -> assertTrue(decoded == null || decoded.testId == "1", label)
            "fail-request" -> {
                assertEquals("1", decoded?.testId, label)
                assertTrue(LgFuzz.isFailure(decoded), label)
            }
            "treat-payload-as-empty" -> assertEquals(SsapInbound.Response("1", emptyMap()), decoded, label)
            "reject-field-values" -> {
                assertEquals("1", decoded?.testId, label)
                assertNull(LgVolumeStatus.parse(payload), label)
                assertNull(LgForegroundApp.appId(payload), label)
            }
            "refuse-to-connect" -> {
                val path = payload["socketPath"]?.stringValue.orEmpty()
                assertTrue(path.isNotEmpty(), label)
                assertNull(LgPointerSocket.url(path, host, LgFuzz.MAIN), label)
            }
            "fail-pairing" -> {
                assertEquals(LgLink.REGISTER_ID, decoded?.testId, label)
                assertThrows<TVError>(label) { LgClientKey.parse(payload) }
            }
            "cap-list" -> assertEquals(listOf("a"), LgLaunchPoints.apps(payload, host)?.map { it.id }, label)
            "close-1009" -> {
                assertTrue(LgText.utf8Length(message.text) > SsapCodec.LIMITS.maximumBytes, label)
                assertNull(decoded, label)
            }
            "parse-deterministically" -> assertEquals(LgFuzz.decodeOrNull(message.text), decoded, label)
            "sanitize-display" -> {
                val title = LgText.displayName(payload["title"]?.stringValue)
                assertTrue(title == null || LgFuzz.isClean(title), label)
            }
            else -> fail("Unknown expectation ${message.expect} in $label")
        }
    }
}

/** Helpers of the LG fuzz tests. */
internal object LgFuzz {
    val MAIN = LgEndpoint(usesTls = true, port = 3_001)

    /** Rounds of each generated fuzz test. */
    const val ROUNDS = 1_000

    /** A fuzz loop lets other coroutines run after this many rounds. */
    const val YIELD_INTERVAL = 50

    private val TOKENS = listOf("{", "}", "[", "]", "\"", "\\", ":", ",", "null", "-1", "1e999", "\\u0000", "\\ud800", "true")

    /** The frame, or null when the codec refuses it with the documented error. */
    fun decodeOrNull(text: String): SsapInbound? = try {
        SsapCodec.decode(text)
    } catch (_: TVError) {
        null
    }

    /** The client key, or null when there is none or the parser refuses it with the documented error. */
    fun clientKeyOrNull(payload: Map<String, JsonValue>): String? = try {
        LgClientKey.parse(payload)
    } catch (_: TVError) {
        null
    }

    /** The URL names the TV, a WebSocket scheme and a pointer socket path, and nothing else. */
    fun staysOnTheTV(url: URI): Boolean {
        val schemeOk = url.scheme == "wss" || url.scheme == "ws"
        val nothingElse = url.rawUserInfo == null && url.rawQuery == null && url.rawFragment == null
        return url.host == LgFixtures.TV_HOST && schemeOk && nothingElse && LgPointerSocket.isValidPath(url.path.orEmpty())
    }

    fun isFailure(inbound: SsapInbound?): Boolean = inbound?.outcome is SsapOutcome.Failure

    /** No control characters, bidirectional controls or line separators. */
    fun isClean(text: String): Boolean = text.codePoints().allMatch { codePoint ->
        when (Character.getType(codePoint).toByte()) {
            Character.CONTROL, Character.SURROGATE, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> false
            else -> codePoint !in 0x202A..0x202E && codePoint !in 0x2066..0x2069
        }
    }

    /** Runs every payload decoder on a frame and checks the bounds they promise. */
    fun exercise(inbound: SsapInbound) {
        inbound.outcome
        val payload = inbound.testPayload ?: return
        val host = LgFixtures.TV_HOST
        LgVolumeStatus.parse(payload)?.level?.let { assertTrue(it in 0..100) }
        LgPowerState.parse(payload)
        LgForegroundApp.appId(payload)
        LgServices.names(payload)
        LgNetworkInfo.macAddresses(payload)
        LgKeyboard.isFocused(payload)
        LgLaunchPoints.change(payload, host)
        LgInputs.inputs(payload)
        LgChannels.channels(payload)
        clientKeyOrNull(payload)
        LgHelloInfo.from(payload)
        LgLaunchPoints.apps(payload, host)?.let { apps ->
            assertTrue(apps.size <= LgLaunchPoints.MAXIMUM_COUNT)
            assertTrue(apps.all { LgText.characterCount(it.name) <= LgText.MAXIMUM_NAME_LENGTH && isClean(it.name) })
        }
        payload["socketPath"]?.stringValue?.let { LgPointerSocket.url(it, host, MAIN) }
    }

    /** One to four random edits: a replaced character, a deleted or repeated run, an inserted JSON token or a cut. */
    fun mutate(text: String, generator: SplitMix64): String {
        val scalars = text.codePoints().toArray().toMutableList()
        for (edit in 0 until 1 + generator.nextInt(4)) {
            if (scalars.isEmpty()) break
            val index = generator.nextInt(scalars.size)
            when (generator.nextInt(5)) {
                0 -> scalars[index] = latin1(generator)
                1 -> scalars.subList(index, minOf(scalars.size, index + 1 + generator.nextInt(16))).clear()
                2 -> {
                    val run = scalars.subList(index, minOf(scalars.size, index + 1 + generator.nextInt(32))).toList()
                    scalars.addAll(index, run)
                }
                3 -> scalars.addAll(index, generator.pick(TOKENS).codePoints().toArray().toList())
                else -> scalars.subList(index, scalars.size).clear()
            }
        }
        return StringBuilder().apply { scalars.forEach { appendCodePoint(it) } }.toString()
    }

    /** A character from U+0000 to U+00FF. */
    fun latin1(generator: SplitMix64): Int = generator.nextInt(256)
}
