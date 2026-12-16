// Ported from the MockSamsungTV and MockSamsungProcess helpers of
// ios/Packages/Protocols/Tests/SamsungTizenTests/SamsungMockIntegrationTests.swift.
package app.telemote.protocols.samsung

import app.telemote.core.Bytes
import app.telemote.core.CredentialStore
import app.telemote.core.DeviceId
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.protocols.support.JsonLimits
import app.telemote.protocols.support.JsonValue
import app.telemote.transport.DatagramSending
import app.telemote.transport.HttpClient
import app.telemote.transport.HttpRequest
import app.telemote.transport.OkHttpHttpClient
import app.telemote.transport.OkHttpWebSocketConnector
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeClientIdentityProvider
import app.telemote.transport.testing.FakeStreamConnector
import app.telemote.transport.testing.Fixtures
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The mock Samsung TV (`tools/mock-tvs/samsung`, Node, profile 2020) for one integration test.
 * It gives controllers for the mock and access to its control API (the `/__mock` paths, test control
 * only, never part of the TV protocol).
 *
 * The adapter always uses ports 8001 and 8002, so the mock runs on its default ports. A mock already
 * answering there (`node tools/mock-tvs/samsung/server.mjs`) is reset and used. Otherwise [start]
 * starts one (`node` must be on the PATH), and [stop] ends it.
 *
 * Controllers use the app's transports with their default options: the OkHttp WebSocket (TOFU, no
 * client pings, docs/protocols/samsung.md §4.3) and HTTP client. Wake-on-LAN goes through
 * [MockWakeOnLanPort].
 */
