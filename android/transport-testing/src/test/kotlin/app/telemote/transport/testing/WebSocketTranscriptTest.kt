// Ported from ios/Packages/Transport/Tests/TransportTests/ScriptedPeerTests.swift (transcripts).
package app.telemote.transport.testing

import app.telemote.transport.WebSocketMessage
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class WebSocketTranscriptTest {
    @Test
    fun convertsFramesToSteps() {
        val frames = listOf(
            FixtureJson.obj("from" to "tv", "json" to mapOf("event" to "ms.channel.connect"), "evidence" to "V2"),
            FixtureJson.obj("from" to "app", "json" to mapOf("method" to "ms.remote.control"), "minGapMs" to 300),
            FixtureJson.obj("from" to "tv", "none" to true, "forMs" to 20),
            FixtureJson.obj("from" to "tv", "json" to mapOf("event" to "x"), "repeat" to 2, "delayMs" to 5),
            FixtureJson.obj("from" to "app", "ping" to "00"),
            FixtureJson.obj("from" to "mock", "expectState" to mapOf("power" to "on")),
            FixtureJson.obj("from" to "tv", "eof" to true),
        )
        assertEquals(
            listOf(
                """reply {"event":"ms.channel.connect"}""",
                """expect JSON {"method":"ms.remote.control"}""",
                "pause 20 ms",
                "pause 5 ms",
                """reply {"event":"x"}""",
                """reply {"event":"x"}""",
                "fail closed",
            ),
            summary(WebSocketTranscript.steps(frames)),
        )
    }

    @Test
    fun filtersOneChannel() {
        val frames = listOf(
            FixtureJson.obj("from" to "client", "on" to "main", "json" to mapOf("type" to "hello", "id" to "0", "payload" to emptyMap<String, Any>())),
            FixtureJson.obj("from" to "client", "on" to "pointer", "text" to "type:button\nname:UP\n\n", "meaning" to mapOf("type" to "button")),
            FixtureJson.obj("from" to "user", "action" to "accept-prompt"),
            FixtureJson.obj("from" to "clock", "ms" to 1_000),
            FixtureJson.obj("from" to "client", "on" to "udp", "port" to 9, "hex" to "ff"),
            FixtureJson.obj("from" to "tv", "on" to "main", "silenceMs" to 10),
            FixtureJson.obj("from" to "tv", "on" to "main", "closes" to true),
        )
        assertEquals(
            listOf(
                """expect JSON {"id":"0","payload":{},"type":"hello"}""",
                "pause 1000 ms",
                "pause 10 ms",
                "close",
            ),
            summary(WebSocketTranscript.steps(frames, channel = "main")),
        )
    }

    @Test
    fun refusesWhatItCannotReplay() {
        assertEquals(
            WebSocketTranscript.UnsupportedFrame(0, "unsupported key `expectState`"),
            assertFailsWith<WebSocketTranscript.UnsupportedFrame> {
                WebSocketTranscript.steps(listOf(FixtureJson.obj("from" to "tv", "expectState" to emptyMap<String, Any>())))
            },
        )
        assertEquals(
            WebSocketTranscript.UnsupportedFrame(1, "unknown side `remote`"),
            assertFailsWith<WebSocketTranscript.UnsupportedFrame> {
                WebSocketTranscript.steps(
                    listOf(FixtureJson.obj("from" to "tv", "text" to "a"), FixtureJson.obj("from" to "remote", "text" to "b")),
                )
            },
        )
        assertEquals(
            WebSocketTranscript.UnsupportedFrame(0, "an adapter frame needs `json` or `text`"),
            assertFailsWith<WebSocketTranscript.UnsupportedFrame> {
                WebSocketTranscript.steps(listOf(FixtureJson.obj("from" to "app", "eof" to true)))
            },
        )
        assertFailsWith<WebSocketTranscript.UnsupportedFrame> {
            WebSocketTranscript.steps(listOf(FixtureJson.obj("from" to "tv", "json" to emptyMap<String, Any>(), "repeat" to 0)))
        }
        assertFailsWith<WebSocketTranscript.UnsupportedFrame> {
            WebSocketTranscript.steps(listOf(FixtureJson.obj("from" to "tv", "json" to emptyMap<String, Any>(), "repeat" to 1.5)))
        }
        assertEquals(
            WebSocketTranscript.UnsupportedFrame(0, "a TV frame needs a payload"),
            assertFailsWith<WebSocketTranscript.UnsupportedFrame> {
                WebSocketTranscript.steps(listOf(FixtureJson.obj("from" to "tv")))
            },
        )
        assertEquals(
            WebSocketTranscript.UnsupportedFrame(0, "not an object with a string `from`"),
            assertFailsWith<WebSocketTranscript.UnsupportedFrame> {
                WebSocketTranscript.steps(listOf(FixtureJson.arr("tv")))
            },
        )
        assertEquals(
            "frame 2: unknown side `remote`",
            WebSocketTranscript.UnsupportedFrame(1, "unknown side `remote`").toString(),
        )
    }

    @Test
    fun aClockFrameWithoutMillisecondsIsAnUnknownSide() {
        assertEquals(
            WebSocketTranscript.UnsupportedFrame(0, "unknown side `clock`"),
            assertFailsWith<WebSocketTranscript.UnsupportedFrame> {
                WebSocketTranscript.steps(listOf(FixtureJson.obj("from" to "clock")))
            },
        )
    }

    @Test
    fun replaysEveryRecordedSession() {
        for (file in listOf("ws-keys", "ws-connect-port8001", "ws-ping", "ws-power-frame", "ws-app-launch-no-ack")) {
            val fixture = Fixtures.json("shared/protocol-fixtures/samsung/$file.json")
            val frames = assertNotNull(fixture["frames"]?.arrayValue, file)
            assertTrue(WebSocketTranscript.steps(frames).isNotEmpty(), file)
        }
        for (file in listOf("handshake", "ssap-power", "subscriptions", "errors")) {
            val fixture = Fixtures.json("shared/protocol-fixtures/lg/$file.json")
            for (testCase in fixture["cases"]?.arrayValue.orEmpty()) {
                WebSocketTranscript.steps(testCase["steps"]?.arrayValue.orEmpty(), channel = "main")
            }
        }
    }

    private fun summary(steps: List<WebSocketScriptStep>): List<String> = steps.map { step ->
        when (step) {
            is WebSocketScriptStep.Expect -> "expect ${step.matcher}"
            is WebSocketScriptStep.Reply -> when (val message = step.message) {
                is WebSocketMessage.Text -> "reply ${message.text}"
                is WebSocketMessage.Binary -> "reply ${message.bytes.hex()}"
            }
            is WebSocketScriptStep.Pause -> "pause ${step.duration.inWholeMilliseconds} ms"
            WebSocketScriptStep.Close -> "close"
            is WebSocketScriptStep.Fail -> "fail ${step.error.message}"
        }
    }
}
