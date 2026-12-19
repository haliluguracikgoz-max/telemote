// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/SamsungMockDiscoveryTests.swift.
package app.telemote.discovery

import app.telemote.core.TVProtocol
import app.telemote.transport.OkHttpHttpClient
import app.telemote.transport.SocketStreamConnector
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.Fixtures
import java.io.IOException
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Discovery against the mock Samsung TV (`tools/mock-tvs/samsung`, profile 2020) through the real
 * OkHttp transport (issue #28), in real time. They run when `TELEMOTE_INTEGRATION=1` is set, as in
 * CI (`node` must be on the PATH):
 *
 *     $env:TELEMOTE_INTEGRATION = "1"; & android/gw.ps1 -Tag discovery :discovery:testDebugUnitTest
 *
 * Each test starts its own mock on free ports and stops it at the end.
 */
class SamsungMockDiscoveryTest {
    @Before
    fun requireIntegration() {
        assumeTrue("Needs TELEMOTE_INTEGRATION=1", MockSamsungServer.isEnabled)
    }

    /**
     * The sweep's look over the real TCP transport: an open port gets the TV's info from there, a
     * closed one refuses at once and gets it over TLS.
     */
    @Test
    fun theSweepTellsAnOpenPortFromAClosedOne() = integration {
        MockSamsungServer.start().use { mock ->
            val network = TestNetwork()
            network.http = http(reaching = MockSamsungServer.HOST)
            // Nothing listens on TCP port 1 of the loopback interface.
            for (port in listOf(mock.ports.samsungHttp, 1)) {
                val ports = mock.ports.copy(samsungHttp = port)
                val report = BrandProber(network.http, network.webSockets, SocketStreamConnector(), ports = ports)
                    .look(ProbeBrand.Samsung, MockSamsungServer.HOST, connectTimeout = 3.seconds, timeout = 3.seconds)
                assertEquals(TVProtocol.SamsungTizen, report.candidates.firstOrNull()?.tvProtocol)
            }
            val expected = listOf(
                "http://127.0.0.1:${mock.ports.samsungHttp}/api/v2/",
                "https://127.0.0.1:${mock.ports.samsungHttps}/api/v2/",
            )
            assertEquals(expected, network.http.requests.map { it.url.toString() })
        }
    }

    /** The app's probe identifies the TV on its plain port. */
    @Test
    fun theProbeIdentifiesTheTv() = integration {
        MockSamsungServer.start().use { mock ->
            val network = TestNetwork()
            network.http = http(reaching = MockSamsungServer.HOST)
            val report = network.prober(mock.ports).probe(MockSamsungServer.HOST, setOf(ProbeBrand.Samsung), PROBE_TIMEOUT)
            val candidate = required(report.candidates.firstOrNull(), "a Samsung TV")
            assertEquals(TVProtocol.SamsungTizen, candidate.tvProtocol)
            assertEquals("[TV] Samsung Q80 Series (55)", candidate.name?.text)
            assertTrue(SAMSUNG_UUID in candidate.hardwareIds)
            assertEquals(listOf(mock.ports.samsungHttp), network.http.requests.map { it.url.port })
        }
    }

    /**
     * A TV that takes 2 s to answer its info (a 2023 Samsung did, samsung.md §2) is identified over the
     * network within the probe's deadline.
     */
    @Test
    fun aTvThatAnswersAfterTwoSecondsIsIdentified() = integration {
        MockSamsungServer.start().use { mock ->
            val network = TestNetwork()
            network.http = http(reaching = MockSamsungServer.HOST, answerDelay = 2.seconds)
            val prober = network.prober(mock.ports)
            // Twice at most, in case a busy machine delays the answer past its deadline once; with
            // the old 1.5 s timeout neither try could succeed.
            var report = prober.probe(MockSamsungServer.HOST, setOf(ProbeBrand.Samsung), PROBE_TIMEOUT)
            if (report.candidates.isEmpty()) {
                report = prober.probe(MockSamsungServer.HOST, setOf(ProbeBrand.Samsung), PROBE_TIMEOUT)
            }
            assertEquals(TVProtocol.SamsungTizen, report.candidates.firstOrNull()?.tvProtocol)
        }
    }

    /**
     * A closed plain port refuses at once; the same info answers over TLS, with the self-signed
     * certificate trusted on first use (samsung.md §2).
     */
    @Test
    fun aClosedPlainPortFallsBackToTls() = integration {
        MockSamsungServer.start().use { mock ->
            // Nothing listens on TCP port 1 of the loopback interface.
            val ports = mock.ports.copy(samsungHttp = 1)
            val network = TestNetwork()
            network.http = http(reaching = MockSamsungServer.HOST)
            val report = network.prober(ports).probe(MockSamsungServer.HOST, setOf(ProbeBrand.Samsung), PROBE_TIMEOUT)
            val candidate = required(report.candidates.firstOrNull(), "a Samsung TV")
            assertTrue(SAMSUNG_UUID in candidate.hardwareIds)
            val urls = network.http.requests.map { it.url.toString() }
            assertEquals(listOf("http://127.0.0.1:1/api/v2/", "https://127.0.0.1:${ports.samsungHttps}/api/v2/"), urls)
        }
    }

    /**
     * The owner's fresh install end to end, on Android 17: nothing reaches the network until the
     * local network permission is granted; then NSD reports the TV and the scan identifies it over
     * the network.
     */
    @Test
    fun findsTheTvThatNsdReportsAfterThePermission() = integration {
        MockSamsungServer.start().use { mock ->
            val permission = TestFlag()
            val airPlay = FreshInstallTest.samsungAirPlay()
            val mdns = ScriptedMdnsBrowser(answers = mapOf(airPlay.service.name to airPlay.resolution))
            val network = TestNetwork()
            network.permission = permission
            network.http = http(reaching = FreshInstallTest.TV_HOST)
            network.mdns = mdns
            val configuration = TestConfiguration.FAST.copy(ports = mock.ports, targetedProbeTimeout = 3.seconds)
            val service = LocalNetworkDiscovery(network.dependencies(Dispatchers.Default, TimeSource.Monotonic), configuration)
            val recorder = SnapshotRecorder(this, TimeSource.Monotonic, service.discover())
            try {
                assertTrue(recorder.wait { it.access == DiscoverySnapshot.Access.PermissionNeeded } != null)
                assertTrue(network.http.requests.isEmpty() && !mdns.isBrowsing)
                permission.set()
                assertTrue(eventually(TimeSource.Monotonic) { mdns.isBrowsing })
                mdns.report(airPlay.service)
                val found = recorder.wait(timeout = 10.seconds) { it.devices.isNotEmpty() }
                val device = required(found?.devices?.firstOrNull(), "the Samsung TV")
                assertEquals(TVProtocol.SamsungTizen, device.tvProtocol)
                assertEquals(FreshInstallTest.TV_HOST, device.host)
                assertTrue(SAMSUNG_UUID in device.hardwareIds)
            } finally {
                recorder.stop()
            }
        }
    }

    private companion object {
        const val SAMSUNG_UUID = "uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee"
        val PROBE_TIMEOUT = LocalNetworkDiscovery.Configuration().targetedProbeTimeout

        /** Runs [body] in real time, for a minute at most. */
        fun integration(body: suspend CoroutineScope.() -> Unit) {
            runBlocking { withTimeout(60.seconds) { body() } }
        }

        /**
         * The real OkHttp transport behind a recording fake. Requests to [reaching] go to the mock on
         * this machine, [answerDelay] late; every other request fails at once, like a missing host.
         */
        fun http(reaching: String, answerDelay: Duration = Duration.ZERO): FakeHttpClient {
            val client = OkHttpHttpClient()
            return FakeHttpClient { request ->
                if (request.url.host != reaching) throw TransportError.ConnectionFailed
                if (answerDelay > Duration.ZERO) delay(answerDelay)
                client.send(request.copy(url = MockSamsungServer.loopback(request.url)))
            }
        }
    }
}

/**
 * A mock Samsung TV process for one test: `node tools/mock-tvs/samsung/server.mjs` on free ports,
 * without Wake-on-LAN. A daemon thread drains its output for the life of the process, so the mock
 * never writes to a full pipe; every wait has a limit.
 */
internal class MockSamsungServer private constructor(private val process: Process, val ports: ProbePorts) : AutoCloseable {
    /** Ends the mock: a normal stop, then a forced one when it still runs three seconds later. */
    override fun close() {
        process.destroy()
        if (!process.waitFor(3, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            process.waitFor(2, TimeUnit.SECONDS)
        }
    }

    companion object {
        const val HOST = "127.0.0.1"

        val isEnabled: Boolean get() = System.getenv("TELEMOTE_INTEGRATION") == "1"

        /** [url] with the mock's address in place of its host. */
        fun loopback(url: URI): URI = URI(url.scheme, url.userInfo, HOST, url.port, url.path, url.query, url.fragment)

        /** Starts the mock and returns once it listens on every port. */
        fun start(): MockSamsungServer {
            val script = Fixtures.file("tools/mock-tvs/samsung/server.mjs")
            val command = listOf("node", script.path, "--http-port", "0", "--https-port", "0", "--no-wol", "--quiet")
            val process = ProcessBuilder(command).redirectErrorStream(true).start()
            val banner = CompletableFuture<String>()
            thread(isDaemon = true, name = "samsung-mock-output") {
                val printed = StringBuilder()
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            if (banner.isDone) continue
                            printed.appendLine(line)
                            // The banner ends with the control API line, printed once every port listens.
                            if ("control API" in line) banner.complete(printed.toString())
                        }
                    }
                } catch (_: IOException) {
                    // The process is gone.
                }
                banner.completeExceptionally(IllegalStateException("The mock TV exited:\n$printed"))
            }
            try {
                val text = banner.get(30, TimeUnit.SECONDS)
                val plain = required(port(text, "info + REST"), "the plain port in the banner")
                val secure = required(port(text, "TLS (wss"), "the TLS port in the banner")
                return MockSamsungServer(process, ProbePorts(samsungHttp = plain, samsungHttps = secure))
            } catch (error: Throwable) {
                process.destroyForcibly()
                throw error
            }
        }

        /** The port in the banner line that contains [label] (`  info + REST + ws://  http://127.0.0.1:53124/api/v2/`). */
        private fun port(banner: String, label: String): Int? {
            val line = banner.lineSequence().firstOrNull { label in it } ?: return null
            val start = line.indexOf("$HOST:").takeIf { it >= 0 } ?: return null
            return line.substring(start + HOST.length + 1).takeWhile { it.isDigit() }.toIntOrNull()
        }
    }
}
