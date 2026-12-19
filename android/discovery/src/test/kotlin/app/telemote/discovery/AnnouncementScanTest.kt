// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/AnnouncementScanTests.swift, on virtual time.
package app.telemote.discovery

import app.telemote.core.Bytes
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.transport.HttpResponse
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeHttpClient
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scans of a network where the TV announces itself (issue #28): an announcement leads to the TV, and a
 * TV that announces itself but answers nothing is reported as unreachable.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AnnouncementScanTest {
    // region Found by its announcement

    @Test
    fun anAnnouncementLeadsToTheTv() = runTest {
        val network = network()
        AnnouncingTv(this, Announcement.samsung(), network.announcements)
        val recorder = record(network.service(this, WITHOUT_SWEEP).discover())

        val found = required(recorder.wait { it.devices.isNotEmpty() }, "the TV")
        assertEquals(listOf(TV_HOST), found.devices.map { it.host })
        assertEquals(setOf(DiscoverySource.UnicastProbe), found.results.first().sources)
        assertEquals(emptyList<UnreachableTV>(), found.unreachableTVs)
        assertTrue(network.streams.requests.isEmpty())
    }

    /** A listed TV goes on announcing itself, but nobody asks it again. */
    @Test
    fun aListedTvIsNotAskedAgain() = runTest {
        val network = network()
        AnnouncingTv(this, Announcement.samsung(), network.announcements, interval = 2.seconds)
        val configuration = LocalNetworkDiscovery.Configuration(sweepDelay = 600.seconds)
        val recorder = record(network.service(this, configuration).discover())

        assertNotNull(recorder.wait(timeout = 60.seconds) { it.devices.isNotEmpty() })
        val asked = network.http.requests.size
        delay(60.seconds)
        assertEquals(asked, network.http.requests.size)
    }

    /** A TV that says that it goes off is not asked. */
    @Test
    fun aGoodbyeLeadsNowhere() = runTest {
        val network = network { false }
        record(network.service(this, WITHOUT_SWEEP).discover())

        assertTrue(eventually { network.announcements.networks.isNotEmpty() })
        network.announcements.send(Announcement.samsung())
        delay(5.seconds)
        val asked = network.http.requests.size
        assertTrue(asked > 0)
        network.announcements.send(Announcement.samsung(type = "down"))
        delay(5.seconds)
        assertEquals(asked, network.http.requests.size)
    }

    /** Without multicast nothing arrives, so there is no point in listening. */
    @Test
    fun nobodyListensWithoutMulticast() = runTest {
        val network = network()
        network.makeMulticastLock = null
        val saved = TVDevice(tvProtocol = TVProtocol.SamsungTizen, name = "Den", host = TV_HOST)
        val recorder = record(network.service(this, WITHOUT_SWEEP).discover(knownDevices = listOf(saved)))

        assertNotNull(recorder.wait { it.devices.isNotEmpty() })
        delay(5.seconds)
        assertEquals(0, network.announcements.openings)
    }

    /** Before the permission is granted, the scan neither listens nor takes the multicast lock. */
    @Test
    fun nobodyListensBeforeThePermissionIsGranted() = runTest {
        val permission = TestFlag()
        val lock = FakeMulticastLock()
        val network = network()
        network.permission = permission
        network.makeMulticastLock = { lock }
        AnnouncingTv(this, Announcement.samsung(), network.announcements)
        val recorder = record(network.service(this, WITHOUT_SWEEP).discover())

        delay(5.seconds)
        assertEquals(0, network.announcements.openings)
        assertEquals(0, lock.timesAcquired)
        permission.set()
        assertNotNull(recorder.wait { it.devices.isNotEmpty() })
        assertTrue(lock.isHeld)
    }

    /** The socket may not open, for example while another app has the port for itself. */
    @Test
    fun aListenerThatDoesNotOpenIsTriedAgain() = runTest {
        val network = network()
        network.announcements = FakeAnnouncements(failedOpenings = 2)
        AnnouncingTv(this, Announcement.samsung(), network.announcements)
        val recorder = record(network.service(this, WITHOUT_SWEEP).discover())

        assertNotNull(recorder.wait { it.devices.isNotEmpty() })
    }

    /** A device that invents TVs does not keep the scan busy: only the first 32 addresses are asked. */
    @Test
    fun inventedTvsAreNotAllAsked() = runTest {
        val network = network { false }
        network.interfaces = TestInterfaces()
        val recorder = record(network.service(this, WITHOUT_SWEEP).discover())

        assertTrue(eventually { network.announcements.networks.isNotEmpty() })
        for (number in 100 until 200) {
            val uuid = "00000$number-0000-4000-8000-000000000000"
            network.announcements.send(Announcement.samsung(uuid = uuid, host = "192.168.1.$number"))
        }
        assertNotNull(recorder.wait { it.unreachableTVs.size == AnnouncedTvs.MAXIMUM_COUNT })
        delay(5.seconds)
        assertEquals(AnnouncedTvs.MAXIMUM_COUNT, network.http.requests.map { it.url.host }.toSet().size)
    }

    /**
     * The listener follows the device to another network, where the last one's TVs do not count, and
     * closes with the scan.
     */
    @Test
    fun theListenerFollowsTheNetwork() = runTest {
        val network = network { false }
        AnnouncingTv(this, Announcement.samsung(), network.announcements)
        val recorder = record(network.service(this, WITHOUT_SWEEP).discover())

        assertNotNull(recorder.wait { it.unreachableTVs.isNotEmpty() })
        network.interfaces.set(listOf(OTHER_NETWORK))
        assertTrue(eventually { network.announcements.networks == listOf(OTHER_NETWORK) })
        assertNotNull(recorder.wait { it.unreachableTVs.isEmpty() })
        recorder.stop()
        assertTrue(eventually { network.announcements.networks.isEmpty() })
    }

    /** What still waits in the last network's socket when the scan moves on is dropped. */
    @Test
    fun theLastNetworksAnnouncementsDoNotCount() = runTest {
        val network = network { false }
        val hasMoved = TestFlag()
        // The scan reads the permission right before the interfaces: the announcement arrives in between.
        network.permission = LocalNetworkPermission {
            if (hasMoved.isSet) network.announcements.send(Announcement.samsung())
            true
        }
        // The network is read every 700 ms, and the old socket is closed at the next half second: it is
        // still read when the announcement arrives.
        val configuration = WITHOUT_SWEEP.copy(interfaceCheckInterval = 700.milliseconds)
        val recorder = record(network.service(this, configuration).discover())

        assertTrue(eventually { network.announcements.networks.isNotEmpty() })
        network.interfaces.set(listOf(OTHER_NETWORK))
        hasMoved.set()
        assertTrue(eventually { network.announcements.networks == listOf(OTHER_NETWORK) })
        delay(5.seconds)
        assertTrue(recorder.wait { true }?.unreachableTVs?.isEmpty() == true)
        assertTrue(network.http.requests.isEmpty())
    }

    // endregion

    // region Unreachable

    /**
     * The TV of issue #28: it is on, but no connection gets through. It is asked with every
     * announcement, so it is found the moment that changes.
     */
    @Test
    fun aTvThatAnswersNothingIsUnreachableUntilItAnswers() = runTest {
        val isReachable = TestFlag()
        val network = network { isReachable.isSet }
        AnnouncingTv(this, Announcement.samsung(), network.announcements)
        val recorder = record(network.service(this, WITHOUT_SWEEP).discover())

        val silent = required(recorder.wait { it.unreachableTVs.isNotEmpty() }, "the unreachable TV")
        assertEquals(listOf(UNREACHABLE), silent.unreachableTVs)
        assertTrue(silent.results.isEmpty())
        val asked = network.http.requests.size
        assertTrue(eventually { network.http.requests.size >= asked + 3 })
        isReachable.set()
        val found = recorder.wait { it.devices.isNotEmpty() }
        assertEquals(emptyList<UnreachableTV>(), found?.unreachableTVs)
    }

    /** A saved TV is named, also when its address changed. */
    @Test
    fun anUnreachableSavedTvIsNamed() = runTest {
        val network = network { false }
        val saved = saved(host = "192.168.1.25")
        AnnouncingTv(this, Announcement.samsung(), network.announcements)
        val recorder = record(network.service(this, WITHOUT_SWEEP).discover(knownDevices = listOf(saved)))

        val silent = recorder.wait { it.unreachableTVs.isNotEmpty() }
        assertEquals(listOf(UNREACHABLE.copy(knownDevice = saved)), silent?.unreachableTVs)
    }

    /**
     * A TV that the scan found is not called unreachable: not after a detour to another network, when
     * nobody has asked it again, and not while it announces itself from a new address without answering.
     */
    @Test
    fun aListedTvIsNeverUnreachable() = runTest {
        val network = network()
        val tv = AnnouncingTv(this, Announcement.samsung(), network.announcements)
        val recorder = record(network.service(this, WITHOUT_SWEEP).discover())

        assertNotNull(recorder.wait { it.devices.isNotEmpty() })
        val home = network.interfaces.currentInterfaces()
        network.interfaces.set(listOf(OTHER_NETWORK))
        assertTrue(eventually { network.announcements.networks == listOf(OTHER_NETWORK) })
        network.interfaces.set(home)
        assertTrue(eventually { network.announcements.networks == home })
        delay(5.seconds)
        assertEquals(emptyList<UnreachableTV>(), recorder.wait { true }?.unreachableTVs)

        tv.switchOff()
        AnnouncingTv(this, Announcement.samsung(host = "192.168.1.25"), network.announcements)
        delay(5.seconds)
        assertEquals(emptyList<UnreachableTV>(), recorder.wait { true }?.unreachableTVs)
    }

    @Test
    fun aTvThatIsSwitchedOffLeavesTheList() = runTest {
        for (saysGoodbye in listOf(true, false)) {
            val network = network { false }
            val tv = AnnouncingTv(this, Announcement.samsung(), network.announcements)
            val configuration = if (saysGoodbye) WITHOUT_SWEEP else WITHOUT_SWEEP.copy(announcementLifetime = 1.seconds)
            val recorder = record(network.service(this, configuration).discover())

            assertNotNull(recorder.wait { it.unreachableTVs.isNotEmpty() })
            tv.switchOff()
            if (saysGoodbye) network.announcements.send(Announcement.samsung(type = "down"))
            assertNotNull("$saysGoodbye", recorder.wait { it.unreachableTVs.isEmpty() })
            recorder.stop()
        }
    }

    /**
     * Back from a freeze, a TV gets its time to answer again: it had none while the app stood still. What
     * waits in the old socket counts for nothing.
     */
    @Test
    fun aFreezeStartsTheTimeOver() = runTest {
        val clock = FreezableTimeSource(testScheduler)
        val network = network { false }
        val tv = AnnouncingTv(this, Announcement.samsung(), network.announcements)
        val configuration = WITHOUT_SWEEP.copy(unreachableAfter = 3.seconds)
        val recorder = record(network.service(this, configuration, clock).discover())

        delay(2.seconds)
        assertEquals(1, network.announcements.openings)
        clock.freeze(10.seconds)
        delay(1_500.milliseconds)
        assertEquals(2, network.announcements.openings)
        assertEquals(1, network.announcements.networks.size)
        assertTrue(recorder.wait { true }?.unreachableTVs?.isEmpty() == true)
        delay(2.seconds)
        assertTrue(recorder.wait { true }?.unreachableTVs == listOf(UNREACHABLE))
        tv.switchOff()
    }

    /**
     * The app's own numbers with a TV that announces itself every 2 s: it is asked each time, is called
     * unreachable after 6 s, and is gone 8 s after the last announcement.
     */
    @Test
    fun theDefaultsFitATvThatAnnouncesItselfEveryTwoSeconds() = runTest {
        val clock = testScheduler.timeSource
        val network = network { false }
        val tv = AnnouncingTv(this, Announcement.samsung(), network.announcements, interval = 2.seconds)
        val configuration = LocalNetworkDiscovery.Configuration(sweepDelay = 600.seconds)
        val started = clock.markNow()
        val recorder = record(network.service(this, configuration).discover())

        assertNotNull(recorder.wait(timeout = 60.seconds) { it.unreachableTVs.isNotEmpty() })
        val heardFirst = 2.seconds // the scan's first socket opens just after the TV's first announcement
        assertTrue("${started.elapsedNow()}", started.elapsedNow() in heardFirst + 6.seconds..heardFirst + 8.seconds)
        // One attempt per announcement, on both ports of the TV (8002 only when 8001 refuses).
        val asked = network.http.requests.size
        delay(20.seconds)
        assertEquals(asked + 10, network.http.requests.size)
        tv.switchOff()
        val switchedOff = clock.markNow()
        assertNotNull(recorder.wait(timeout = 60.seconds) { it.unreachableTVs.isEmpty() })
        assertTrue("${switchedOff.elapsedNow()}", switchedOff.elapsedNow() in 6.seconds..10.seconds)
    }

    // endregion

    // region Starting up

    /**
     * A TV that is starting up refuses connections at first (samsung.md §14.1). It is not unreachable,
     * and it is asked again and again, also when it does not announce itself meanwhile.
     */
    @Test
    fun aTvThatRefusesIsAskedUntilItIsUp() = runTest {
        val isUp = TestFlag()
        val network = network()
        network.http = startingTv { isUp.isSet }
        val tv = AnnouncingTv(this, Announcement.samsung(), network.announcements)
        val configuration = WITHOUT_SWEEP.copy(startupRetryInterval = 100.milliseconds)
        val recorder = record(network.service(this, configuration).discover())

        assertTrue(eventually { network.http.requests.isNotEmpty() })
        tv.switchOff()
        val asked = network.http.requests.size
        assertTrue(eventually { network.http.requests.size >= asked + 10 })
        delay(2.seconds)
        assertTrue(recorder.wait { true }?.unreachableTVs?.isEmpty() == true)
        isUp.set()
        assertEquals(listOf(TV_HOST), recorder.wait { it.devices.isNotEmpty() }?.devices?.map { it.host })
    }

    /** The same for a saved TV at its last address. Once it is found elsewhere, nobody asks there any more. */
    @Test
    fun aSavedTvsAddressThatRefusesIsAskedUntilTheTvIsFound() = runTest {
        val isUp = TestFlag()
        val lastHost = "192.168.1.25"
        val network = network()
        network.http = startingTv(other = lastHost) { isUp.isSet }
        val saved = saved(host = lastHost)
        val configuration = WITHOUT_SWEEP.copy(startupRetryInterval = 100.milliseconds)
        val recorder = record(network.service(this, configuration).discover(knownDevices = listOf(saved)))

        val questions = { network.http.requests.count { it.url.host == lastHost } }
        assertTrue(eventually { questions() >= 6 })
        isUp.set()
        AnnouncingTv(this, Announcement.samsung(), network.announcements)
        val found = recorder.wait { it.devices.isNotEmpty() }
        assertEquals(listOf(saved.id), found?.devices?.map { it.id })
        assertEquals(listOf(TV_HOST), found?.devices?.map { it.host })
        val asked = questions()
        delay(60.seconds) // longer than an answer holds back the next question
        assertTrue(questions() <= asked + 2) // one attempt, on both ports, may have been on its way
    }

    /** A TV that refused on the last network is not asked for on this one. */
    @Test
    fun aNewNetworkForgetsTheStartingTvs() = runTest {
        val network = network()
        network.http = startingTv { false }
        val tv = AnnouncingTv(this, Announcement.samsung(), network.announcements)
        record(network.service(this, WITHOUT_SWEEP.copy(startupRetryInterval = 2.seconds)).discover())

        assertTrue(eventually { network.http.requests.isNotEmpty() })
        tv.switchOff()
        val asked = network.http.requests.size
        assertTrue(eventually { network.http.requests.size > asked })
        val askedAgain = network.http.requests.size
        network.interfaces.set(listOf(OTHER_NETWORK))
        delay(10.seconds)
        assertEquals(askedAgain, network.http.requests.size)
    }

    /** A refusal that was still on its way when the network changed says nothing about the address here. */
    @Test
    fun aRefusalFromTheLastNetworkDoesNotCount() = runTest {
        val hasMoved = CompletableDeferred<Unit>()
        val isFirst = AtomicBoolean(true)
        val network = network()
        network.http = FakeHttpClient { request ->
            if (request.url.port == 8001) {
                if (!isFirst.getAndSet(false)) throw TransportError.ConnectionFailed
                hasMoved.await()
            }
            throw TransportError.ConnectionRefused
        }
        val configuration = WITHOUT_SWEEP.copy(startupRetryInterval = 100.milliseconds, targetedProbeTimeout = 60.seconds)
        record(network.service(this, configuration).discover(knownDevices = listOf(saved(host = TV_HOST))))

        assertTrue(eventually { network.http.requests.size == 1 })
        network.interfaces.set(listOf(OTHER_NETWORK))
        assertTrue(eventually { network.http.requests.size == 2 }) // a saved TV is asked on every network
        hasMoved.complete(Unit)
        delay(5.seconds)
        assertEquals(listOf(8001, 8001, 8002), network.http.requests.map { it.url.port })
    }

    // endregion

    private companion object {
        const val TV_HOST = Announcement.TV_HOST
        val UNREACHABLE = UnreachableTV(HardwareId.uuid(Announcement.UUID), TVProtocol.SamsungTizen, TV_HOST)
        val OTHER_NETWORK = NetworkInterface(name = "wlan0", address = "10.0.0.2", netmask = "255.255.255.224")

        /** Only announcements and saved addresses lead to a TV: there is no sweep. */
        val WITHOUT_SWEEP = TestConfiguration.FAST.copy(sweepDelay = 600.seconds)

        /** A small network that passes multicast. Its TV answers while [isAnswering] holds. */
        fun network(isAnswering: () -> Boolean = { true }): TestNetwork {
            val network = TestNetwork()
            network.interfaces = TestInterfaces.small()
            network.makeMulticastLock = { FakeMulticastLock() }
            network.http = FreshInstallTest.samsungHttp(isAnswering)
            return network
        }

        fun saved(host: String): TVDevice = TVDevice(
            tvProtocol = TVProtocol.SamsungTizen,
            name = "Den",
            host = host,
            hardwareIds = setOf(HardwareId.uuid(Announcement.UUID)),
        )

        /** The TV at [TV_HOST] refuses every connection until [isUp], and so does the host [other]. */
        fun startingTv(other: String? = null, isUp: () -> Boolean): FakeHttpClient {
            val json = Bytes.wrap(BrandAnswers.samsungJson())
            return FakeHttpClient { request ->
                val host = request.url.host
                if (host != TV_HOST && host != other) throw TransportError.ConnectionFailed
                if (host != TV_HOST || !isUp() || request.url.port != 8001) throw TransportError.ConnectionRefused
                HttpResponse(status = 200, body = json)
            }
        }
    }
}
