// Ported from the scan fakes in ios/Packages/Discovery/Tests/DiscoveryTests/DiscoveryTests.swift and
// FreshInstallTests.swift (ScriptedBonjourBrowser, TestFlag, TestCounter).
package app.telemote.discovery

import app.telemote.core.Bytes
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.AbstractLongTimeSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope

/** Short timings for tests: one search round and one sweep, then nothing for a minute. */
object TestConfiguration {
    val FAST = LocalNetworkDiscovery.Configuration(
        sweepHostInterval = 5.milliseconds,
        sweepConnectTimeout = 150.milliseconds,
        targetedProbeTimeout = 500.milliseconds,
        descriptionTimeout = 500.milliseconds,
        resolveTimeout = 500.milliseconds,
        sweepDelay = 50.milliseconds,
        resweepInterval = 60.seconds,
        multicastSearchInterval = 60.seconds,
        unicastSearchInterval = 60.seconds,
        interfaceCheckInterval = 100.milliseconds,
        searchDuration = 200.milliseconds,
        searchSchedule = listOf(Duration.ZERO),
        sweepSchedule = listOf(Duration.ZERO),
        searchBurstSize = 1024,
        // Nothing is asked again because of it, and no TV is forgotten, unless a test says otherwise.
        startupRetryInterval = 60.seconds,
        announcementLifetime = 60.seconds,
        unreachableAfter = 200.milliseconds,
    )
}

/** An NSD browser that reports fixed services and resolves them by instance name. */
class FakeMdnsBrowser(
    private val services: List<MdnsService> = emptyList(),
    private val resolutions: Map<String, MdnsResolution> = emptyMap(),
) : MdnsBrowsing {
    override fun browse(serviceTypes: List<String>): Flow<MdnsService> = services.asFlow()

    override suspend fun resolve(service: MdnsService, timeout: Duration): MdnsResolution? = resolutions[service.name]
}

/**
 * An NSD browser whose services the test reports while the scan runs. A service resolves to its
 * [answers] entry, after [failedResolutions] failed resolutions.
 */
class ScriptedMdnsBrowser(
    private val answers: Map<String, MdnsResolution> = emptyMap(),
    private val failedResolutions: Int = 0,
) : MdnsBrowsing {
    private val reports = MutableSharedFlow<MdnsService>(extraBufferCapacity = 64)
    private val browses = AtomicInteger(0)
    private val resolutionCount = AtomicInteger(0)

    /** True while a scan browses. */
    val isBrowsing: Boolean get() = browses.get() > 0

    /** Resolutions so far. */
    val resolutions: Int get() = resolutionCount.get()

    override fun browse(serviceTypes: List<String>): Flow<MdnsService> = flow {
        browses.incrementAndGet()
        try {
            emitAll(reports)
        } finally {
            browses.decrementAndGet()
        }
    }

    /** Sends [service] to every browse. */
    fun report(service: MdnsService) {
        reports.tryEmit(service)
    }

    override suspend fun resolve(service: MdnsService, timeout: Duration): MdnsResolution? {
        if (resolutionCount.incrementAndGet() <= failedResolutions) return null
        return answers[service.name]
    }
}

/** A datagram discovery sent. */
data class SentDatagram(val payload: Bytes, val host: String, val port: Int) {
    val text: String get() = payload.decodeUtf8()
}

/** A UDP channel that records what discovery sends and lets a responder play the devices. */
class FakeDatagramChannel(
    private val failsMulticast: Boolean = false,
    private val responder: (SentDatagram) -> List<ReceivedDatagram> = { emptyList() },
) : DatagramChannel {
    private val inbox = Channel<ReceivedDatagram>(Channel.UNLIMITED)
    private val log = ArrayList<SentDatagram>()
    private val closed = AtomicBoolean(false)

    override val datagrams: Flow<ReceivedDatagram> = inbox.receiveAsFlow()

    val sent: List<SentDatagram> get() = synchronized(log) { log.toList() }

    val isClosed: Boolean get() = closed.get()

    override suspend fun send(payload: Bytes, host: String, port: Int) {
        if (failsMulticast && host == Ssdp.MULTICAST_ADDRESS) throw IOException("no route to the multicast group")
        val datagram = SentDatagram(payload, host, port)
        synchronized(log) { log += datagram }
        for (reply in responder(datagram)) {
            inbox.trySend(reply)
        }
    }

    /** A datagram from a device that nobody asked (an announcement). */
    fun deliver(datagram: ReceivedDatagram) {
        inbox.trySend(datagram)
    }

    override fun close() {
        closed.set(true)
        inbox.close()
    }
}