internal class MockSamsungTv private constructor(
    private val http: HttpClient,
    /** The mock this test started; null when it uses one that was already running. */
    private val process: MockSamsungProcess?,
) {
    data class Key(val cmd: String, val key: String)

    data class Text(val text: String?, val ignored: Boolean)

    data class Field(val active: Boolean, val text: String, val ended: Boolean)

    data class Mouse(val cmd: String, val x: Int?, val y: Int?, val ignored: Boolean)

    data class Launch(val appId: String, val actionType: String?, val ok: Boolean)

    data class Wake(val valid: Boolean)

    /** The parts of `GET /__mock/state` the tests check. */
    data class State(
        val power: String,
        val promptsShown: Int,
        val denied: List<String>,
        val keys: List<Key>,
        val texts: List<Text>,
        val textReceived: Int,
        val ime: Field,
        val mouse: List<Mouse>,
        val launches: List<Launch>,
        val wol: List<Wake>,
    )

    private val controllers = ArrayList<SamsungTizenController>()

    /**
     * Puts the mock back in its start-up state: power on, records and pairing cleared, no focused
     * text field, touch off and the default options.
     */
    suspend fun reset() {
        control("/__mock/power", json("state" to "on"))
        control("/__mock/reset", json("pairing" to true))
        control("/__mock/config", OPTIONS)
        control("/__mock/ime", json("action" to "end"))
        control("/__mock/touch", json("enabled" to false))
    }

    fun controller(credentials: CredentialStore = InMemoryCredentialStore()): SamsungTizenController {
        val dependencies = AdapterDependencies(
            webSockets = OkHttpWebSocketConnector(),
            http = http,
            streams = FakeStreamConnector(failingWith = TransportError.UnsupportedOnThisPlatform),
            datagrams = MockWakeOnLanPort(WAKE_ON_LAN_PORT),
            clientIdentities = FakeClientIdentityProvider { _, _ -> throw TransportError.UnsupportedOnThisPlatform },
            credentials = credentials,
            clientName = "Telemote",
        )
        val device = TVDevice(id = DEVICE_ID, tvProtocol = TVProtocol.SamsungTizen, name = "Mock TV", host = HOST)
        val controller = SamsungTizenController(device, dependencies)
        synchronized(controllers) { controllers.add(controller) }
        return controller
    }

    /** A connected controller, paired through the prompt the mock accepts at once. */
    suspend fun pairedController(): SamsungTizenController {
        val paired = controller()
        paired.connect(RecordingPairing())
        return paired
    }

    suspend fun state(): State = decode(JsonValue.parse(control("/__mock/state"), JsonLimits.DOCUMENT))

    /**
     * Polls the state until [condition] holds, for up to five seconds, then returns the last state
     * either way. A failed check then shows what the mock recorded.
     */
    suspend fun state(condition: (State) -> Boolean): State {
        val deadline = TimeSource.Monotonic.markNow() + 5.seconds
        var current = state()
        while (!condition(current) && deadline.hasNotPassedNow()) {
            delay(20.milliseconds)
            current = state()
        }
        return current
    }

    /** Answers the pending Allow prompt (prompt mode `manual`); false when none was pending. */
    suspend fun answerPrompt(decision: String): Boolean {
        val answer = JsonValue.parse(control("/__mock/prompt", json("decision" to decision)), JsonLimits.DOCUMENT)
        return answer["resolved"]?.boolValue == true
    }

    /** Returns once the TV stopped answering: switched off past its network standby window. */
    suspend fun waitUntilDark() {
        val deadline = TimeSource.Monotonic.markNow() + 5.seconds
        while (stateOrNull() != null) {
            if (deadline.hasPassedNow()) fail("The TV still answers")
            delay(50.milliseconds)
        }
    }

    /** Returns the state once the TV answers again, switched on. */
    suspend fun waitUntilAwake(): State {
        val deadline = TimeSource.Monotonic.markNow() + 10.seconds
        while (true) {
            val current = stateOrNull()
            if (current?.power == "on") return current
            if (deadline.hasPassedNow()) fail("The TV did not wake up")
            delay(100.milliseconds)
        }
    }

    /** A control API call: a POST with [body], else a GET. Returns the answer body. */
    suspend fun control(path: String, body: String? = null): Bytes {
        val url = URI(CONTROL_URL + path)
        val request = if (body == null) {
            HttpRequest(url = url, timeout = 2.seconds)
        } else {
            HttpRequest(
                method = HttpRequest.Method.Post,
                url = url,
                headers = mapOf("content-type" to "application/json"),
                body = Bytes.wrap(body.encodeToByteArray()),
                timeout = 2.seconds,
            )
        }
        val response = http.send(request)
        if (response.status !in 200..299) fail("The mock answered $path with ${response.status}")
        return response.body
    }

    /** Ends the controllers this test made, then the mock if this test started it. */
    suspend fun stop() {
        try {
            withContext(NonCancellable) {
                for (controller in synchronized(controllers) { controllers.toList() }) {
                    try {
                        withTimeoutOrNull(2.seconds) { controller.disconnect() }
                    } finally {
                        controller.scope.cancel()
                    }
                }
            }
        } finally {
            process?.stop()
        }
    }

    private suspend fun stateOrNull(): State? = try {
        state()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    companion object {
        const val HOST = "127.0.0.1"
        const val CONTROL_URL = "http://127.0.0.1:8001"

        /** The mock's Wake-on-LAN port (`--wol-port`); real TVs listen on 9. */
        const val WAKE_ON_LAN_PORT = 40_009
        val DEVICE_ID = DeviceId("samsung-mock")

        /**
         * The runtime options the tests change, at the mock's defaults, except that the simulated user
         * accepts the Allow prompt at once.
         */
        private val OPTIONS = json(
            "prompt" to "accept", "promptDelayMs" to 0, "connectDelayMs" to 0, "appList" to null, "launchAck" to null,
            "standbyWindowMs" to 20_000, "bootDelayMs" to 3_000, "powerOffDelayMs" to 200, "pingIntervalMs" to 5_000,
        )

        /** The mock for one test, in its start-up state: the one already running, else a new one. */
        suspend fun start(): MockSamsungTv {
            val http = OkHttpHttpClient()
            val process = if (isRunning(http)) null else MockSamsungProcess.start()
            val mock = MockSamsungTv(http, process)
            try {
                mock.reset()
            } catch (error: Throwable) {
                mock.stop()
                throw error
            }
            return mock
        }

        /** A JSON object for the control API, from strings, numbers, booleans and nulls. */
        fun json(vararg members: Pair<String, Any?>): String = members.joinToString(",", "{", "}") { (name, value) ->
            val encoded = when (value) {
                null -> "null"
                is String -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
                is Number, is Boolean -> value.toString()
                else -> error("not a JSON value: $value")
            }
            "\"$name\":$encoded"
        }

        /** Whether a mock answers on the control port. */
        private suspend fun isRunning(http: HttpClient): Boolean = try {
            http.send(HttpRequest(url = URI("$CONTROL_URL/__mock/state"), timeout = 1.seconds)).status == 200
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }

        private fun decode(json: JsonValue): State = State(
            power = json.text("power").orEmpty(),
            promptsShown = json.number("promptsShown") ?: 0,
            denied = json.list("denied").mapNotNull { it.stringValue },
            keys = json.list("keys").map { Key(it.text("cmd").orEmpty(), it.text("key").orEmpty()) },
            texts = json.list("texts").map { Text(it.text("text"), it.flag("ignored")) },
            textReceived = json.number("textReceived") ?: 0,
            ime = Field(
                active = json["ime"]?.flag("active") == true,
                text = json["ime"]?.text("text").orEmpty(),
                ended = json["ime"]?.flag("ended") == true,
            ),
            mouse = json.list("mouse").map {
                Mouse(it.text("cmd").orEmpty(), it.number("x"), it.number("y"), it.flag("ignored"))
            },
            launches = json.list("launches").map {
                Launch(it.text("appId").orEmpty(), it.text("actionType"), it.flag("ok"))
            },
            wol = json.list("wol").map { Wake(it.flag("valid")) },
        )

        private fun JsonValue.text(key: String): String? = this[key]?.stringValue

        private fun JsonValue.flag(key: String): Boolean = this[key]?.boolValue == true

        private fun JsonValue.number(key: String): Int? = this[key]?.intValue

        private fun JsonValue.list(key: String): List<JsonValue> = this[key]?.arrayValue.orEmpty()
    }
}

/**
 * A mock Samsung TV process for one test (`node tools/mock-tvs/samsung/server.mjs --quiet` on the
 * default ports). A daemon thread drains its output for the life of the process, so the mock never
 * writes to a full pipe. Every wait has a limit, so a mock that hangs fails its test, not the run.
 */
internal class MockSamsungProcess private constructor(private val process: Process) {
    /** Ends the mock: a normal stop, then a forced one when it still runs three seconds later. */
    fun stop() {
        process.destroy()
        if (!process.waitFor(3, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            process.waitFor(2, TimeUnit.SECONDS)
        }
    }

    companion object {
        /** Starts the mock and returns once it listens on every port. */
        suspend fun start(): MockSamsungProcess {
            val server = Fixtures.file("tools/mock-tvs/samsung/server.mjs")
            val process = ProcessBuilder("node", server.path, "--quiet").redirectErrorStream(true).start()
            val listening = CompletableFuture<Unit>()
            thread(isDaemon = true, name = "samsung-mock-output") {
                val printed = StringBuilder()
                process.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (listening.isDone) continue
                        printed.appendLine(line)
                        // The banner ends with the control API line, printed once every port listens.
                        if ("control API" in line) listening.complete(Unit)
                    }
                }
                listening.completeExceptionally(IllegalStateException("The mock TV exited:\n$printed"))
            }
            try {
                withTimeout(15.seconds) { listening.await() }
            } catch (error: Throwable) {
                process.destroyForcibly()
                throw error
            }
            return MockSamsungProcess(process)
        }
    }
}

/**
 * Sends the magic packets meant for port 9 to the mock's Wake-on-LAN port and drops the copies for
 * port 7. Real TVs listen on 9, which needs privileges on some systems. It stands in for the app's
 * UDP sender, which :transport does not have yet.
 */
internal class MockWakeOnLanPort(private val wakeOnLanPort: Int) : DatagramSending {
    override suspend fun send(payload: Bytes, host: String, port: Int) {
        if (port != 9) return
        withContext(Dispatchers.IO) {
            DatagramSocket().use { socket ->
                val bytes = payload.toByteArray()
                socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName(host), wakeOnLanPort))
            }
        }
    }
}
