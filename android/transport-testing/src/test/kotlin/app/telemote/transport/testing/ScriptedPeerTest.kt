// Ported from ios/Packages/Transport/Tests/TransportTests/ScriptedPeerTests.swift.
package app.telemote.transport.testing

import app.cash.turbine.test
import app.telemote.core.Bytes
import app.telemote.transport.TransportError
import app.telemote.transport.WebSocketMessage
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class ScriptedWebSocketTest {
    @Test
    fun followsTheScript() = runTest {
        val connection = ScriptedWebSocketConnection(
            listOf(
                WebSocketScriptStep.Expect(WebSocketMatcher.jsonContaining(FixtureJson.obj("method" to "hello"))),
                WebSocketScriptStep.Reply(WebSocketMessage.Text("""{"type":"welcome"}""")),
                WebSocketScriptStep.Expect(WebSocketMatcher.text("bye")),
                WebSocketScriptStep.Close,
            ),
            backgroundScope,
        )
        connection.send(WebSocketMessage.Text("""{"id":1,"method":"hello"}"""))
        connection.messages.test {
            assertEquals(WebSocketMessage.Text("""{"type":"welcome"}"""), awaitItem())
            connection.send(WebSocketMessage.Text("bye"))
            awaitComplete()
        }
        connection.waitUntilFinished()
        assertEquals(emptyList(), connection.violations)
        assertTrue(connection.closed)
        assertFailsWith<TransportError.Closed> { connection.send(WebSocketMessage.Text("late")) }
    }

    @Test
    fun recordsMismatchesAndCarriesOn() = runTest {
        val connection = ScriptedWebSocketConnection(
            listOf(
                WebSocketScriptStep.Expect(WebSocketMatcher.text("a")),
                WebSocketScriptStep.Expect(WebSocketMatcher.json(FixtureJson.obj("x" to 1))),
            ),
            backgroundScope,
        )
        connection.send(WebSocketMessage.Text("b"))
        connection.send(WebSocketMessage.Text("""{ "x": 1.0 }"""))
        connection.waitUntilFinished()
        assertEquals(listOf("step 1: expected text a, got text b"), connection.violations)
        assertEquals(listOf(WebSocketMessage.Text("b"), WebSocketMessage.Text("""{ "x": 1.0 }""")), connection.sent)
    }

    @Test
    fun strictScriptsFlagExtraMessages() = runTest {
        val connection = ScriptedWebSocketConnection(listOf(WebSocketScriptStep.Reply(WebSocketMessage.Text("hi"))), backgroundScope)
        connection.send(WebSocketMessage.Text("extra"))
        assertEquals(listOf("after the script: unexpected text extra"), connection.end())

        val lenient = ScriptedWebSocketConnection(
            listOf(WebSocketScriptStep.Reply(WebSocketMessage.Text("hi"))),
            backgroundScope,
            strict = false,
        )
        lenient.send(WebSocketMessage.Text("extra"))
        assertEquals(emptyList(), lenient.end())
    }

    @Test
    fun anUnfinishedScriptIsAViolation() = runTest {
        val connection = ScriptedWebSocketConnection(
            listOf(WebSocketScriptStep.Expect(WebSocketMatcher.binary(Bytes.of(1, 2)))),
            backgroundScope,
        )
        assertEquals(listOf("step 1: expected binary 0102, but the adapter closed the connection"), connection.end())
    }

    @Test
    fun pausesThroughTheInjectedFunction() = runTest {
        val pauses = mutableListOf<Duration>()
        val connection = ScriptedWebSocketConnection(
            listOf(WebSocketScriptStep.Pause(30.seconds), WebSocketScriptStep.Reply(WebSocketMessage.Text("late"))),
            backgroundScope,
            pause = { pauses.add(it) },
        )
        connection.messages.test {
            assertEquals(WebSocketMessage.Text("late"), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(listOf(30.seconds), pauses)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun pausesRunOnTheTestsVirtualTime() = runTest {
        val connection = ScriptedWebSocketConnection(
            listOf(WebSocketScriptStep.Pause(30.seconds), WebSocketScriptStep.Reply(WebSocketMessage.Text("late"))),
            backgroundScope,
        )
        connection.messages.test {
            assertEquals(WebSocketMessage.Text("late"), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(30_000L, currentTime)
    }

    @Test
    fun failingDropsTheConnection() = runTest {
        val connection = ScriptedWebSocketConnection(listOf(WebSocketScriptStep.Fail(TransportError.ConnectionFailed)), backgroundScope)
        assertFailsWith<TransportError.ConnectionFailed> { connection.messages.toList() }
        assertTrue(connection.closed)
    }
}

class ScriptedStreamTest {
    @Test
    fun matchesBytesAcrossChunks() = runTest {
        val connection = ScriptedStreamConnection(
            listOf(
                StreamScriptStep.Expect(Bytes.of(1, 2, 3, 4)),
                StreamScriptStep.Reply(Bytes.of(9)),
                StreamScriptStep.Expect(Bytes.of(5)),
            ),
            backgroundScope,
        )
        connection.send(Bytes.of(1, 2))
        connection.send(Bytes.of(3, 4, 5))
        connection.incoming.test {
            assertEquals(Bytes.of(9), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(emptyList(), connection.end())
        assertEquals(listOf(Bytes.of(1, 2), Bytes.of(3, 4, 5)), connection.sent)
    }

    @Test
    fun reportsWrongAndExtraBytes() = runTest {
        val connection = ScriptedStreamConnection(listOf(StreamScriptStep.Expect(Bytes.of(1, 2))), backgroundScope)
        connection.send(Bytes.of(1, 3, 7))
        assertEquals(listOf("step 1: expected 0102, got 0103", "after the script: unexpected 07"), connection.end())
    }

    @Test
    fun reportsAnAdapterThatClosedEarly() = runTest {
        val connection = ScriptedStreamConnection(listOf(StreamScriptStep.Expect(Bytes.of(1, 2, 3))), backgroundScope)
        connection.send(Bytes.of(1))
        assertEquals(listOf("step 1: expected 010203, but the adapter closed after 01"), connection.end())
    }

    @Test
    fun closesAndFails() = runTest {
        val closing = ScriptedStreamConnection(listOf(StreamScriptStep.Reply(Bytes.of(1)), StreamScriptStep.Close), backgroundScope)
        assertEquals(listOf(Bytes.of(1)), closing.incoming.toList())
        assertFailsWith<TransportError.Closed> { closing.send(Bytes.of(2)) }

        val failing = ScriptedStreamConnection(listOf(StreamScriptStep.Fail(TransportError.TimedOut)), backgroundScope)
        assertFailsWith<TransportError.TimedOut> { failing.incoming.toList() }
    }

    @Test
    fun longChunksAreClippedInReports() = runTest {
        val connection = ScriptedStreamConnection(listOf(StreamScriptStep.Expect(Bytes.of(0))), backgroundScope)
        connection.send(Bytes.wrap(ByteArray(100) { 1 }))
        val violations = connection.end()
        assertEquals(2, violations.size)
        assertTrue(violations[1].endsWith("… (99 bytes)"), violations[1])
    }
}
