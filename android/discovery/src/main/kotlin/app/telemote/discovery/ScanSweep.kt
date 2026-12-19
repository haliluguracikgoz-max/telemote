// Ported from the subnet sweep in ios/Packages/Discovery/Sources/Discovery/Engine/ScanSession+Strategies.swift.
package app.telemote.discovery

import kotlin.random.Random
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore

/**
 * Sweeps the subnet at once (after `sweepDelay`), then on `sweepSchedule`. A requested sweep and a new
 * network cut the running one short and start the schedule over. Sweeps run whatever was found already:
 * some TVs answer nothing but a request to their own address (samsung.md §14.1, #28). A sweep never
 * starts sooner after the last one ended than that one took (the probe load stays calm on a large
 * subnet).
 */
internal suspend fun ScanSession.sweepPeriodically() {
    var sweptNetwork: NetworkInterface? = null
    var round = 0
    while (true) {
        awaitAccess()
        val network = scannedInterface
        if (network != sweptNetwork) {
            pause(configuration.sweepDelay) { isSweepRequested }
            if (network != scannedInterface) continue
            sweptNetwork = network
            round = 0
        }
        if (isSweepRequested) {
            isSweepRequested = false
            round = 0
        }
        val started = time.markNow()
        val hosts = SweepPlan.turns(sweepHosts, isFirstSweep = round == 0, random = Random.Default)
        runUntil({ isSweepRequested || network != scannedInterface }) { askHosts(hosts) }
        if (network != scannedInterface) continue
        round += 1
        val gap = ScanSchedule.gap(round, configuration.sweepSchedule, configuration.resweepInterval)
        val next = ScanSchedule.nextSweepStart(started, time.markNow(), gap)
        pause(next - time.markNow()) { isSweepRequested }
    }
}

/**
 * Asks [hosts] in their order, one every `sweepHostInterval`, and `sweepConcurrency` of them at once at
 * most. Hosts where no brand is due take no time.
 */
private suspend fun ScanSession.askHosts(hosts: List<String>) = coroutineScope {
    val slots = Semaphore(configuration.sweepConcurrency.coerceAtLeast(1))
    var next = time.markNow()
    for (host in hosts) {
        val ticket = ledger.sweepTicket(host, now = time.markNow()) ?: continue
        slots.acquire()
        delay(next - time.markNow())
        next = ScanSchedule.nextRequest(due = next, sentAt = time.markNow(), interval = configuration.sweepHostInterval)
        launch {
            try {
                look(ticket)
            } finally {
                slots.release()
            }
        }
    }
}

/**
 * Asks a host for every due brand at once: Android looks the host's address up once, however many
 * connections wait for the answer. Each brand's answer counts as soon as it is there, so a TV is listed
 * while its other ports are still silent.
 *
 * A host that answered on one brand's port, but neither turned out to be a TV nor answered on another
 * brand's port, gets a second, longer look at the silent ones: a TV can be slow to answer (samsung.md
 * §2). Silent hosts wait for the next sweep.
 */
private suspend fun ScanSession.look(ticket: ProbeTicket) {
    val connectTimeout = configuration.sweepConnectTimeout
    val answers = coroutineScope {
        ticket.brands.map { brand ->
            async {
                prober.look(brand, ticket.host, connectTimeout, configuration.targetedProbeTimeout).also { answer ->
                    if (answer.hostResponded) finish(ticket, answer)
                }
            }
        }.awaitAll()
    }
    val report = answers.fold(BrandProber.Report(), BrandProber.Report::plus)
    val silent = ticket.brands - report.respondedBrands
    if (report.hostResponded && report.candidates.isEmpty() && silent.isNotEmpty()) {
        enqueueProbe(ticket.host, silent)
    }
}
