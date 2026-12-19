// Ported from ios/Packages/Discovery/Sources/Discovery/Engine/ScanSession.swift and
// ScanSession+Findings.swift.
package app.telemote.discovery

import app.telemote.core.TVDevice
import app.telemote.discovery.DiscoverySnapshot.Access
import app.telemote.discovery.DiscoverySnapshot.NetworkStatus
import java.net.URI
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore

/** Work a scan does off the strategy loops, at most `maximumConcurrentJobs` at once. */
internal sealed interface ScanJob {
    /** A targeted probe that the probe ledger let through. */
    data class Probe(val ticket: ProbeTicket) : ScanJob

    data class Describe(val location: URI, val host: String) : ScanJob

    /** Android's NSD reports a service's TXT record only with its resolution. */
    data class Resolve(val service: MdnsService) : ScanJob
}

/**
 * One running scan. It owns the merged results and every strategy's state, and lives as long as the
 * [DiscoveryService.discover] collection. Not thread-safe: [LocalNetworkDiscovery] runs it on one
 * coroutine at a time (its own `limitedParallelism(1)` view of the dispatcher), so its state changes
 * only between suspension points, like the actor on iOS.
 */
internal class ScanSession(
    val dependencies: LocalNetworkDiscovery.Dependencies,
    val configuration: LocalNetworkDiscovery.Configuration,
    val knownDevices: List<TVDevice>,
    private val output: SendChannel<DiscoverySnapshot>,
) {
    val prober = BrandProber(dependencies, configuration.ports)
    val time: TimeSource.WithComparableMarks = dependencies.timeSource
    val registry = DeviceRegistry(knownDevices)
    val ledger = ProbeLedger(configuration.reprobeInterval)
    private val jobs = Channel<ScanJob>(Channel.UNLIMITED)

    /** A gap between two interface checks longer than this is a freeze. */
    private val longestGap = configuration.interfaceCheckInterval + SUSPENSION_ALLOWANCE
    var runningTime = RunningTime(time.markNow(), longestGap)
        private set
    var access = Access.Undetermined
        private set
    var network = NetworkStatus.Unknown
        private set
    var isMulticastActive = false

    /** The interface whose network is scanned; null while there is none. */
    var scannedInterface: NetworkInterface? = null
        private set

    /** The hosts of the scanned subnet, in the order of [SweepPlan.likelyFirst]. */
    var sweepHosts: List<String> = emptyList()
        private set

    /** The hosts that answered anything on this network. */
    val answeringHosts = HashSet<String>()

    /** The TVs that announce themselves on this network. */
    var announcedTvs = AnnouncedTvs(configuration.announcementLifetime)
        private set

    /** Which brands' TVs are starting up on this network, per host: they refuse connections. */
    val startingTvs = HashMap<String, Set<ProbeBrand>>()

    /** Changes when the scan needs new sockets: on another network, and back from a freeze. */
    var socketGeneration = 0
        private set

    /** Set to sweep now instead of after the current sweep or pause. */
    var isSweepRequested = false

    private val describedLocations = HashSet<URI>()
    private val resolvedServices = HashSet<String>()
    private var lastSnapshot: DiscoverySnapshot? = null

    /** The step of every wait: how soon a wait notices a new network, a request or the permission. */
    val pauseStep: Duration = minOf(configuration.interfaceCheckInterval, 500.milliseconds).coerceAtLeast(1.milliseconds)

    /** Runs every strategy until the collection is cancelled. */
    suspend fun run() {
        try {
            coroutineScope {
                refreshAccess()
                refreshNetwork()
                publish()
                probeKnownDevices()
                launch { holdMulticastLock() }
                launch { processJobs() }
                launch { browseMdns() }
                launch { runSsdp() }
                launch { listenForAnnouncements() }
                launch { askStartingTvs() }
                launch { sweepPeriodically() }
                launch { watchNetwork() }
            }
        } finally {
            jobs.close()
        }
    }

    // region Snapshots

    /**
     * True during the first `searchDuration` of running time. The window starts once the scan may
     * reach the local network: while the permission is missing, the search has not started.
     */
    val isSearching: Boolean
        get() = access != Access.Granted || runningTime.elapsed(time.markNow()) < configuration.searchDuration

    /** Sends a snapshot when anything changed. */
    fun publish() {
        val snapshot = DiscoverySnapshot(
            results = registry.results,
            unreachableTVs = unreachableTvs(),
            access = access,
            network = network,
            isMulticastActive = isMulticastActive,
            isSearching = isSearching,
        )
        if (snapshot == lastSnapshot) return
        lastSnapshot = snapshot
        output.trySend(snapshot)
    }

    // endregion

    // region Access

    /**
     * Reads the local network permission. Nothing goes to the local network while it is missing; once
     * it is granted, the known TVs are probed, the strategies start and the search window begins.
     */
    fun refreshAccess() {
        val next = if (dependencies.permission.isGranted()) Access.Granted else Access.PermissionNeeded
        if (next == access) return
        val previous = access
        access = next
        if (next == Access.Granted && previous == Access.PermissionNeeded) {
            runningTime = RunningTime(time.markNow(), longestGap)
            probeKnownDevices()
        }
    }

    /** Returns once the scan may reach the local network. */
    suspend fun awaitAccess() {
        while (access != Access.Granted) {
            delay(pauseStep)
        }
    }

    // endregion

    // region Jobs

    /** Queues a targeted probe of the brands of [brands] that the ledger lets through on [host]. */
    fun enqueueProbe(host: String, brands: Set<ProbeBrand>) {
        val ticket = ledger.targetedTicket(host, brands, time.markNow()) ?: return
        jobs.trySend(ScanJob.Probe(ticket))
    }

    fun enqueueDescription(location: URI, host: String) {
        if (describedLocations.size >= MAXIMUM_REMEMBERED || !describedLocations.add(location)) return
        jobs.trySend(ScanJob.Describe(location, host))
    }

    fun enqueueResolution(service: MdnsService) {
        if (resolvedServices.size >= MAXIMUM_REMEMBERED || !resolvedServices.add(resolutionKey(service))) return
        jobs.trySend(ScanJob.Resolve(service))
    }

    /**
     * Records a finished probe in the ledger and merges what it found. The refusal of a TV that is
     * starting up is no answer: the TV is asked again soon.
     */
    fun finish(ticket: ProbeTicket, report: BrandProber.Report) {
        val starting = noteStartingTvs(ticket, report)
        ledger.finish(ticket, report.respondedBrands - starting, time.markNow())
        ingest(report, ticket.host)
    }

    private suspend fun processJobs() = coroutineScope {
        val slots = Semaphore(configuration.maximumConcurrentJobs.coerceAtLeast(1))
        for (job in jobs) {
            slots.acquire()
            launch {
                try {
                    perform(job)
                } finally {
                    slots.release()
                }
            }
        }
    }

    private suspend fun perform(job: ScanJob) {
        when (job) {
            is ScanJob.Probe -> {
                val report = prober.probe(job.ticket.host, job.ticket.brands, configuration.targetedProbeTimeout)
                finish(job.ticket, report)
            }
            is ScanJob.Describe -> ingest(prober.description(job.location, configuration.descriptionTimeout), job.host)
            is ScanJob.Resolve -> resolve(job.service)?.let { resolution ->
                val service = job.service.copy(txt = TxtRecord.merged(resolution.txt, job.service.txt))
                val clue = MdnsClassifier.clue(service) ?: return@let
                val infoHost = (clue as? MdnsClue.Samsung)?.infoHost
                ingest(clue, listOfNotNull(infoHost) + resolution.addresses)
            }
        }
        publish()
    }

    /**
     * Resolves [service], twice more after a pause when it does not resolve: a TV that just appeared
     * can be slow to answer. A service that never resolves is forgotten, so NSD reporting it again
     * tries again.
     */
    private suspend fun resolve(service: MdnsService): MdnsResolution? {
        for (attempt in 0 until RESOLUTION_ATTEMPTS) {
            if (attempt > 0) pause(configuration.resolveTimeout)
            val resolution = dependencies.mdns.resolve(service, configuration.resolveTimeout)
            if (resolution != null && resolution.addresses.isNotEmpty()) return resolution
        }
        resolvedServices.remove(resolutionKey(service))
        return null
    }

    // endregion

    // region Findings

    private fun ingest(report: BrandProber.Report, host: String) {
        if (report.hostResponded) noteAnswer(host)
        val now = dependencies.wallClock()
        for (candidate in report.candidates) {
            registry.add(candidate, now)
        }
        publish()
    }

    fun ingest(advertisement: SsdpAdvertisement) {
        val host = advertisement.host
        noteAnswer(host)
        val ids = advertisement.deviceUuid?.let { setOf(HardwareId.uuid(it)) }.orEmpty()
        registry.addHint(HostHint(name = RankedName.of(advertisement.lgDeviceName, RankedName.Rank.Announced), hardwareIds = ids), host)
        when (advertisement.target.lowercase()) {
            Ssdp.SearchTarget.ROKU_ECP.rawValue.lowercase() -> {
                registry.add(CandidateFactory.roku(advertisement), dependencies.wallClock())
                enqueueProbe(host, setOf(ProbeBrand.Roku))
            }
            Ssdp.SearchTarget.LG_SECOND_SCREEN.rawValue.lowercase() -> {
                registry.add(CandidateFactory.lg(advertisement), dependencies.wallClock())
                enqueueDescription(advertisement.location, host)
                enqueueProbe(host, setOf(ProbeBrand.Lg))
            }
            Ssdp.SearchTarget.SAMSUNG_REMOTE_CONTROL.rawValue.lowercase() -> enqueueProbe(host, setOf(ProbeBrand.Samsung))
            else -> enqueueDescription(advertisement.location, host)
        }
        publish()
    }

    fun ingest(description: DeviceDescription?, host: String) {
        if (description == null) return
        noteAnswer(host)
        val hint = HostHint(
            name = RankedName.of(description.friendlyName, RankedName.Rank.Announced),
            manufacturer = description.manufacturer,
            model = description.modelName,
            hardwareIds = HardwareId.uuidValue(description.udn)?.let { setOf(HardwareId.uuid(it)) }.orEmpty(),
        )
        registry.addHint(hint, host)
        val brands = if (description.isRokuEcp) setOf(ProbeBrand.Roku) else ProbeBrand.brands(description.manufacturer)
        enqueueProbe(host, brands)
        publish()
    }

    /**
     * A service NSD found. Its TXT record comes with the resolution on Android, so it is resolved
     * first, unless it already says where its info is (Samsung's `se` URL).
     */
    fun ingest(service: MdnsService) {
        val clue = MdnsClassifier.clue(service)
        val infoHost = (clue as? MdnsClue.Samsung)?.infoHost
        if (clue != null && infoHost != null) {
            ingest(clue, listOf(infoHost))
        } else {
            enqueueResolution(service)
        }
    }

    /** [host] exists: from now on it gets unicast searches. */
    private fun noteAnswer(host: String) {
        if (answeringHosts.size < configuration.maximumSearchHosts) answeringHosts.add(host)
    }

    private fun ingest(clue: MdnsClue, addresses: List<String>) {
        val host = addresses.firstOrNull { IPv4Host.parse(it)?.isLocalNetwork == true } ?: return
        when (clue) {
            is MdnsClue.AndroidTv -> {
                val candidate = CandidateFactory.androidTv(host, clue.name, clue.bluetoothMac, DiscoverySource.Mdns)
                registry.add(candidate, dependencies.wallClock())
            }
            is MdnsClue.Samsung -> {
                val ids = clue.deviceUuid?.let { setOf(HardwareId.uuid(it)) }.orEmpty()
                registry.addHint(HostHint(hardwareIds = ids), host)
                enqueueProbe(host, setOf(ProbeBrand.Samsung))
            }
            is MdnsClue.Receiver -> {
                registry.addHint(clue.hint, host)
                enqueueProbe(host, clue.brands)
            }
        }
        publish()
    }

    // endregion

    // region Known devices and the network

    /** Probes each known TV's brand at its last address right away (again after a network change). */
    fun probeKnownDevices() {
        if (access != Access.Granted) return
        for (device in knownDevices) {
            val brand = ProbeBrand.from(device.tvProtocol) ?: continue
            if (IPv4Host.parse(device.host)?.isLocalNetwork != true) continue
            enqueueProbe(device.host, setOf(brand))
        }
    }

    /** Known TVs' addresses, for unicast searches. */
    val knownHosts: List<String>
        get() = knownDevices.map { it.host }.filter { IPv4Host.parse(it)?.isLocalNetwork == true }

    /**
     * Reads the interfaces: whether there is a local network, and the subnet to search and sweep.
     * Another network starts with nothing known, so every host and known TV there is probed again.
     */
    fun refreshNetwork() {
        val preferred = SubnetPlanner.preferredInterface(dependencies.interfaces.currentInterfaces())
        network = if (preferred == null) NetworkStatus.Unavailable else NetworkStatus.Available
        if (preferred == scannedInterface) return
        scannedInterface = preferred
        isMulticastActive = false
        answeringHosts.clear()
        announcedTvs = AnnouncedTvs(configuration.announcementLifetime)
        startingTvs.clear()
        ledger.forget()
        socketGeneration += 1
        if (preferred == null) {
            sweepHosts = emptyList()
        } else {
            val nearest = SubnetPlanner.sweepHosts(preferred, configuration.maximumSweepHosts)
            sweepHosts = SweepPlan.likelyFirst(nearest, preferred.address)
            probeKnownDevices()
        }
    }

    /** Searches and sweeps again at once, with new sockets. Every TV gets its time to answer again. */
    fun startOver() {
        isSweepRequested = true
        socketGeneration += 1
        announcedTvs.startOver(time.markNow())
    }

    /**
     * Waits for [duration], or less when the scanned network changes or [isWoken] turns true. A
     * cancelled collection ends it at once.
     */
    suspend fun pause(duration: Duration, isWoken: () -> Boolean = { false }) {
        val network = scannedInterface
        val deadline = time.markNow() + duration
        while (network == scannedInterface && !isWoken()) {
            val remaining = deadline - time.markNow()
            if (remaining <= Duration.ZERO) return
            delay(minOf(pauseStep, remaining))
        }
    }

    // endregion

    private companion object {
        /** A gap between two interface checks longer than their interval plus this is a freeze. */
        val SUSPENSION_ALLOWANCE = 3.seconds

        /** Description locations and resolved services one scan remembers at most. */
        const val MAXIMUM_REMEMBERED = 256

        const val RESOLUTION_ATTEMPTS = 3

        fun resolutionKey(service: MdnsService): String = MdnsClassifier.normalizedType(service.type) + "|" + service.name
    }
}
