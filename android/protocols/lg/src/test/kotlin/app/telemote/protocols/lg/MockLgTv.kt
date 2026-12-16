// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGMockTVIntegrationTests.swift (MockLGTV).
package app.telemote.protocols.lg

import app.telemote.core.ControllerState
import app.telemote.core.DeviceId
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.protocols.support.JsonValue
import app.telemote.transport.OkHttpWebSocketConnector
import app.telemote.transport.ServerTrust
import app.telemote.transport.TransportError
import app.telemote.transport.WebSocketConnecting
import app.telemote.transport.WebSocketConnection
import app.telemote.transport.WebSocketMessage
import app.telemote.transport.WebSocketRequest
import app.telemote.transport.testing.FakeClientIdentityProvider
import app.telemote.transport.testing.FakeDatagramSender
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnector
import java.net.URI
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The mock LG TV on this machine: controllers for it on the app's WebSocket and TLS transport
 * ([OkHttpWebSocketConnector]), and its test-only control requests (`ssap://mock/<command>`, never
 * part of the TV protocol). A mock already answering on the test ports is reset and used; otherwise
 * [start] runs one that [stop] ends.
 */
internal class MockLgTv private constructor(
    private val webSockets: WebSocketConnecting,
    /** The mock this test started; null when it uses one that was already running. */
    private val process: MockLgProcess?,
) {
    /** The parent of the controllers' coroutines, which [stop] cancels. */
    private val controllers = Job()

    /** Ends the controllers' coroutines and, if this test started it, the mock. */
    fun stop() {
        controllers.cancel()
        process?.stop()
    }

    fun controller(
        credentials: InMemoryCredentialStore = InMemoryCredentialStore(),
        timing: LgTiming = LgTiming.STANDARD,
    ): LgController {
        val dependencies = AdapterDependencies(
            webSockets = webSockets,
            http = FakeHttpClient { throw TransportError.UnsupportedOnThisPlatform },
            streams = FakeStreamConnector { throw TransportError.UnsupportedOnThisPlatform },
            datagrams = FakeDatagramSender(),
            clientIdentities = FakeClientIdentityProvider { _, _ -> throw TransportError.UnsupportedOnThisPlatform },
            credentials = credentials,
            clientName = "Telemote",
        )
        val device = TVDevice(
            id = DEVICE_ID,
            tvProtocol = TVProtocol.LgWebOs,
            name = "Mock TV",
            host = HOST,
            port = MockLgProcess.SECURE_PORT,
        )
        return LgController(device, dependencies, timing, parent = controllers)
    }

    /** A connected controller, paired through the prompt the mock accepts. */
    suspend fun pairedController(): LgController = controller().also { it.connect(RecordingPairing()) }

    /** What the mock TV is doing: power, volume, foreground app, channel, text field, known keys. */
    suspend fun state(): Map<String, JsonValue> = control("state")["state"]?.objectValue.orEmpty()

    /** Polls the mock's state until [condition] holds; see [poll]. */
    suspend fun state(condition: (Map<String, JsonValue>) -> Boolean): Map<String, JsonValue> =
        poll({ state() }, condition)

    /** What happened on the mock after event number [sequence], oldest first. */
    suspend fun events(since: Int): List<Map<String, JsonValue>> {
        val payload = control("events", mapOf("since" to JsonValue.Num(since.toDouble())))
        return payload["events"]?.arrayValue.orEmpty().mapNotNull { it.objectValue }
    }

    /** Polls the events after [since] until [condition] holds; see [poll]. */
    suspend fun events(since: Int, condition: (List<Map<String, JsonValue>>) -> Boolean): List<Map<String, JsonValue>> =
        poll({ events(since) }, condition)

    /** The number of the latest event, so a test reads only what it caused. */
    suspend fun lastEventSequence(): Int = events(0).mapNotNull { it["seq"]?.intValue }.maxOrNull() ?: 0

    /** One control request on a connection of its own, answered within five seconds. Returns the response payload. */
    suspend fun control(command: String, payload: Map<String, JsonValue> = emptyMap()): Map<String, JsonValue> {
        val request = WebSocketRequest(
            url = URI("wss://$HOST:${MockLgProcess.SECURE_PORT}/"),
            trust = ServerTrust.TrustOnFirstUse(null),
            connectTimeout = 2.seconds,
        )
        val connection = webSockets.connect(request)
        try {
            return withTimeoutOrNull(5.seconds) { exchange(command, payload, connection) }
                ?: throw MockLgFailure.TimedOut("The mock TV did not answer $command")
        } finally {
            withContext(NonCancellable) { connection.close() }
        }
    }

    companion object {
        const val HOST = "127.0.0.1"
        val DEVICE_ID = DeviceId("lg-mock")

        /** The mock's TEST-ONLY certificate, which trust on first use pins. */
        const val CERTIFICATE = "tools/mock-tvs/lg/certs/mock-tv.cert.pem"

        /**
         * The mock for one test, reset to its start-up state with a pairing prompt the simulated user
         * accepts after 100 ms: the one already answering on the test ports, else a new one.
         */
        suspend fun start(): MockLgTv {
            // The app's limit for the LG main socket; fuzz-frames.json sends a 9 MiB frame (tv.oversized-announced).
            val webSockets = OkHttpWebSocketConnector(OkHttpWebSocketConnector.Options(maximumMessageSize = 8 shl 20))
            var mock = MockLgTv(webSockets, process = null)
            if (!mock.answers()) {
                mock = MockLgTv(webSockets, MockLgProcess.start())
            }
            try {
                mock.control("reset")
                mock.control("configure", mapOf("prompt" to JsonValue.Str("accept"), "promptDelayMs" to JsonValue.Num(100.0)))
            } catch (error: Throwable) {
                mock.stop()
                throw error
            }
            return mock
        }

        /** Polls the controller's state until [condition] holds; see [poll]. */
        suspend fun settledState(controller: LgController, condition: (ControllerState) -> Boolean): ControllerState =
            poll({ controller.state.value }, condition)

        /**
         * Reads until [condition] holds, for up to five seconds, then returns the last value either way:
         * a failed expectation then shows what was there.
         */
        suspend fun <T> poll(read: suspend () -> T, condition: (T) -> Boolean): T {
            val deadline = TimeSource.Monotonic.markNow() + 5.seconds
            var current = read()
            while (!condition(current) && !deadline.hasPassedNow()) {
                delay(20.milliseconds)
                current = read()
            }
            return current
        }

        /** Sends the request and returns its answer. */
        private suspend fun exchange(
            command: String,
            payload: Map<String, JsonValue>,
            connection: WebSocketConnection,
        ): Map<String, JsonValue> {
            val id = "control"
            connection.send(WebSocketMessage.Text(SsapCodec.request(id, "ssap://mock/$command", payload)))
            val answer = try {
                connection.messages
                    .mapNotNull { (it as? WebSocketMessage.Text)?.text }
                    .map { SsapCodec.decode(it) }
                    .first { it.testId == id }
            } catch (_: NoSuchElementException) {
                throw MockLgFailure.Closed()
            }
            return when (answer) {
                is SsapInbound.Response -> answer.payload
                is SsapInbound.Error -> throw MockLgFailure.Refused(answer.error.message)
                else -> throw MockLgFailure.Closed()
            }
        }
    }

    /** Whether a mock answers on the test ports. */
    private suspend fun answers(): Boolean = try {
        control("state")
        true
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        false
    }
}
