// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/SweepProbeTests.swift.
package app.telemote.discovery

import app.telemote.core.Bytes
import app.telemote.core.TVProtocol
import app.telemote.transport.HttpResponse
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnection
import app.telemote.transport.testing.FakeStreamConnector
import app.telemote.transport.testing.FakeWebSocketConnector
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sweep's look for one brand at one host: one connection, and no second one to an address that
 * stays silent.
 */
class SweepProbeTest {
    /** Nobody answered, or the connection did not get out. */
    @Test
    fun aSilentHostTakesOneConnection() = runTest {
        for (error in listOf(TransportError.TimedOut, TransportError.ConnectionFailed)) {
            val network = TestNetwork()
            network.streams = FakeStreamConnector(failingWith = error)
            assertEquals(BrandProber.Report(), look(ProbeBrand.Samsung, network))
            assertEquals(listOf("192.168.1.20:8001"), network.streams.requestedEndpoints)
            assertEquals(3.seconds, network.streams.requests.first().connectTimeout)
            assertTrue(network.http.requests.isEmpty())
        }
    }

    /** A refusal shows that the host exists, so the second ports of Samsung and LG are tried at once. */
    @Test
    fun aRefusedPortLeadsToTheSecondOne() = runTest {
        val network = network()
        for (brand in ProbeBrand.entries) {
            val report = look(brand, network)
            assertTrue(report.hostResponded)
            assertTrue(report.candidates.isEmpty())
            assertEquals(setOf(brand), report.respondedBrands)
            assertEquals(setOf(brand), report.refusedBrands)
        }
        assertEquals(listOf(8001, 3001, 8060, 6466), network.streams.requests.map { it.port })
        assertEquals(listOf("https://192.168.1.20:8002/api/v2/"), network.http.requests.map { it.url.toString() })
        assertEquals(listOf("ws://192.168.1.20:3000/"), network.webSockets.requests.map { it.url.toString() })
    }

    /** The open port gets the brand's probe, with the long timeout. */
    @Test
    fun anOpenPortGetsItsBrandsProbe() = runTest {
        val json = Bytes.wrap(BrandAnswers.samsungJson())
        val network = network(openPorts = setOf(8001))
        network.http = FakeHttpClient { HttpResponse(status = 200, body = json) }
        val report = look(ProbeBrand.Samsung, network)
        assertEquals(listOf(TVProtocol.SamsungTizen), report.candidates.map { it.tvProtocol })
        assertEquals(setOf(ProbeBrand.Samsung), report.respondedBrands)
        assertTrue(report.refusedBrands.isEmpty())
        assertEquals(listOf("http://192.168.1.20:8001/api/v2/"), network.http.requests.map { it.url.toString() })
        assertEquals(4.seconds, network.http.requests.first().timeout)
        assertEquals(listOf(8001), network.streams.requests.map { it.port })
    }

    /** A TV that accepts the connection but is too slow with its answer exists, and its brand stays due. */
    @Test
    fun anOpenPortWithoutAnAnswerStaysDue() = runTest {
        val network = network(openPorts = setOf(8001))
        network.http = FakeHttpClient { throw TransportError.TimedOut }
        val report = look(ProbeBrand.Samsung, network)
        assertTrue(report.hostResponded)
        assertTrue(report.candidates.isEmpty())
        assertTrue(report.respondedBrands.isEmpty())
    }

    /** The connection itself identifies an Android TV: there is no second one. */
    @Test
    fun anAndroidTvTakesOneConnection() = runTest {
        val network = network(openPorts = setOf(BrandProber.ANDROID_TV_PORT))
        val report = look(ProbeBrand.AndroidTv, network)
        assertEquals(listOf(TVProtocol.AndroidTvRemote), report.candidates.map { it.tvProtocol })
        assertEquals(listOf(BrandProber.ANDROID_TV_PORT), network.streams.requests.map { it.port })
    }

    /** The sweep has connections of its own (on its own threads). Probes use the app's. */
    @Test
    fun theSweepOpensItsOwnConnections() = runTest {
        val network = network()
        val sweep = FakeStreamConnector(failingWith = TransportError.TimedOut)
        val prober = BrandProber(network.http, network.webSockets, network.streams, sweepStreams = sweep)
        for (brand in ProbeBrand.entries) {
            assertFalse(prober.look(brand, HOST, connectTimeout = 3.seconds, timeout = 4.seconds).hostResponded)
        }
        assertEquals(4, sweep.requests.size)
        assertTrue(network.streams.requests.isEmpty())
        prober.probe(HOST, setOf(ProbeBrand.AndroidTv), timeout = 4.seconds)
        assertEquals(4, sweep.requests.size)
        assertEquals(1, network.streams.requests.size)
    }

    private companion object {
        const val HOST = "192.168.1.20"

        suspend fun look(brand: ProbeBrand, network: TestNetwork): BrandProber.Report =
            network.prober().look(brand, HOST, connectTimeout = 3.seconds, timeout = 4.seconds)

        /** The host accepts TCP connections on [openPorts], and refuses every other connection. */
        fun network(openPorts: Set<Int> = emptySet()): TestNetwork {
            val network = TestNetwork()
            network.http = FakeHttpClient { throw TransportError.ConnectionRefused }
            network.webSockets = FakeWebSocketConnector(failingWith = TransportError.ConnectionRefused)
            network.streams = FakeStreamConnector { request ->
                if (request.port !in openPorts) throw TransportError.ConnectionRefused
                FakeStreamConnection()
            }
            return network
        }
    }
}
