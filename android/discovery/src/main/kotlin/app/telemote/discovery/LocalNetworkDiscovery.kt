// Ported from ios/Packages/Discovery/Sources/Discovery/Engine/DiscoveryService.swift.
package app.telemote.discovery

import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.transport.HttpClient
import app.telemote.transport.StreamConnecting
import app.telemote.transport.WebSocketConnecting
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * The [DiscoveryService] of the app: NSD (mDNS), SSDP searches over multicast and to the hosts that
 * are there, the announcements of Samsung TVs, and a sweep that asks every host of the subnet (spec §5).
 *
 * Each [discover] collection runs its own scan, confined to one coroutine at a time on
 * [Dependencies.dispatcher]: the first TVs typically arrive within 3 seconds. The timings are in
 * [Configuration] and in `android/discovery/README.md`.
 */
class LocalNetworkDiscovery(
    private val dependencies: Dependencies,
    private val configuration: Configuration = Configuration(),
) : DiscoveryService {
    override fun discover(knownDevices: List<TVDevice>): Flow<DiscoverySnapshot> = channelFlow {
        ScanSession(dependencies, configuration, knownDevices, channel).run()
    }.conflate().flowOn(dependencies.dispatcher.limitedParallelism(1))

    override suspend fun identify(host: String, allowsLoopback: Boolean, knownDevices: List<TVDevice>): IdentificationResult {
        val address = when (val parsed = ManualAddress.parse(host, allowsLoopback)) {
            is ManualAddressResult.Accepted -> parsed.address
            is ManualAddressResult.Refused -> return IdentificationResult.Refused(parsed.error)
        }
        return withContext(dependencies.dispatcher) {
            val prober = BrandProber(dependencies, configuration.ports)
            val report = prober.probe(address.host, ProbeBrand.EVERY_BRAND, configuration.targetedProbeTimeout)
            val registry = DeviceRegistry(knownDevices)
            val now = dependencies.wallClock()
            for (candidate in report.candidates) {
                registry.add(candidate.copy(source = DiscoverySource.ManualEntry), now)
            }
            val best = registry.results.minByOrNull(::preference)
            when {
                best != null -> IdentificationResult.Found(best)
                report.hostResponded -> IdentificationResult.UnrecognizedDevice
                else -> IdentificationResult.NoResponse
            }
        }
    }

    /** Timing and limits. The defaults suit a home network; tests shorten them. */
    data class Configuration(
        /**
         * The sweep asks one host per this time. A connection to an address that the phone does not
         * know yet costs broadcasts, and home routers hand those on slowly: 22 to 35 per second in one
         * home. What comes faster piles up there, and some of it gets lost (issue #28). Android sends
         * three for each silent address, so this makes 20 per second: a /24 takes 38 s, and its likely
         * addresses ([SweepPlan]) 10 s.
         */
        val sweepHostInterval: Duration = 150.milliseconds,
        /**
         * Per connection of the sweep. Android repeats its broadcast after 0.75 s on Wi-Fi, and once
         * more 0.75 s later, so the answer to any of the three still counts.
         */
        val sweepConnectTimeout: Duration = 2.seconds,
        /**
         * Per probe of a host that is there: known TVs, SSDP and mDNS hints, typed addresses, a port
         * that the sweep found open, and a second look at a host that answered but stayed silent on a
         * brand's port. A 2023 Samsung answered its info within 30 ms; references wait 1.5 to 5 s
         * (samsung.md §2).
         */
        val targetedProbeTimeout: Duration = 3.seconds,
        val descriptionTimeout: Duration = 2.seconds,
        /** Per mDNS resolution, and the pause before trying a failed one again. */
        val resolveTimeout: Duration = 2.seconds,
        /** The first sweep of a network starts this long after its first search round. */
        val sweepDelay: Duration = Duration.ZERO,
        /**
         * How long a scan searches actively ([DiscoverySnapshot.isSearching]). Only running time
         * counts: it starts once the scan may reach the local network, and it waits while Android
         * freezes the app.
         */
        val searchDuration: Duration = 5.minutes,
        /**
         * When the SSDP search rounds start, from the first: 0, 10, 30 and 60 s, then every
         * [multicastSearchInterval], or [unicastSearchInterval] where multicast does not work. The
         * schedule starts over on a new network and back from a freeze.
         */
        val searchSchedule: List<Duration> = listOf(Duration.ZERO, 10.seconds, 30.seconds, 60.seconds),
        val multicastSearchInterval: Duration = 20.seconds,
        val unicastSearchInterval: Duration = 45.seconds,
        /**
         * When the sweeps start, from the first (after [sweepDelay]): 0, 20, 45 and 90 s, then every
         * [resweepInterval], starting over like the searches. A sweep never starts sooner after the
         * last one ended than that one took, so sweeping takes at most half the time.
         */
        val sweepSchedule: List<Duration> = listOf(Duration.ZERO, 20.seconds, 45.seconds, 90.seconds),
        val resweepInterval: Duration = 90.seconds,
        /** How often the interfaces and the permission are read: a new network is searched within about this long. */
        val interfaceCheckInterval: Duration = 2.seconds,
        /**
         * A host and brand whose endpoint answered less than this long ago is not swept again. A probe
         * that got no answer holds nothing back.
         */
        val reprobeInterval: Duration = 15.seconds,
        /**
         * A TV that is starting up is asked again after this long: one that refused the connection at a
         * known TV's address, or where a TV announced itself. A 2023 Samsung refuses connections for
         * about 50 s after a restart (samsung.md §14.1).
         */
        val startupRetryInterval: Duration = 2_500.milliseconds,
        /** A TV that announces itself is listed as unreachable once it has answered nothing for this long. */
        val unreachableAfter: Duration = 6.seconds,
        /**
         * A TV that announced nothing for this long is gone. Samsung TVs announce themselves every 2 s,
         * and say themselves that it counts for 8 s.
         */
        val announcementLifetime: Duration = 8.seconds,
        /** Hosts that the sweep asks at once at most, each with one connection per brand. */
        val sweepConcurrency: Int = 16,
        /** Probes, description fetches and resolutions at once outside the sweep. */
        val maximumConcurrentJobs: Int = 16,
        /** Hosts swept at most: a /22 without the network, broadcast and own addresses. */
        val maximumSweepHosts: Int = 1_022,
        /** Hosts that get unicast searches because they answered something (known TVs always get them). */
        val maximumSearchHosts: Int = 254,
        /** Unicast M-SEARCH datagrams sent before a short pause, so a burst does not flood the network. */
        val searchBurstSize: Int = 64,
        /** The brand ports probes use (tests point them at mock TVs). */
        val ports: ProbePorts = ProbePorts.STANDARD,
    )

    /** What discovery needs from the platform. `LocalNetworkDiscovery.live` builds the real ones. */
    class Dependencies(
        val http: HttpClient,
        val webSockets: WebSocketConnecting,
        val streams: StreamConnecting,
        /** Opens the sweep's connections, up to 64 at once. */
        val sweepStreams: StreamConnecting = streams,
        val mdns: MdnsBrowsing,
        val interfaces: NetworkInterfaceProviding,
        /** Opens the SSDP socket; may throw an [java.io.IOException]. A scan opens one per network. */
        val makeDatagramChannel: () -> DatagramChannel,
        /**
         * Opens the socket that hears what Samsung TVs announce ([SamsungAnnouncement]) on the network of
         * an interface; may throw an [java.io.IOException]. A scan opens one per network.
         */
        val makeAnnouncementChannel: (NetworkInterface) -> DatagramChannel,
        /**
         * Makes the lock that a scan holds while it runs. Null where the platform has no multicast: SSDP
         * searches then go only to the hosts that are there, and nobody listens for announcements.
         */
        val makeMulticastLock: (() -> MulticastLockHolding)?,
        val permission: LocalNetworkPermission,
        /** Where scans and probes run. */
        val dispatcher: CoroutineDispatcher,
        /** Measures timeouts, schedules and the search window. Tests pass their virtual time. */
        val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
        /** Milliseconds since the Unix epoch, for [TVDevice.lastSeenEpochMillis]. */
        val wallClock: () -> Long = System::currentTimeMillis,
    )

    /** Factories for each platform: `live` on Android. */
    companion object {
        /**
         * When one address answers for several protocols: a supported one first, then the brand's own
         * protocol before Android TV.
         */
        private fun preference(result: DiscoveryResult): Int {
            val support = if (result.support == TVSupport.Supported) 0 else 10
            return when (result.device.tvProtocol) {
                TVProtocol.SamsungTizen, TVProtocol.LgWebOs, TVProtocol.RokuEcp -> support
                else -> support + 1
            }
        }
    }
}
