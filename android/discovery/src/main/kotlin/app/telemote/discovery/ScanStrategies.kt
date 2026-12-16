// Ported from ios/Packages/Discovery/Sources/Discovery/Engine/ScanSession+Strategies.swift.
package app.telemote.discovery

import app.telemote.core.Bytes
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

// region mDNS

/** Browses every service type from the moment the scan may reach the local network. */
internal suspend fun ScanSession.browseMdns() {
    awaitAccess()
    dependencies.mdns.browse(MdnsServiceType.ALL).collect { service -> ingest(service) }
}

// endregion

// region SSDP

/**
 * Opens the UDP channel and holds the multicast lock, then receives answers and searches until the
 * scan ends. Nothing is sent, and the lock is not taken, before the scan may reach the local network.
 */
internal suspend fun ScanSession.runSsdp() {
    awaitAccess()
    val channel = try {
        dependencies.makeDatagramChannel()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        return
    }
    val lock = dependencies.multicastLock
    var isLocked = false
    try {
        isLocked = lock?.acquire() == true
        coroutineScope {
            launch { receive(channel) }
            searchPeriodically(channel, usesMulticastAtFirst = lock != null)
        }
    } finally {
        channel.close()
        if (isLocked) lock?.release()
    }
}

private suspend fun ScanSession.receive(channel: DatagramChannel) {
    channel.datagrams.collect { datagram ->
        SsdpParser.advertisement(datagram.payload.toByteArray(), datagram.host)?.let { ingest(it) }
    }
}

/**
 * Search rounds on `searchSchedule`: multicast searches while sending to the SSDP group works, and
 * unicast searches to the known TVs and the subnet in every round (an access point may drop
 * multicast). A new network is searched at once, with multicast tried again; a requested round runs
 * at once. Either starts the schedule over.
 */
private suspend fun ScanSession.searchPeriodically(channel: DatagramChannel, usesMulticastAtFirst: Boolean) {
    var usesMulticast = usesMulticastAtFirst
    var searchedSubnet = subnetKey
    var round = 0
    while (true) {
        awaitAccess()
        if (searchedSubnet != subnetKey) {
            searchedSubnet = subnetKey
            usesMulticast = usesMulticastAtFirst
            round = 0
        }
        if (isSearchRoundRequested) {
            isSearchRoundRequested = false
            round = 0
        }
        val started = time.markNow()
        if (usesMulticast) {
            usesMulticast = searchMulticast(channel)
            if (isMulticastActive != usesMulticast) {
                isMulticastActive = usesMulticast
                publish()
            }
        }
        searchUnicast(channel)
        round += 1
        val gap = ScanSchedule.gap(round, configuration.searchSchedule, configuration.searchInterval)
        pause((started + gap) - time.markNow()) { isSearchRoundRequested }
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
 * Every search target to the known TVs and the nearest `maximumSearchHosts` hosts of the subnet,
 * twice (TVs skip searches now and then, samsung.md §2).
 */
private suspend fun ScanSession.searchUnicast(channel: DatagramChannel) {
    val nearest = subnetHosts.take(configuration.maximumSearchHosts.coerceAtLeast(0))
    val hosts = (knownHosts + nearest).distinct()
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

// region Subnet sweep

/**
 * Probes every host of the subnet once the searches had a head start there (`sweepDelay`), then on
 * `sweepSchedule`, and at once when a sweep is requested, which starts the schedule over, as does a
 * new network. A sweep never starts sooner after the last one ended than that one took (the probe
 * load stays calm on a large subnet).
 */
internal suspend fun ScanSession.sweepPeriodically() {
    var sweptSubnet: String? = null
    var round = 0
    while (true) {
        awaitAccess()
        val subnet = subnetKey
        if (subnet != sweptSubnet) {
            pause(configuration.sweepDelay) { isSweepRequested }
            if (subnet != subnetKey) continue
            sweptSubnet = subnet
            round = 0
        }
        if (isSweepRequested) {
            isSweepRequested = false
            round = 0
        }
        val started = time.markNow()
        sweep()
        round += 1
        val gap = ScanSchedule.gap(round, configuration.sweepSchedule, configuration.resweepInterval)
        val next = ScanSchedule.nextSweepStart(started, time.markNow(), gap)
        pause(next - time.markNow()) { isSweepRequested }
    }
}

/** Probes the due brands of every subnet host, `sweepConcurrency` hosts at once, nearest first. */
private suspend fun ScanSession.sweep() {
    forEachConcurrently(subnetHosts, configuration.sweepConcurrency) { host ->
        val ticket = ledger.sweepTicket(host, now = time.markNow()) ?: return@forEachConcurrently
        val report = prober.probe(host, ticket.brands, configuration.probeTimeout)
        finishSweepProbe(ticket, report)
    }
}

/**
 * Records a sweep probe. A host that answered on one brand's port, but neither turned out to be a TV
 * nor answered on another brand's port, gets a second, longer look at the silent ones: a TV can be
 * slow to answer (samsung.md §2). Silent hosts wait for the next sweep.
 */
private fun ScanSession.finishSweepProbe(ticket: ProbeTicket, report: BrandProber.Report) {
    finish(ticket, report)
    val silent = ticket.brands - report.respondedBrands
    if (report.hostResponded && report.candidates.isEmpty() && silent.isNotEmpty()) {
        enqueueProbe(ticket.host, silent)
    }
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
            isSearchRoundRequested = true
            isSweepRequested = true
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
