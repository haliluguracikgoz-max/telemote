// Ported from ios/Packages/Discovery/Sources/Discovery/Engine/ScanSession+Strategies.swift (the subnet
// sweep is in ScanSweep.kt).
package app.telemote.discovery

import app.telemote.core.Bytes
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

// region mDNS

/** Browses every service type from the moment the scan may reach the local network. */
internal suspend fun ScanSession.browseMdns() {
    awaitAccess()
    dependencies.mdns.browse(MdnsServiceType.ALL).collect { service -> ingest(service) }
}

// endregion

// region Sockets

/**
 * Holds the multicast lock from the moment the scan may reach the local network until it ends: without
 * it, the Wi-Fi chip drops what is sent to a group.
 */
internal suspend fun ScanSession.holdMulticastLock() {
    val lock = dependencies.makeMulticastLock?.invoke() ?: return
    awaitAccess()
    val isHeld = lock.acquire()
    try {
        awaitCancellation()
    } finally {
        if (isHeld) lock.release()
    }
}

/**
 * Runs [use] with a channel on the scanned network for as long as the scan lasts. Another network, and
 * the way back from a freeze, get a new channel: Android ties a socket to the network it was opened on.
 * What still waits in the old one is dropped. A channel that does not open, or fails, is replaced after
 * `interfaceCheckInterval`. Nothing is opened before the scan may reach the local network.
 */
internal suspend fun ScanSession.withChannelPerNetwork(
    open: (NetworkInterface) -> DatagramChannel,
    use: suspend (DatagramChannel, NetworkInterface) -> Unit,
) {
    awaitAccess()
    while (true) {
        val generation = socketGeneration
        val network = scannedInterface
        val channel = network?.let { openQuietly(it, open) }
        if (network != null && channel != null) {
            val isReplaced = { generation != socketGeneration }
            try {
                runUntil(isReplaced) { use(CurrentChannel(channel, isReplaced), network) }
            } finally {
                channel.close()
            }
        }
        pause(configuration.interfaceCheckInterval) { generation != socketGeneration }
    }
}

/** [channel] until it [isReplaced]: then its datagrams end. */
private class CurrentChannel(
    private val channel: DatagramChannel,
    private val isReplaced: () -> Boolean,
) : DatagramChannel by channel {
    override val datagrams: Flow<ReceivedDatagram> get() = channel.datagrams.takeWhile { !isReplaced() }
}

/** Null when [open] fails. */
internal fun openQuietly(network: NetworkInterface, open: (NetworkInterface) -> DatagramChannel): DatagramChannel? = try {
    open(network)
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    null
}

/** Runs [work] until it ends, or until [isOver] turns true: then it is cancelled. */
internal suspend fun ScanSession.runUntil(isOver: () -> Boolean, work: suspend () -> Unit) = coroutineScope {
    val working = launch { work() }
    val watching = launch {
        while (!isOver()) {
            delay(pauseStep)
        }
        working.cancel()
    }
    working.join()
    watching.cancel()
}

// endregion

// region SSDP

/** Receives answers and searches until the scan ends. */
internal suspend fun ScanSession.runSsdp() {
    withChannelPerNetwork({ dependencies.makeDatagramChannel() }) { channel, _ ->
        coroutineScope {
            val searching = launch { searchPeriodically(channel) }
            channel.datagrams.collect { datagram ->
                SsdpParser.advertisement(datagram.payload.toByteArray(), datagram.host)?.let { ingest(it) }
            }
            searching.cancel()
        }
    }
}

/**
 * Search rounds on `searchSchedule`, which starts over with every new channel. Each round searches by
 * multicast, where there is any, and by unicast (an access point may drop multicast).
 */
private suspend fun ScanSession.searchPeriodically(channel: DatagramChannel) {
    var round = 0
    while (true) {
        val started = time.markNow()
        val usesMulticast = dependencies.makeMulticastLock != null && searchMulticast(channel)
        if (isMulticastActive != usesMulticast) {
            isMulticastActive = usesMulticast
            publish()
        }
        searchUnicast(channel)
        round += 1
        val interval = if (usesMulticast) configuration.multicastSearchInterval else configuration.unicastSearchInterval
        val gap = ScanSchedule.gap(round, configuration.searchSchedule, interval)
        pause((started + gap) - time.markNow())
    }
}

