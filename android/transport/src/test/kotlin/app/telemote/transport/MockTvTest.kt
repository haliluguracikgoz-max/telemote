// Ported from URLSessionHTTPIntegrationTests and SamsungMockWebSocketTests in
// ios/Packages/Transport/Tests/TransportTests/Integration/AppleTransportIntegrationTests.swift.
package app.telemote.transport

import app.telemote.core.encodeUtf8
import app.telemote.transport.testing.FixtureJson
import app.telemote.transport.testing.Fixtures
import java.io.IOException
import java.net.URI
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/** The transports against the Node mock TVs in tools/mock-tvs; skipped where node cannot start. */
@LoopbackIntegration
@Timeout(60)
class MockTvTest {
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @BeforeEach
    fun requireNode() {
        assumeTrue(MockTvProcess.nodeAvailable, "node (>= 22) is not installed")
    }

    @AfterEach
    fun tearDown() {
        background.cancel()
    }

    @Test
    fun httpTalksToTheRokuMock(): Unit = runBlocking {
        val arguments = listOf("--port", "0", "--ssdp-port", "off", "--quiet")
        MockTvProcess.start("tools/mock-tvs/roku/server.mjs", arguments, marker = "ECP on http://").use { mock ->
            val base = URI(mock.banner.substringAfter("ECP on ").trim())
            val client = OkHttpHttpClient()

            val info = client.send(HttpRequest(url = base.resolve("query/device-info")))
            assertEquals(200, info.status)
            assertTrue(info.body.decodeUtf8().contains("<device-info>"), info.body.decodeUtf8())
            assertTrue(info.headers["content-type"]?.contains("xml") == true, "${info.headers}")

            val press = client.send(HttpRequest(method = HttpRequest.Method.Post, url = base.resolve("keypress/Home")))
            assertTrue(press.status in 200..299, "status ${press.status}") // 202 or 200 (docs/protocols/roku.md)

            val deviceInfo = base.resolve("query/device-info")
            val tooLarge = assertFailsWith<TransportError> {
                client.send(HttpRequest(url = deviceInfo, maximumResponseBytes = 16))
            }
            assertEquals(TransportError.ResponseTooLarge, tooLarge)

            client.send(HttpRequest(method = HttpRequest.Method.Post, url = base.resolve("__mock/set?latencyMs=1500")))
            val slow = assertFailsWith<TransportError> {
                client.send(HttpRequest(url = base.resolve("query/active-app"), timeout = 300.milliseconds))
            }
            assertEquals(TransportError.TimedOut, slow)

            mock.close()
            val gone = assertFailsWith<TransportError> { client.send(HttpRequest(url = deviceInfo)) }
            assertEquals(TransportError.ConnectionRefused, gone)
        }
    }

    /**
     * Samsung TVs ping the client and never answer client pings (docs/protocols/samsung.md section
     * 4.3), so the adapter relies on `WebSocketRequest.idleTimeout`: the TV's pings must keep a quiet
     * channel open, our pongs must reach the TV, and a channel without pings must time out.
     */
    @Test
    fun tvPingsKeepTheSamsungChannelOpenUntilTheyStop(): Unit = runBlocking {
        val arguments = listOf(
            "--http-port", "0", "--https-port", "0", "--no-wol", "--prompt-delay", "0", "--ping-interval", "200", "--quiet",
        )
        MockTvProcess.start("tools/mock-tvs/samsung/server.mjs", arguments, marker = "info + REST + ws://").use { mock ->
            val port = URI(mock.banner.substringAfterLast("ws://").trim()).port
            val name = Base64.getEncoder().encodeToString("Telemote".toByteArray())
            val channelUrl = URI("ws://127.0.0.1:$port/api/v2/channels/samsung.remote.control?name=$name")
            val configUrl = URI("http://127.0.0.1:$port/__mock/config")
            val stateUrl = URI("http://127.0.0.1:$port/__mock/state")
            val http = OkHttpHttpClient()

            val channel = OkHttpWebSocketConnector().connect(WebSocketRequest(url = channelUrl, idleTimeout = 2.seconds))
            val watcher = MessageWatcher(channel, background)
            val hello = assertIs<WebSocketMessage.Text>(watcher.next())
            assertTrue(hello.text.contains("ms.channel.connect"), hello.text)
            delay(3.seconds) // 1.5 idle timeouts, about 15 TV pings
            try {
                channel.send(WebSocketMessage.Text("""{"method":"ms.channel.emit","params":{"event":"telemote.test"}}"""))
            } catch (error: TransportError) {
                watcher.ended(1.seconds)
                val tvState = runCatching { http.send(HttpRequest(url = stateUrl)).body.decodeUtf8() }.getOrDefault("unavailable")
                fail("the send failed with $error; the channel ${watcher.ending ?: "had not ended"}; the TV's state: $tvState")
            }
            val state = assertNotNull(FixtureJson.parse(http.send(HttpRequest(url = stateUrl)).body))
            val pongs = state["pongs"]?.arrayValue?.size ?: 0
            assertTrue(pongs >= 5, "pongs the TV received: $pongs")
            assertEquals(0, state["clientPings"]?.intValue)

            val noPings = HttpRequest(
                method = HttpRequest.Method.Post,
                url = configUrl,
                headers = mapOf("Content-Type" to "application/json"),
                body = """{"pingIntervalMs":0}""".encodeUtf8(),
            )
            http.send(noPings)
            val quiet = OkHttpWebSocketConnector().connect(WebSocketRequest(url = channelUrl, idleTimeout = 600.milliseconds))
            val started = TimeSource.Monotonic.markNow()
            assertEquals(TransportError.TimedOut, assertFailsWith<TransportError> { quiet.messages.collect {} })
            assertTrue(started.elapsedNow() < 3.seconds, "took ${started.elapsedNow()}")
            channel.close()
        }
    }
}

/** A mock TV from tools/mock-tvs run with node; [banner] is its first output line with the marker. */
class MockTvProcess private constructor(private val process: Process, val banner: String) : AutoCloseable {
    override fun close() {
        process.destroy()
        if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly()
    }

    companion object {
        /** Whether node can be started (CI installs Node 22). */
        val nodeAvailable: Boolean by lazy {
            try {
                val probe = ProcessBuilder("node", "--version")
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start()
                probe.waitFor(10, TimeUnit.SECONDS) && probe.exitValue() == 0
            } catch (_: IOException) {
                false
            }
        }

        /** Starts `node <script> <arguments>` and waits up to 30 s for an output line with [marker]. */
        fun start(script: String, arguments: List<String>, marker: String): MockTvProcess {
            val command = listOf("node", Fixtures.file(script).path) + arguments
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val banner = CompletableFuture<String>()
            // Reads up to the banner, then drains the output until the mock exits.
            thread(isDaemon = true, name = "mock-tv-output") {
                val seen = StringBuilder()
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            if (!banner.isDone) seen.appendLine(line)
                            if (marker in line) banner.complete(line)
                        }
                    }
                } catch (_: IOException) {
                    // The process is gone.
                }
                banner.completeExceptionally(IllegalStateException("the mock TV exited:\n$seen"))
            }
            return try {
                MockTvProcess(process, banner.get(30, TimeUnit.SECONDS))
            } catch (error: Exception) {
                process.destroyForcibly()
                throw error
            }
        }
    }
}
