// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/SweepTests.swift, on virtual time. The tests
// about iOS's Local Network prompt have no counterpart: Android sends nothing before the permission.
package app.telemote.discovery

import app.telemote.core.Bytes
import app.telemote.transport.HttpResponse
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnection
import app.telemote.transport.testing.FakeStreamConnector
import app.telemote.transport.testing.FakeWebSocketConnector
import app.telemote.transport.testing.Fixtures
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The subnet sweep (issue #28). A TV that answers no search and no mDNS question, like a 2023 Samsung
 * CU7100 (samsung.md §14.1), is found by its address alone: the sweep must reach it soon, wherever its
 * address is and whatever else was found, without asking for many addresses at once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SweepTest {
    // region Always

    /** One TV answers the multicast search, the other one only a request to its own address. */
    @Test
    fun aSecondTvThatAnswersNoSearchIsFoundToo() = runTest {
        val rokuHost = LocalNetworkDiscoveryTest.ROKU_HOST
        val network = network(ProbeBrand.Samsung, at = "192.168.1.42")
        val samsung = network.http
        val roku = rokuHttp(rokuHost)
        network.http = FakeHttpClient { request -> (if (request.url.host == rokuHost) roku else samsung).send(request) }
        network.makeMulticastLock = { FakeMulticastLock() }
        network.channel = LocalNetworkDiscoveryTest.rokuChannel(answering = Ssdp.MULTICAST_ADDRESS)
        // The sweep starts once the search has found its TV.
        val recorder = record(network.service(this, TestConfiguration.FAST.copy(sweepDelay = 1.seconds)).discover())

        assertNotNull(recorder.wait { it.isMulticastActive && it.devices.isNotEmpty() })
        assertNotNull(recorder.wait { it.devices.size == 2 })
    }

    /**
     * One look finds a TV of any brand, whether it refuses or drops what it does not expect. The TV has
     * the first address here, and the sweep asks nobody else within a minute.
     */
    @Test
    fun oneLookFindsATv() = runTest {
        for (brand in ProbeBrand.entries) {
            for (dropsOtherConnections in listOf(false, true)) {
                val network = network(brand, at = "192.168.1.1", dropsOtherConnections = dropsOtherConnections)
                val recorder = record(network.service(this, ONE_HOST_A_MINUTE).discover())
                val case = "$brand, dropping others: $dropsOtherConnections"

                val found = required(recorder.wait { it.devices.isNotEmpty() }, case)
                assertEquals(case, listOf("192.168.1.1"), found.devices.map { it.host })
                assertEquals(case, setOf(DiscoverySource.UnicastProbe), found.results.first().sources)
                recorder.stop()
            }
        }
    }

    /**
     * A TV that is starting up refuses connections until its service runs. The sweep leaves it alone for
     * `reprobeInterval`, then asks it again.
     */
    @Test
    fun aTvThatIsStartingUpIsAskedAgain() = runTest {
        val tvHost = "192.168.1.20"
        val isRunning = TestFlag()
        val json = Bytes.wrap(BrandAnswers.samsungJson())
        val network = TestNetwork()
        network.interfaces = TestInterfaces.small()
        network.http = FakeHttpClient { request ->
            if (request.url.host != tvHost) throw TransportError.ConnectionFailed
            if (!isRunning.isSet || request.url.port != 8001) throw TransportError.ConnectionRefused
            HttpResponse(status = 200, body = json)
        }
        network.streams = FakeStreamConnector { request ->
            if (request.host != tvHost) throw TransportError.ConnectionFailed
            if (!isRunning.isSet || request.port != 8001) throw TransportError.ConnectionRefused
            FakeStreamConnection()
        }
        val configuration = TestConfiguration.FAST.copy(
            reprobeInterval = 200.milliseconds,
            sweepSchedule = listOf(Duration.ZERO, 1.seconds),
            resweepInterval = 1.seconds,
        )
        val recorder = record(network.service(this, configuration).discover())

        assertTrue(eventually { network.streams.requests.any { it.host == tvHost } })
        isRunning.set()
        assertEquals(listOf(tvHost), recorder.wait { it.devices.isNotEmpty() }?.devices?.map { it.host })
    }

    // endregion

    // region Starting over

    /** A network that appears while the old one is swept does not wait for that sweep to end. */
    @Test
    fun aNewNetworkCutsTheRunningSweepShort() = runTest {
        val network = network(ProbeBrand.Samsung, at = "10.0.0.1")
        val recorder = record(network.service(this, ONE_HOST_A_MINUTE).discover())

        assertTrue(eventually { network.streams.requests.size == 4 })
        network.interfaces.set(listOf(TestInterfaces.HOME_WIFI.copy(address = "10.0.0.2")))
        assertEquals(listOf("10.0.0.1"), recorder.wait { it.devices.isNotEmpty() }?.devices?.map { it.host })
    }

    // endregion

    // region Pace

    /**
     * Each address that the phone does not know yet costs broadcasts, however many connections go there.
     * So the sweep asks one host after the other, every brand at once, and everybody once. The silence of
     * one host does not hold up the next one.
     */
    @Test
    fun hostsAreAskedOneAfterTheOther() = runTest {
        val clock = testScheduler.timeSource
        val firstRequests = LinkedHashMap<String, ComparableTimeMark>()
        val network = TestNetwork()
        network.interfaces = TestInterfaces.small()
        network.streams = FakeStreamConnector { request ->
            firstRequests.putIfAbsent(request.host, clock.markNow())
            delay(request.connectTimeout)
            throw TransportError.TimedOut
        }
        val configuration = TestConfiguration.FAST.copy(
            sweepHostInterval = 20.milliseconds,
            sweepConnectTimeout = 300.milliseconds,
        )
        record(network.service(this, configuration).discover())

        delay(5.seconds)
        val times = firstRequests.values.toList()
        assertEquals(TestInterfaces.HOSTS_OF_A_SMALL_NETWORK, times.size)
        assertEquals(List(times.size - 1) { 20.milliseconds }, times.zipWithNext { earlier, later -> later - earlier })
        val requests = network.streams.requests
        assertEquals(TestInterfaces.HOSTS_OF_A_SMALL_NETWORK * 4, requests.size)
        for ((host, ofHost) in requests.groupBy { it.host }) {
            assertEquals(host, setOf(8001, 3001, 8060, 6466), ofHost.map { it.port }.toSet())
        }
    }

    /**
     * A request that went out late does not delay the next one, but a long delay never ends in a burst:
     * how late (in milliseconds) a request was, and how long after its time the next one comes.
     */
    @Test
    fun requestsNeverBunchUp() {
        val due = TestTimeSource().markNow()
        for ((lateness, next) in listOf(0 to 60, 10 to 60, 30 to 60, 40 to 70, 5_000 to 5_030)) {
            val following = ScanSchedule.nextRequest(due, sentAt = due + lateness.milliseconds, interval = 60.milliseconds)
            assertEquals("$lateness ms late", next.milliseconds, following - due)
        }
    }

    /** The app's own numbers (README, "Timings" and "Load"). */
    @Test
    fun theDefaultsSpareTheRouterAndReachATvInTime() {
        val configuration = LocalNetworkDiscovery.Configuration()
        val interval = configuration.sweepHostInterval
        val brands = ProbeBrand.entries.size
        // The router hands the requests on faster than they come, and Android sends three per address.
        assertTrue(interval * HomeRouter.Rules().broadcastsPerSecond > 1.seconds * PhoneOnRouter.REQUESTS)
        // The likely addresses have their turn within 10 s, all those of a /24 within 38 s.
        assertTrue(configuration.sweepDelay + interval * SweepPlan.LIKELY_COUNT <= 10.seconds)
        assertTrue(configuration.sweepDelay + interval * 253 <= 38.seconds)
        // Each connection waits for the answer to the third request. After that, Android gives up.
        assertTrue(configuration.sweepConnectTimeout > PhoneOnRouter.PAUSE * (PhoneOnRouter.REQUESTS - 1))
        assertTrue(configuration.sweepConnectTimeout < PhoneOnRouter.PAUSE * PhoneOnRouter.REQUESTS)
        // Silent hosts never make the sweep wait: a connection ends 200 ms after its timeout at the latest.
        val longestLook = configuration.sweepConnectTimeout + 200.milliseconds
        assertTrue(longestLook < interval * configuration.sweepConcurrency)
        // Each connection blocks a thread.
        assertTrue(configuration.sweepConcurrency * brands <= 64)
        assertTrue(configuration.maximumConcurrentJobs * brands <= 64)
    }

    // endregion

    // region Load

    /** Without a pace, the number of hosts at once is the only limit. */
    @Test
    fun aSweepHoldsAtMost64Connections() = runTest {
        var open = 0
        var peak = 0
        val network = TestNetwork()
        network.streams = FakeStreamConnector {
            open += 1
            peak = maxOf(peak, open)
            delay(30.milliseconds)
            open -= 1
            throw TransportError.TimedOut
        }
        record(network.service(this, TestConfiguration.FAST.copy(sweepHostInterval = Duration.ZERO)).discover())

        assertTrue(eventually { network.streams.requests.size == 253 * 4 })
        assertEquals(64, peak)
    }

    /**
     * The sweep has its own connections: it never holds back a TV that a strategy points at. This one is
     * on another subnet, so only the hint leads to it.
     */
    @Test
    fun aHintIsFollowedWhileTheSweepHoldsAllItsConnections() = runTest {
        val tvHost = "192.168.2.20"
        val airPlay = FreshInstallTest.samsungAirPlay()
        val mdns = ScriptedMdnsBrowser(answers = mapOf(airPlay.service.name to airPlay.resolution.copy(addresses = listOf(tvHost))))
        val network = network(ProbeBrand.Samsung, at = tvHost)
        network.mdns = mdns
        val recorder = record(network.service(this, TestConfiguration.FAST.copy(sweepConnectTimeout = 60.seconds)).discover())

        assertTrue(eventually { network.streams.requests.size == 64 && mdns.isBrowsing })
        mdns.report(airPlay.service)
        assertEquals(listOf(tvHost), recorder.wait { it.devices.isNotEmpty() }?.devices?.map { it.host })
        assertEquals(64, network.streams.requests.size)
    }

    // endregion

    private companion object {
        /** The first host is asked at once, the second one a minute later, and answers may take their time. */
        val ONE_HOST_A_MINUTE = TestConfiguration.FAST.copy(
            sweepHostInterval = 60.seconds,
            sweepConnectTimeout = 30.seconds,
            targetedProbeTimeout = 30.seconds,
        )

        /**
         * A network with one TV, at [at]. It answers on its brand's port, and refuses every other port at
         * once unless it drops them. No other address answers anything.
         */
        fun network(brand: ProbeBrand, at: String, dropsOtherConnections: Boolean = false): TestNetwork {
            val samsungInfo = Bytes.wrap(BrandAnswers.samsungJson())
            val rokuInfo = Fixtures.bytes(FixtureFiles.rokuBody("bodies/device-info-tv.xml"))
            val lgConnection = BrandAnswers.lgConnection()
            val tvPort = when (brand) {
                ProbeBrand.Samsung -> ProbePorts.STANDARD.samsungHttp
                ProbeBrand.Lg -> BrandProber.LG_SECURE_PORT
                ProbeBrand.Roku -> BrandProber.ROKU_PORT
                ProbeBrand.AndroidTv -> BrandProber.ANDROID_TV_PORT
            }

            // Returns when the TV accepts the connection.
            suspend fun connect(host: String, port: Int, timeout: Duration) {
                if (host == at) {
                    if (port == tvPort) return
                    if (!dropsOtherConnections) throw TransportError.ConnectionRefused
                }
                delay(timeout)
                throw TransportError.TimedOut
            }

            val network = TestNetwork()
            network.http = FakeHttpClient { request ->
                connect(request.url.host, request.url.port, request.timeout)
                HttpResponse(status = 200, body = if (brand == ProbeBrand.Roku) rokuInfo else samsungInfo)
            }
            network.webSockets = FakeWebSocketConnector { request ->
                connect(request.url.host, request.url.port, request.connectTimeout)
                lgConnection
            }
            network.streams = FakeStreamConnector { request ->
                connect(request.host, request.port, request.connectTimeout)
                FakeStreamConnection()
            }
            return network
        }
    }
}
