// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/BrandProberTests.swift (the "Brand probes"
// suite; "Typed address" is in LocalNetworkDiscoveryTest).
package app.telemote.discovery

import app.telemote.core.Bytes
import app.telemote.core.TVProtocol
import app.telemote.transport.HttpResponse
import app.telemote.transport.ServerTrust
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnection
import app.telemote.transport.testing.FakeStreamConnector
import app.telemote.transport.testing.FakeWebSocketConnection
import app.telemote.transport.testing.FakeWebSocketConnector
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BrandProberTest {
    private suspend fun probe(network: TestNetwork, brands: Set<ProbeBrand>): BrandProber.Report =
        network.prober().probe(HOST, brands, timeout = 400.milliseconds)

    @Test
    fun identifiesSamsungFromItsDeviceInfo() = runTest {
        val json = Bytes.wrap(BrandAnswers.samsungJson())
        val network = TestNetwork()
        network.http = FakeHttpClient { request ->
            if (request.url.toString() != "http://192.168.1.20:8001/api/v2/") throw TransportError.ConnectionRefused
            HttpResponse(status = 200, headers = mapOf("content-type" to "application/json"), body = json)
        }
        val report = probe(network, setOf(ProbeBrand.Samsung))
        val candidate = required(report.candidates.firstOrNull())
        assertTrue(report.hostResponded)
        assertEquals(TVProtocol.SamsungTizen, candidate.tvProtocol)
        assertEquals("[TV] Samsung Q80 Series (55)", candidate.name?.text)
        assertEquals(setOf("uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee"), candidate.hardwareIds)
        assertEquals(TVSupport.Supported, candidate.support)
        assertEquals(1, network.http.requests.size)
    }

    /** Every probe, the sweep's too, tries the TLS port when 8001 refuses (samsung.md §2, #28). */
    @Test
    fun triesTlsOnPort8002When8001Refuses() = runTest {
        val json = Bytes.wrap(BrandAnswers.samsungJson("frame-2022"))
        val network = TestNetwork()
        network.http = FakeHttpClient { request ->
            if (request.url.port != 8002) throw TransportError.ConnectionRefused
            HttpResponse(status = 200, body = json)
        }
        val report = probe(network, setOf(ProbeBrand.Samsung))
        assertEquals("[TV] Samsung The Frame (55)", report.candidates.firstOrNull()?.name?.text)
        assertEquals(setOf(ProbeBrand.Samsung), report.respondedBrands)
        val urls = network.http.requests.map { it.url.toString() }
        assertEquals(listOf("http://192.168.1.20:8001/api/v2/", "https://192.168.1.20:8002/api/v2/"), urls)
        assertEquals(ServerTrust.TrustOnFirstUse(pinnedSha256 = null), network.http.requests.last().trust)
    }

    /**
     * A silent 8001 (no such host, or the system still waiting for local network access) is not a
     * refusal: nothing is tried on 8002 and the brand did not answer.
     */
    @Test
    fun aSilentPort8001IsNotRetriedOnTls() = runTest {
        val network = TestNetwork()
        network.http = FakeHttpClient { throw TransportError.ConnectionFailed }
        val report = probe(network, setOf(ProbeBrand.Samsung))
        assertTrue(report.candidates.isEmpty())
        assertTrue(report.respondedBrands.isEmpty())
        assertEquals(1, network.http.requests.size)
    }

    @Test
    fun refusesOtherHttpServersOnSamsungsPort() = runTest {
        val network = TestNetwork()
        network.http = FakeHttpClient { HttpResponse(status = 200, body = Bytes.wrap("""{"name":"router"}""".toByteArray())) }
        val report = probe(network, setOf(ProbeBrand.Samsung))
        assertTrue(report.candidates.isEmpty())
        assertTrue(report.hostResponded)
    }

    @Test
    fun identifiesRoku() = runTest {
        val network = TestNetwork()
        network.http = rokuHttp(HOST)
        val report = probe(network, setOf(ProbeBrand.Roku))
        val candidate = required(report.candidates.firstOrNull())
        assertEquals(TVProtocol.RokuEcp, candidate.tvProtocol)
        assertEquals("Living Room & Den", candidate.name?.text)
        assertEquals("http://192.168.1.20:8060/query/device-info", network.http.requests.firstOrNull()?.url?.toString())
    }

    @Test
    fun identifiesLgWithHelloAndSystemInfo() = runTest {
        val connection = BrandAnswers.lgConnection()
        val network = TestNetwork()
        network.webSockets = FakeWebSocketConnector { request ->
            if (request.url.toString() != "wss://192.168.1.20:3001/") throw TransportError.ConnectionRefused
            connection
        }
        val report = probe(network, setOf(ProbeBrand.Lg))
        val candidate = required(report.candidates.firstOrNull())
        assertEquals(TVProtocol.LgWebOs, candidate.tvProtocol)
        assertEquals("OLED65C25LB", candidate.model)
        assertEquals("OLED65C25LB", candidate.name?.text)
        assertEquals(setOf("uuid:c0ffee00-0000-4000-8000-000000000001"), candidate.hardwareIds)
        assertEquals(listOf(LgHandshake.HELLO, LgHandshake.SYSTEM_INFO_REQUEST), connection.sentText)
        assertTrue(connection.closed)
        assertEquals(ServerTrust.TrustOnFirstUse(pinnedSha256 = null), network.webSockets.requests.first().trust)
    }

    @Test
    fun fallsBackToPlainWebSocketAndKeepsTheHelloWhenSystemInfoIsSilent() = runTest {
        val connection = BrandAnswers.lgConnection(answersSystemInfo = false)
        val network = TestNetwork()
        network.webSockets = FakeWebSocketConnector { request ->
            if (request.url.toString() != "ws://192.168.1.20:3000/") throw TransportError.ConnectionRefused
            connection
        }
        val report = probe(network, setOf(ProbeBrand.Lg))
        val candidate = required(report.candidates.firstOrNull())
        assertNull(candidate.model)
        assertNull(candidate.name)
        assertEquals(setOf("uuid:c0ffee00-0000-4000-8000-000000000001"), candidate.hardwareIds)
        val urls = network.webSockets.requests.map { it.url.toString() }
        assertEquals(listOf("wss://192.168.1.20:3001/", "ws://192.168.1.20:3000/"), urls)
        assertEquals(ServerTrust.System, network.webSockets.requests.last().trust)
    }

    @Test
    fun aSilentWebSocketIsNotATv() = runTest {
        val network = TestNetwork()
        network.webSockets = FakeWebSocketConnector(connection = FakeWebSocketConnection())
        val report = probe(network, setOf(ProbeBrand.Lg))
        assertTrue(report.candidates.isEmpty())
        assertTrue(report.hostResponded)
    }

    @Test
    fun identifiesAndroidTvByItsRemotePort() = runTest {
        val network = TestNetwork()
        network.streams = FakeStreamConnector { request ->
            if (request.host != HOST || request.port != BrandProber.ANDROID_TV_PORT) throw TransportError.ConnectionRefused
            FakeStreamConnection()
        }
        val report = probe(network, setOf(ProbeBrand.AndroidTv))
        assertEquals(TVProtocol.AndroidTvRemote, report.candidates.firstOrNull()?.tvProtocol)
        assertEquals(listOf("192.168.1.20:6466"), network.streams.requestedEndpoints)
    }

    @Test
    fun silentHostsAreNotReported() = runTest {
        val report = probe(TestNetwork(), ProbeBrand.EVERY_BRAND)
        assertTrue(report.candidates.isEmpty())
        assertFalse(report.hostResponded)
    }

    @Test
    fun refusedPortsShowTheHostExists() = runTest {
        val network = TestNetwork()
        network.http = FakeHttpClient { throw TransportError.ConnectionRefused }
        network.webSockets = FakeWebSocketConnector(failingWith = TransportError.ConnectionRefused)
        network.streams = FakeStreamConnector(failingWith = TransportError.ConnectionRefused)
        val report = probe(network, ProbeBrand.EVERY_BRAND)
        assertTrue(report.candidates.isEmpty())
        assertTrue(report.hostResponded)
        assertEquals(ProbeBrand.EVERY_BRAND, report.respondedBrands)
    }

    @Test
    fun slowAnswersStopAtTheDeadline() = runTest {
        val network = TestNetwork()
        network.http = FakeHttpClient {
            delay(30.seconds)
            HttpResponse(status = 200)
        }
        val started = testScheduler.currentTime
        val report = probe(network, setOf(ProbeBrand.Samsung, ProbeBrand.Roku))
        assertTrue(testScheduler.currentTime - started < 5_000)
        assertTrue(report.candidates.isEmpty())
        assertFalse(report.hostResponded)
    }

    /** A request that ignores cancellation does not hold the probe past its deadline. */
    @Test
    fun answersThatIgnoreCancellationStopAtTheDeadline() = runTest {
        val network = TestNetwork()
        network.http = FakeHttpClient {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { delay(30.seconds) }
            HttpResponse(status = 200)
        }
        val started = testScheduler.currentTime
        val report = probe(network, setOf(ProbeBrand.Roku))
        assertEquals(600L, testScheduler.currentTime - started)
        assertFalse(report.hostResponded)
    }

    private companion object {
        const val HOST = "192.168.1.20"
    }
}
