// Ported from ios/Packages/Transport/Tests/TransportTests/Integration/HostileServerTests.swift.
// Whatever answers on a TV's address can send anything. Garbage instead of a WebSocket upgrade, and
// garbage frames after an upgrade, must end within the request's own limits in a TransportError (or,
// where OkHttp accepts the bytes, a bounded result): no crash, no hang, and no message past its size
// limit.
package app.telemote.transport

import app.telemote.transport.HandshakeBreaker.Behavior
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

@LoopbackIntegration
@Timeout(60)
class HostileServerTest {
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @AfterEach
    fun tearDown() {
        background.cancel()
    }

    /** Bytes in answer to the request head, and what the client must make of them. */
    class Answer(
        val name: String,
        val bytes: ByteArray,
        /** Close (FIN) after the bytes; otherwise the server stays silent with the connection open. */
        val thenClose: Boolean = false,
        /** The client must fail. When false it may also succeed, but still within its limits. */
        val mustFail: Boolean = true,
        /** The one error the client must fail with, when there is one. */
        val expected: TransportError? = null,
    ) {
        override fun toString(): String = name
    }

    /** Bytes after a good upgrade. */
    class FrameCase(val name: String, val bytes: ByteArray, val mayDeliver: Boolean = true) {
        override fun toString(): String = name
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("upgradeAnswers")
    fun garbageInsteadOfAnUpgrade(answer: Answer): Unit = runBlocking {
        HandshakeBreaker.started(Behavior.Answer(answer.bytes, answer.thenClose)).use { server ->
            val request = WebSocketRequest(URI("ws://127.0.0.1:${server.port}/api/v2"), connectTimeout = CONNECT_TIMEOUT)
            val outcome = Waiting.outcome(background, CONNECT_TIMEOUT + SLACK) {
                OkHttpWebSocketConnector().connect(request).close()
            }
            check(outcome, answer.mustFail, answer.expected, server)
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("frames")
    fun garbageFramesAfterAnUpgrade(garbage: FrameCase): Unit = runBlocking {
        HandshakeBreaker.started(Behavior.UpgradeThenSend(garbage.bytes)).use { server ->
            val request = WebSocketRequest(
                URI("ws://127.0.0.1:${server.port}/api/v2"),
                connectTimeout = CONNECT_TIMEOUT,
                idleTimeout = IDLE_TIMEOUT,
            )
            val connector = OkHttpWebSocketConnector(OkHttpWebSocketConnector.Options(maximumMessageSize = MAXIMUM_MESSAGE_SIZE))
            val connected = AtomicBoolean(false)
            val delivered = CopyOnWriteArrayList<Int>()
            val outcome = Waiting.outcome(background, CONNECT_TIMEOUT + IDLE_TIMEOUT + SLACK) {
                val connection = connector.connect(request)
                connected.set(true)
                try {
                    connection.messages.collect { delivered += it.size }
                } finally {
                    connection.close()
                }
            }
            assertTrue(connected.get(), "the upgrade failed: $outcome; the server saw ${server.events}")
            check(outcome, mustFail = false, expected = null, server = server)
            assertTrue(garbage.mayDeliver || delivered.isEmpty(), "delivered messages of $delivered bytes")
            assertTrue(delivered.all { it <= MAXIMUM_MESSAGE_SIZE }, "delivered messages of $delivered bytes")
        }
    }

    /**
     * The client finished within its limits after the server answered: with a TransportError (the
     * expected one, when there is one), or with a result when it need not fail.
     */
    private fun check(outcome: Result<Unit>?, mustFail: Boolean, expected: TransportError?, server: HandshakeBreaker) {
        val seen = server.events
        assertTrue(server.reacted, "the server saw $seen")
        val result = assertNotNull(outcome, "still running past its limits; the server saw $seen")
        val error = result.exceptionOrNull()
        if (error == null) {
            assertFalse(mustFail, "succeeded; the server saw $seen")
            return
        }
        val failure = assertIs<TransportError>(error, "$error; the server saw $seen")
        if (expected != null && failure != expected) fail("$failure instead of $expected; the server saw $seen")
    }

    companion object {
        val CONNECT_TIMEOUT = 2.seconds
        val IDLE_TIMEOUT = 2.seconds

        /** Room on top of a limit for a busy runner. */
        val SLACK = 3.seconds
        const val MAXIMUM_MESSAGE_SIZE = 1_024

        private const val UPGRADE_HEAD = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"

        /** A 512 KiB header value. */
        private val LONG_VALUE = pad(524_288)

        /** Answers to a WebSocket upgrade request. OkHttp checks the accept key and header sizes itself. */
        @JvmStatic
        fun upgradeAnswers(): List<Answer> = listOf(
            Answer("random bytes", random(64, seed = 1)),
            Answer("random bytes, then close", random(4_096, seed = 2), thenClose = true),
            Answer("a cut-off upgrade answer", text("HTTP/1.1 101 Switching Protocols\r\nUpgr")),
            Answer("a cut-off upgrade answer, then close", text("HTTP/1.1 101 Swi"), thenClose = true),
            Answer("200 instead of 101", text("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")),
            Answer("NUL bytes in the status line", text("HTTP/1.1 1\u0000\u00001 Switching\u0000\r\n\r\n")),
            Answer("a header line that never ends", text(UPGRADE_HEAD + "X-Pad: " + LONG_VALUE)),
            Answer("101 without an accept key", text(UPGRADE_HEAD + "\r\n"), mustFail = false),
            Answer(
                "101 with a wrong accept key",
                text(UPGRADE_HEAD + "Sec-WebSocket-Accept: AAAAAAAAAAAAAAAAAAAAAAAAAAA=\r\n\r\n"),
                mustFail = false,
            ),
            Answer("a 512 KiB header", text(UPGRADE_HEAD + "X-Pad: " + LONG_VALUE + "\r\n\r\n"), mustFail = false),
        )

        /** Frames after the upgrade. Each case is followed by silence, so a surviving connection ends at the idle timeout. */
        @JvmStatic
        fun frames(): List<FrameCase> = listOf(
            FrameCase("invalid UTF-8 in a text frame", frame(0x81, bytes(0xC3, 0x28)), mayDeliver = false),
            FrameCase("a text frame over the size limit", frame(0x81, text(pad(2_048))), mayDeliver = false),
            FrameCase("fragments over the size limit", fragments(count = 5, size = 512), mayDeliver = false),
            FrameCase("a length of 2^63 - 1", bytes(0x82, 127, 0x7F, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 1, 2, 3), mayDeliver = false),
            FrameCase("a length with the top bit set", bytes(0x82, 127, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF), mayDeliver = false),
            FrameCase("a reserved opcode", frame(0x83, ByteArray(0)), mayDeliver = false),
            FrameCase("a fragmented ping", frame(0x09, ByteArray(0)), mayDeliver = false),
            FrameCase("a ping over 125 bytes", frame(0x89, ByteArray(200)), mayDeliver = false),
            FrameCase("a close with a 1-byte payload", frame(0x88, bytes(0x03)), mayDeliver = false),
            FrameCase("a close with an invalid reason", frame(0x88, bytes(0x03, 0xE8, 0xC3, 0x28)), mayDeliver = false),
            FrameCase("reserved bits", frame(0xF1, text("hi"))),
            FrameCase("a masked frame (RFC 6455 section 5.7)", bytes(0x81, 0x85, 0x37, 0xFA, 0x21, 0x3D, 0x7F, 0x9F, 0x4D, 0x51, 0x58)),
            FrameCase("a continuation with nothing to continue", frame(0x80, text("hi"))),
            FrameCase("a message, then a reserved opcode", frame(0x81, text("hi")) + frame(0x8B, ByteArray(0))),
            FrameCase("random bytes", random(4_096, seed = 3)),
        )

        private fun text(string: String): ByteArray = string.toByteArray()

        private fun pad(count: Int): String = "a".repeat(count)

        private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

        private fun random(count: Int, seed: Int): ByteArray = Random(seed).nextBytes(count)

        private fun frame(first: Int, payload: ByteArray): ByteArray = Frames.server(first, payload)

        /** One text message in [count] fragments of [size] bytes. */
        private fun fragments(count: Int, size: Int): ByteArray {
            val out = ByteArrayOutputStream()
            for (index in 0 until count) {
                val fin = if (index == count - 1) 0x80 else 0
                val opcode = if (index == 0) 0x01 else 0
                out.write(frame(fin or opcode, text(pad(size))))
            }
            return out.toByteArray()
        }
    }
}

/** The payload size in bytes. */
val WebSocketMessage.size: Int
    get() = when (this) {
        is WebSocketMessage.Text -> text.toByteArray().size
        is WebSocketMessage.Binary -> bytes.size
    }
