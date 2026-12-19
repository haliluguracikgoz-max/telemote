// Ported from ios/Packages/Discovery/Sources/Discovery/Engine/ScanSession+Announcements.swift.
package app.telemote.discovery

import app.telemote.core.TVProtocol

// The TVs that announce themselves, and those that are starting up (issue #28). Both are there, so they
// are asked again and again until they answer. Nobody can look up the hardware address of a TV that
// stopped receiving what is sent to everyone, but the moment it sends anything that tells it, a
// connection that is waiting for it gets through.

// region Listening

/**
 * Hears the announcements on the scanned network as long as the scan runs. Where the platform has no
 * multicast, or while the socket does not open, the scan goes on without them.
 */
internal suspend fun ScanSession.listenForAnnouncements() {
    if (dependencies.makeMulticastLock == null) return
    withChannelPerNetwork(dependencies.makeAnnouncementChannel) { channel, network ->
        channel.datagrams.collect { datagram ->
            SamsungAnnouncement.parse(datagram, network)?.let { ingest(it) }
        }
    }
}

/**
 * An announcement is a hint like any other, and it comes again every 2 s: a TV that is not listed yet is
 * asked each time, one attempt after the other ([ProbeLedger]). A device that invents TVs does not get
 * more addresses asked than [AnnouncedTvs] remembers.
 */
private fun ScanSession.ingest(announcement: SamsungAnnouncement) {
    announcedTvs.hear(announcement, time.markNow())
    if (!announcement.isGoodbye && isAnnouncedTvMissing(announcement.host)) {
        enqueueProbe(announcement.host, setOf(ProbeBrand.Samsung))
    }
    publish()
}

/** Whether a TV announced itself at [host] that is not listed yet. */
private fun ScanSession.isAnnouncedTvMissing(host: String): Boolean =
    host in announcedTvs.hosts && !registry.hasEntry(TVProtocol.SamsungTizen, host)

// endregion

// region Unreachable TVs

/**
 * The TVs that have announced themselves for `unreachableAfter`, but never answered: not even with a
 * refused connection.
 */
internal fun ScanSession.unreachableTvs(): List<UnreachableTV> {
    val silent = announcedTvs.present(configuration.unreachableAfter, time.markNow())
    return silent.filter { it.host !in answeringHosts && !isListed(it) }.map { tv ->
        UnreachableTV(
            id = HardwareId.uuid(tv.uuid),
            tvProtocol = TVProtocol.SamsungTizen,
            host = tv.host,
            knownDevice = knownDevices.firstOrNull { it.isAnnounced(tv.uuid, tv.host) },
        )
    }
}

/** Whether the scan found [tv], at this address or at an earlier one. */
private fun ScanSession.isListed(tv: AnnouncedTvs.Announcer): Boolean =
    registry.hasEntry(TVProtocol.SamsungTizen, tv.host) ||
        registry.devices.any { HardwareId.uuid(tv.uuid) in it.hardwareIds }

// endregion

// region Starting up

/** Asks the TVs that are starting up every `startupRetryInterval`. */
internal suspend fun ScanSession.askStartingTvs() {
    while (true) {
        pause(configuration.startupRetryInterval)
        for ((host, brands) in startingTvs) {
            enqueueProbe(host, brands)
        }
    }
}

/**
 * Takes in what became of the TVs that the scan misses at the host of [ticket]. Returns the brands of
 * those that refused the connection: such a TV is starting up (samsung.md §14.1).
 */
internal fun ScanSession.noteStartingTvs(ticket: ProbeTicket, report: BrandProber.Report): Set<ProbeBrand> {
    // A probe of the last network says nothing about this one.
    if (ticket.generation != ledger.generation) return emptySet()
    val refusing = report.refusedBrands intersect missingBrands(ticket.host)
    // The sweep reports the brands one by one, and only those that answered.
    val settled = if (ticket.isTargeted) ticket.brands else report.respondedBrands
    val starting = startingTvs[ticket.host].orEmpty() - settled + refusing
    if (starting.isEmpty()) startingTvs.remove(ticket.host) else startingTvs[ticket.host] = starting
    return refusing
}

/**
 * The brands of the TVs that should be at [host], but are not listed yet: the known ones, and one that
 * announced itself there.
 */
private fun ScanSession.missingBrands(host: String): Set<ProbeBrand> {
    val listed = registry.devices.map { it.id }
    val missing = knownDevices.filter { it.host == host && it.id !in listed }
    val brands = missing.mapNotNullTo(HashSet()) { ProbeBrand.from(it.tvProtocol) }
    if (isAnnouncedTvMissing(host)) brands += ProbeBrand.Samsung
    return brands
}

// endregion