/** Every search target twice (TVs skip searches now and then). False when sending fails: no route. */
private suspend fun searchMulticast(channel: DatagramChannel): Boolean {
    for (round in 0 until 2) {
        for (target in Ssdp.SearchTarget.ALL) {
            if (!sendQuietly(channel, Ssdp.multicastSearch(target), Ssdp.MULTICAST_ADDRESS)) return false
        }
        if (round == 0) delay(REPEAT_PAUSE)
    }
    return true
}

/**
 * Every search target to the known TVs and the hosts that answered anything, twice (TVs skip searches
 * now and then, samsung.md §2). The rest of the subnet is left to the sweep: a search for a host that may
 * not exist costs broadcasts as well (#28).
 */
private suspend fun ScanSession.searchUnicast(channel: DatagramChannel) {
    val hosts = (answeringHosts + knownHosts).sorted()
    if (hosts.isEmpty()) return
    sendUnicastSearches(channel, hosts)
    delay(REPEAT_PAUSE)
    sendUnicastSearches(channel, hosts)
}

/** Sends in bursts of `searchBurstSize` with a short pause between them. */
private suspend fun ScanSession.sendUnicastSearches(channel: DatagramChannel, hosts: List<String>) {
    val burstSize = configuration.searchBurstSize.coerceAtLeast(1)
    var sent = 0
    for (host in hosts) {
        for (target in Ssdp.SearchTarget.ALL) {
            currentCoroutineContext().ensureActive()
            val datagram = Ssdp.unicastSearch(target, host) ?: continue
            sendQuietly(channel, datagram, host)
            sent += 1
            if (sent % burstSize == 0) delay(BURST_PAUSE)
        }
    }
}

/** Sends one search; false when the network refused it. */
private suspend fun sendQuietly(channel: DatagramChannel, datagram: Bytes, host: String): Boolean = try {
    channel.send(datagram, host, Ssdp.PORT)
    true
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    false
}

// endregion

// region Network

/**
 * Reads the permission and the interfaces every `interfaceCheckInterval` and counts the running
 * time. Back from a freeze (Android froze the cached app), it searches and sweeps at once: sockets may
 * be gone, and TVs may have come or gone.
 */
internal suspend fun ScanSession.watchNetwork() {
    while (true) {
        delay(configuration.interfaceCheckInterval)
        if (runningTime.tick(time.markNow())) {
            startOver()
        }
        refreshAccess()
        refreshNetwork()
        publish()
    }
}

// endregion

/** The schedules of search rounds and sweeps. */
internal object ScanSchedule {
    /**
     * When the sweep may ask the next host, after a request that was due at [due] and went out at
     * [sentAt]. A late timer is made up for, but a longer delay never ends in a burst: two requests
     * are at least half an [interval] apart.
     */
    fun nextRequest(due: ComparableTimeMark, sentAt: ComparableTimeMark, interval: Duration): ComparableTimeMark =
        maxOf(due + interval, sentAt + interval / 2)

    /**
     * `gap` after the last sweep started, but never sooner after it ended than it took: sweeping
     * takes at most half the time.
     */
    fun nextSweepStart(started: ComparableTimeMark, ended: ComparableTimeMark, gap: Duration): ComparableTimeMark =
        maxOf(started + gap, ended + (ended - started))

    /**
     * The time from the start of round [round] - 1 to the start of round [round] (from 1): the gaps
     * between the start times of [schedule] (from round 0), then [interval].
     */
    fun gap(round: Int, schedule: List<Duration>, interval: Duration): Duration = when {
        round <= 0 -> Duration.ZERO
        round >= schedule.size -> maxOf(interval, MINIMUM_INTERVAL)
        else -> (schedule[round] - schedule[round - 1]).coerceAtLeast(Duration.ZERO)
    }

    private val MINIMUM_INTERVAL = 10.milliseconds
}

/** Between the two sends of each search. */
private val REPEAT_PAUSE = 150.milliseconds

/** Between bursts of unicast searches. */
private val BURST_PAUSE = 10.milliseconds
