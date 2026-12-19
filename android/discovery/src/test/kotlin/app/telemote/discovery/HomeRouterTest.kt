// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/HomeRouterTests.swift. The router is the same;
// the phone looks addresses up as Linux does, not as iOS does (README, "Differences from iOS").
package app.telemote.discovery

import app.telemote.core.Bytes
import app.telemote.transport.HttpResponse
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeHttpClient
import app.telemote.transport.testing.FakeStreamConnection
import app.telemote.transport.testing.FakeStreamConnector
import java.util.PriorityQueue
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A home router (issue #28). It hands broadcasts on to its Wi-Fi devices one by one. The others wait in
 * a buffer, and a full buffer loses some.
 */
internal class HomeRouter(private val rules: Rules = Rules()) {
    /**
     * What a router does with broadcasts. On one router 22 to 35 per second were measured; how many it
     * holds, and which ones it drops, is not known. The defaults are the worst case: the slowest rate and
     * what Linux does (`net/mac80211/tx.c`).
     */
    data class Rules(
        val broadcastsPerSecond: Int = 22,
        val bufferSize: Int = 128,
        /** Whether a full buffer drops the broadcast that waits longest, or the one that just came. */
        val dropsOldest: Boolean = true,
    ) {
        companion object {
            val ALL = listOf(22, 33).flatMap { rate ->
                listOf(128, 512).flatMap { size -> listOf(true, false).map { Rules(rate, size, it) } }
            }
        }
    }

    /** Broadcasts it lost. */
    var dropped = 0
        private set

    /** When the first broadcast for each address reached the Wi-Fi devices. */
    val handedOn = HashMap<String, Duration>()

    private val waiting = ArrayDeque<String>()
    private var nextHandOn = Duration.ZERO

    /** Takes a broadcast about [address] at [now], which never goes back. */
    fun broadcast(address: String, now: Duration) {
        advance(now)
        if (waiting.size == rules.bufferSize) {
            dropped += 1
            if (!rules.dropsOldest) return
            waiting.removeFirst()
        }
        waiting.addLast(address)
    }

    /** Hands on the broadcasts whose turn came by [now]. */
    fun advance(now: Duration) {
        while (waiting.isNotEmpty() && nextHandOn <= now) {
            handedOn.putIfAbsent(waiting.removeFirst(), nextHandOn)
            nextHandOn += 1.seconds / rules.broadcastsPerSecond
        }
        if (waiting.isEmpty()) nextHandOn = maxOf(nextHandOn, now)
    }
}

/**
 * An Android phone behind a [HomeRouter]. Linux (`net/core/neighbour.c`, arp(7)) asks the whole network
 * for an address that it does not know: at once, and twice more after a [PAUSE] each, whether a
 * connection still waits or not. One pause after the last request it gives up, and the next packet
 * starts over. The [device] that gets a request answers, however late that is, and the phone knows the
 * way from then on. Nobody has any other address.
 */
internal class PhoneOnRouter(private val device: String?, rules: HomeRouter.Rules = HomeRouter.Rules()) {
    private class Request(val address: String, val at: Duration, val order: Int)

    val router = HomeRouter(rules)

    /** The requests that went out. */
    var requests = 0
        private set

    private val lookups = HashMap<String, Duration>()
    private val planned = PriorityQueue<Request>(compareBy({ it.at }, { it.order }))
    private var plannedSoFar = 0

    /** Sends a packet to [address] at [now], which never goes back. */
    fun send(address: String, now: Duration) {
        if (isKnown(address, now) || isLookingUp(address, now)) return
        lookups[address] = now
        for (repetition in 0 until REQUESTS) {
            planned += Request(address, now + PAUSE * repetition, plannedSoFar++)
        }
        advance(now)
    }

    /** Whether the phone knows the way to [address] by [now]. */
    fun isKnown(address: String, now: Duration): Boolean {
        advance(now)
        return address == device && address in router.handedOn
    }

    /** Whether the phone still asks for [address]. Once it stops, every connection there fails. */
    fun isLookingUp(address: String, now: Duration): Boolean {
        val started = lookups[address] ?: return false
        return now < started + PAUSE * REQUESTS
    }

    private fun advance(now: Duration) {
        while (true) {
            val next = planned.peek()?.takeIf { it.at <= now } ?: break
            planned.remove()
            router.advance(next.at)
            // An answer ends the lookup.
            if (next.address == device && next.address in router.handedOn) continue
            requests += 1
            router.broadcast(next.address, next.at)
        }
        router.advance(now)
    }

    companion object {
        /** `mcast_solicit` in `/proc/sys/net/ipv4/neigh`. */
        const val REQUESTS = 3

        /** `retrans_time_ms` there. Android sets it on Wi-Fi; plain Linux has 1 s. */
        val PAUSE = 750.milliseconds
    }
}

/** The sweep behind such a router. */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeRouterSweepTest {
    /**
     * A fresh install with the app's own timings: no TV is saved, and only the sweep can find this one. It
     * is the 63rd host or the last one, and it answers nothing but connections to its own address.
     */
    @Test
    fun aTvIsFoundWhereverItsAddressIs() = runTest {
        assertEquals(253, HOSTS.size)
        for ((place, limit) in listOf(63 to 10.seconds, 253 to 39.seconds)) {
            val tvHost = HOSTS[place - 1]
            val network = RouterNetwork(tvHost, testScheduler.timeSource)
            val started = testScheduler.timeSource.markNow()
            val service = network.testNetwork().service(this, LocalNetworkDiscovery.Configuration())
            val recorder = record(service.discover())

            val found = recorder.wait(timeout = 60.seconds) { it.devices.isNotEmpty() }
            assertEquals(listOf(tvHost), found?.devices?.map { it.host })
            assertTrue("after ${started.elapsedNow()}", started.elapsedNow() <= limit)
            assertEquals(0, network.phone.router.dropped)
            recorder.stop()
        }
    }

    /**
     * The same numbers, whatever the router does with too many requests: none gets lost, and every address
     * is reached while its connection still waits.
     */
    @Test
    fun everyAddressIsReachedInTime() {
        val configuration = LocalNetworkDiscovery.Configuration()
        for (rules in HomeRouter.Rules.ALL) {
            val phone = PhoneOnRouter(device = null, rules)
            // The first search round is on its way, too.
            repeat(8) { phone.router.broadcast(Ssdp.MULTICAST_ADDRESS, Duration.ZERO) }
            val looks = SweepPlan.turns(HOSTS, isFirstSweep = true, random = Random(28))
                .mapIndexed { index, host -> host to configuration.sweepHostInterval * index }
            for ((host, at) in looks) {
                phone.send(host, at)
            }
            phone.isKnown(HOSTS.last(), 10.seconds * 60)
            assertEquals("$rules", 0, phone.router.dropped)
            for ((index, look) in looks.withIndex()) {
                val (host, at) = look
                val reached = required(phone.router.handedOn[host], "$host with $rules")
                assertTrue("$host with $rules", reached <= at + configuration.sweepConnectTimeout)
                assertTrue("$host with $rules", reached <= if (index < SweepPlan.LIKELY_COUNT) 10.seconds else 39.seconds)
            }
        }
    }

    /**
     * iOS sends one request per look, so its sweep asks a host every 65 ms, everybody twice. Here each of
     * those looks sends three, and all but the quick router with the large buffer lose hundreds of them.
     */
    @Test
    fun thePaceOfIosWouldLoseRequests() {
        for (rules in HomeRouter.Rules.ALL.filter { it.broadcastsPerSecond == 22 || it.bufferSize == 128 }) {
            val phone = PhoneOnRouter(device = null, rules)
            for ((index, host) in (HOSTS + HOSTS).withIndex()) {
                phone.send(host, 65.milliseconds * index)
            }
            phone.isKnown(HOSTS.last(), 10.seconds * 60)
            assertTrue("$rules: ${phone.router.dropped}", phone.router.dropped > 200)
        }
    }

    /** The first Android version sent its searches to every host of a /24 at once. Every router loses many. */
    @Test
    fun searchesToEveryHostLoseRequests() {
        for (rules in HomeRouter.Rules.ALL) {
            val phone = PhoneOnRouter(device = null, rules)
            for (host in HOSTS) {
                phone.send(host, Duration.ZERO)
            }
            phone.isKnown(HOSTS.last(), 10.seconds * 60)
            assertTrue("$rules: ${phone.router.dropped}", phone.router.dropped > 150)
        }
    }

    private companion object {
        /** The order in which the sweep of the phone's /24 asks its hosts. */
        val HOSTS = SweepPlan.likelyFirst(SubnetPlanner.sweepHosts(TestInterfaces.HOME_WIFI), TestInterfaces.HOME_WIFI.address)
    }
}

/** A scan's network behind a router, on [clock]. The only device is a Samsung TV at [tvHost]. */
private class RouterNetwork(private val tvHost: String, private val clock: TimeSource.WithComparableMarks) {
    val phone = PhoneOnRouter(device = tvHost)
    private val started = clock.markNow()
    private val now: Duration get() = started.elapsedNow()

    fun testNetwork(): TestNetwork {
        val info = Bytes.wrap(BrandAnswers.samsungJson())
        val network = TestNetwork()
        network.makeMulticastLock = { FakeMulticastLock() }
        network.http = FakeHttpClient { request ->
            connect(request.url.host, request.url.port, request.timeout)
            HttpResponse(status = 200, body = info)
        }
        network.streams = FakeStreamConnector { request ->
            connect(request.host, request.port, request.connectTimeout)
            FakeStreamConnection()
        }
        network.channel = FakeDatagramChannel { sent ->
            if (sent.host == Ssdp.MULTICAST_ADDRESS) phone.router.broadcast(sent.host, now) else phone.send(sent.host, now)
            emptyList()
        }
        return network
    }

    /** A TCP connection. The TV accepts it on 8001 and refuses it on every other port. */
    private suspend fun connect(host: String, port: Int, timeout: Duration) {
        val deadline = clock.markNow() + timeout
        phone.send(host, now)
        while (!phone.isKnown(host, now)) {
            if (deadline.hasPassedNow()) throw TransportError.TimedOut
            if (!phone.isLookingUp(host, now)) throw TransportError.ConnectionFailed
            delay(50.milliseconds)
        }
        if (port != 8001) throw TransportError.ConnectionRefused
    }
}

/** The router's and the phone's own rules. */
class HomeRouterTest {
    @Test
    fun anAddressIsRequestedThreeTimesThenTheLookupFails() {
        val phone = PhoneOnRouter(device = DEVICE)
        for (time in listOf(0, 1, 749, 750, 1_500, 2_249)) {
            phone.send(SILENT_HOST, time.milliseconds)
            assertTrue(phone.isLookingUp(SILENT_HOST, time.milliseconds))
        }
        assertEquals(3, phone.requests)
        assertFalse(phone.isLookingUp(SILENT_HOST, 2_250.milliseconds))
        // The next packet starts over.
        phone.send(SILENT_HOST, 2_250.milliseconds)
        assertTrue(phone.isLookingUp(SILENT_HOST, 2_250.milliseconds))
        assertFalse(phone.isKnown(SILENT_HOST, 10.seconds))
        assertEquals(6, phone.requests)
    }

    @Test
    fun anAnswerEndsTheRequests() {
        val phone = PhoneOnRouter(device = DEVICE)
        phone.send(DEVICE, Duration.ZERO)
        assertTrue(phone.isKnown(DEVICE, 10.seconds))
        phone.send(DEVICE, 11.seconds)
        assertTrue(phone.isKnown(DEVICE, 20.seconds))
        assertEquals(1, phone.requests)
    }

    /** 300 broadcasts at once: the first one leaves, and the last 128 find room. */
    @Test
    fun aFullBufferDropsTheOldestBroadcasts() {
        val router = flooded(HomeRouter.Rules())
        for ((position, isReached) in listOf(0 to true, 100 to false, 171 to false, 172 to true, 299 to true)) {
            assertEquals("$position", isReached, "host $position" in router.handedOn)
        }
        assertEquals(171, router.dropped)
    }

    /** The same, when the router keeps what it has: the first one leaves, and the next 128 find room. */
    @Test
    fun aFullBufferMayDropTheNewestBroadcasts() {
        val router = flooded(HomeRouter.Rules(dropsOldest = false))
        for ((position, isReached) in listOf(0 to true, 128 to true, 129 to false, 299 to false)) {
            assertEquals("$position", isReached, "host $position" in router.handedOn)
        }
        assertEquals(171, router.dropped)
    }

    /**
     * The TV's request waits 3 s behind 66 others. The connection that asked is gone by then, and the next
     * one gets through at once.
     */
    @Test
    fun aLateAnswerHelpsTheNextConnection() {
        val phone = PhoneOnRouter(device = DEVICE, HomeRouter.Rules(bufferSize = 512))
        repeat(66) { phone.send("host $it", Duration.ZERO) }
        phone.send(DEVICE, Duration.ZERO)
        assertFalse(phone.isKnown(DEVICE, 2_900.milliseconds))
        assertFalse(phone.isLookingUp(DEVICE, 2_900.milliseconds))
        assertTrue(phone.isKnown(DEVICE, 4.seconds))
    }

    private companion object {
        const val DEVICE = "192.168.1.64"
        const val SILENT_HOST = "192.168.1.200"

        fun flooded(rules: HomeRouter.Rules): HomeRouter {
            val router = HomeRouter(rules)
            repeat(300) { router.broadcast("host $it", Duration.ZERO) }
            router.advance(60.seconds)
            return router
        }
    }
}