/** Interfaces that the test can change while a scan runs. */
class TestInterfaces(interfaces: List<NetworkInterface> = listOf(HOME_WIFI)) : NetworkInterfaceProviding {
    private val current = AtomicReference(interfaces)

    fun set(interfaces: List<NetworkInterface>) {
        current.set(interfaces)
    }

    override fun currentInterfaces(): List<NetworkInterface> = current.get()

    companion object {
        val HOME_WIFI = NetworkInterface(name = "wlan0", address = "192.168.1.10", netmask = "255.255.255.0")

        /** The hosts that a sweep of [small] asks. */
        const val HOSTS_OF_A_SMALL_NETWORK = 29

        /** A /27, 192.168.1.1 to 192.168.1.30, for tests that need no more. */
        fun small() = TestInterfaces(listOf(HOME_WIFI.copy(netmask = "255.255.255.224")))
    }
}

/** A multicast lock that records whether it is held. */
class FakeMulticastLock(private val isAvailable: Boolean = true) : MulticastLockHolding {
    private val held = AtomicBoolean(false)
    private val acquisitions = AtomicInteger(0)

    val isHeld: Boolean get() = held.get()

    val timesAcquired: Int get() = acquisitions.get()

    override fun acquire(): Boolean {
        if (!isAvailable) return false
        acquisitions.incrementAndGet()
        held.set(true)
        return true
    }

    override fun release() {
        held.set(false)
    }
}

/** A switch a test flips while a scan runs: the permission granted, a TV waking up. */
class TestFlag(initial: Boolean = false) : LocalNetworkPermission {
    private val state = AtomicBoolean(initial)

    val isSet: Boolean get() = state.get()

    fun set() {
        state.set(true)
    }

    override fun isGranted(): Boolean = isSet
}

/**
 * The test's virtual time, which a test can move on by itself: while Android freezes the app, the clock
 * runs, but no coroutine does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FreezableTimeSource(private val scheduler: TestCoroutineScheduler) : AbstractLongTimeSource(DurationUnit.NANOSECONDS) {
    private var frozen = Duration.ZERO

    fun freeze(duration: Duration) {
        frozen += duration
    }

    override fun read(): Long = (scheduler.currentTime.milliseconds + frozen).inWholeNanoseconds
}

/** Counts calls from any coroutine. */
class TestCounter {
    private val count = AtomicInteger(0)

    /** The number of this call, from 1. */
    fun next(): Int = count.incrementAndGet()
}

/** Collects the snapshots of a scan in the background, so a test can wait for several states. */
class SnapshotRecorder(scope: CoroutineScope, private val timeSource: TimeSource, snapshots: Flow<DiscoverySnapshot>) {
    private val latest = AtomicReference<DiscoverySnapshot?>(null)
    private val count = AtomicInteger(0)
    private val job = scope.launch {
        snapshots.collect { snapshot ->
            latest.set(snapshot)
            count.incrementAndGet()
        }
    }

    val snapshotCount: Int get() = count.get()

    /** The first recorded state that satisfies [predicate], or null after [timeout]. */
    suspend fun wait(timeout: Duration = 10.seconds, predicate: (DiscoverySnapshot) -> Boolean): DiscoverySnapshot? {
        val deadline = timeSource.markNow() + timeout
        while (true) {
            latest.get()?.let { if (predicate(it)) return it }
            if (deadline.hasPassedNow()) return null
            delay(POLL_INTERVAL)
        }
    }

    fun stop() {
        job.cancel()
    }
}

/** Records [snapshots] in the test's background scope, on its virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.record(snapshots: Flow<DiscoverySnapshot>): SnapshotRecorder =
    SnapshotRecorder(backgroundScope, testScheduler.timeSource, snapshots)

/** Polls [condition] until it holds; false after [timeout] on [timeSource]. */
suspend fun eventually(timeSource: TimeSource, timeout: Duration = 10.seconds, condition: () -> Boolean): Boolean {
    val deadline = timeSource.markNow() + timeout
    while (!deadline.hasPassedNow()) {
        if (condition()) return true
        delay(POLL_INTERVAL)
    }
    return condition()
}

/** [eventually] on the test's virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
suspend fun TestScope.eventually(timeout: Duration = 10.seconds, condition: () -> Boolean): Boolean =
    eventually(testScheduler.timeSource, timeout, condition)

private val POLL_INTERVAL = 20.milliseconds
