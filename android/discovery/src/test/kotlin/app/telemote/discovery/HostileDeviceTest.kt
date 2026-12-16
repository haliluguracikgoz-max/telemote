// Ported from the "Hostile devices" suite of ios/Packages/Discovery/Tests/DiscoveryTests/RandomInputTests.swift.
package app.telemote.discovery

import app.telemote.core.Bytes
import app.telemote.core.TVProtocol
import app.telemote.transport.HttpResponse
import app.telemote.transport.WebSocketMessage
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeWebSocketConnection
import app.telemote.transport.testing.FakeWebSocketConnector
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Brand probes against devices that flood, ramble or send oversized answers: no identification from
 * junk, at most eight messages read per handshake step, and no waiting for the deadline.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HostileDeviceTest {
    private suspend fun TestScope.probe(network: TestNetwork, brands: Set<ProbeBrand>): Pair<BrandProber.Report, Long> {
        val started = testScheduler.currentTime
        val report = network.prober().probe(HOST, brands, timeout = 10.seconds)
        return report to testScheduler.currentTime - started
    }

    /** The ninth message is a valid hello: it is never read, and the probe ends long before its deadline. */
    @Test
    fun aFloodingTvIsReadAtMostEightMessagesPerStep() = runTest {
        val hello = BrandAnswers.lgMessage("hello.webos26")
        val noise = List(8) { WebSocketMessage.Text("""{"type":"noise"}""") }
        val blobs = List(100) { WebSocketMessage.Binary(Bytes.wrap(ByteArray(65_536))) }
        val connection = FakeWebSocketConnection { noise + WebSocketMessage.Text(hello) + blobs }
        val network = TestNetwork()
        network.webSockets = FakeWebSocketConnector(connection = connection)
        val (report, elapsed) = probe(network, setOf(ProbeBrand.Lg))
        assertTrue(elapsed < 5_000)
        assertTrue(report.candidates.isEmpty())
        assertTrue(report.hostResponded)
        assertTrue(connection.closed)
    }

    /** Every answer is read with a size limit: one past it gives nothing, however well it starts. */
    @Test
    fun oversizedHttpAnswersGiveNoCandidate() = runTest {
        val padding = ByteArray(131_072) { 0x20 }
        val roku = Bytes.wrap(fixtureBytes(FixtureFiles.rokuBody("bodies/device-info-tv.xml")) + padding)
        val samsung = Bytes.wrap(BrandAnswers.samsungJson() + padding)
        val network = TestNetwork()
        network.http = FakeHttpClient { request ->
            val isRoku = request.url.port == BrandProber.ROKU_PORT
            val headers = if (isRoku) mapOf("server" to "Roku/16.1.0 UPnP/1.0 Roku/16.1.0") else emptyMap()
            HttpResponse(status = 200, headers = headers, body = if (isRoku) roku else samsung)
        }
        val (report, _) = probe(network, setOf(ProbeBrand.Samsung, ProbeBrand.Roku))
        assertTrue(report.candidates.isEmpty())
        assertTrue(network.http.requests.size >= 2)
        assertTrue(network.http.requests.all { it.maximumResponseBytes <= 131_072 })
    }

    /**
     * Batches of eight messages: binary junk, recorded answers and mutated ones, so the probe never
     * waits for more and every handshake path is taken.
     */
    @Test
    fun junkConversationsGiveSafeLgCandidates() = runTest {
        val random = SeededGenerator(0x5EED_0108)
        val hello = BrandAnswers.lgMessage("hello.webos26").toByteArray()
        val reply = BrandAnswers.lgMessage("getSystemInfo.before-register")
        val systemInfo = reply.replace("get_sys_info", LgHandshake.SYSTEM_INFO_ID).toByteArray()
        var identified = 0
        repeat(40) {
            val first = RandomAnswers.lgBatch(listOf(hello, systemInfo), random)
            val second = RandomAnswers.lgBatch(listOf(hello, systemInfo), random)
            val connection = FakeWebSocketConnection { message ->
                when ((message as? WebSocketMessage.Text)?.text) {
                    LgHandshake.HELLO -> first
                    LgHandshake.SYSTEM_INFO_REQUEST -> second
                    else -> emptyList()
                }
            }
            val network = TestNetwork()
            network.webSockets = FakeWebSocketConnector(connection = connection)
            val (report, elapsed) = probe(network, setOf(ProbeBrand.Lg))
            assertTrue(elapsed < 5_000)
            val candidate = report.candidates.firstOrNull() ?: return@repeat
            identified += 1
            assertTrue(candidate.tvProtocol == TVProtocol.LgWebOs && candidate.host == HOST)
            assertTrue(candidate.hardwareIds.all(Guarantees::isHardwareId))
            assertTrue(Guarantees.isSafeName(candidate.name))
            assertTrue(candidate.model?.let { Guarantees.isDisplaySafe(it, maximumLength = 40) } ?: true)
        }
        assertTrue(identified > 0)
    }

    private companion object {
        const val HOST = "192.168.1.20"
    }
}
