package app.telemote.features.onboarding.discovery

import app.telemote.core.TVDevice
import app.telemote.discovery.DiscoveryResult
import app.telemote.discovery.DiscoveryService
import app.telemote.discovery.DiscoverySnapshot
import app.telemote.discovery.IdentificationResult
import app.telemote.discovery.TVSupport
import app.telemote.discovery.UnreachableTV
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * `:discovery` as the onboarding and discovery screens see it: [DiscoveryService] scans become
 * [DiscoveryUpdate]s, and a typed address is identified with [DiscoveryService.identify].
 *
 * ```
 * val discovery = LiveTVDiscovery(discoveryService) { savedTVs() }
 * val dependencies = DiscoveryDependencies(discovery, supportedProtocols = protocols)
 * ```
 *
 * @param knownDevices the saved TVs. Found again, they keep their id, name, room and capabilities,
 *   so the list shows the user's own names for them.
 */
class LiveTVDiscovery(
    private val service: DiscoveryService,
    private val knownDevices: suspend () -> List<TVDevice> = { emptyList() },
) : TVDiscovering {
    override fun scan(): Flow<DiscoveryUpdate> = flow {
        val translator = DiscoverySnapshotTranslator()
        service.discover(knownDevices()).collect { snapshot ->
            for (update in translator.updates(snapshot)) {
                emit(update)
            }
        }
    }

    override suspend fun probe(host: String): ProbeResult {
        // `host` already passed ManualHostParser, which applies the loopback rule of the build.
        val result = service.identify(host, allowsLoopback = true, knownDevices = knownDevices())
        return probeResult(result)
    }

    internal companion object {
        /**
         * A TV that needs a setting changed (Roku's "Control by mobile apps") is offered like any
         * other: connecting to it explains the setting.
         */
        fun probeResult(result: IdentificationResult): ProbeResult = when (result) {
            is IdentificationResult.Found ->
                if (DiscoverySnapshotTranslator.isNeverControllable(result.result)) {
                    ProbeResult.Unsupported(result.result.device)
                } else {
                    ProbeResult.Found(result.result.device)
                }
            IdentificationResult.UnrecognizedDevice,
            IdentificationResult.NoResponse,
            // The parser refuses the same addresses first, so this does not happen in practice.
            is IdentificationResult.Refused,
            -> ProbeResult.NotFound
        }
    }
}

/** Turns discovery snapshots into list updates, sending only what changed since the last one. */
internal class DiscoverySnapshotTranslator {
    private var lastAccess: LocalNetworkAccess? = null
    private var lastNetworkAvailability: Boolean? = null
    private var lastDevices: List<TVDevice>? = null
    private var lastUnsupported: List<TVDevice>? = null
    private var lastUnresponsive: List<UnresponsiveTV> = emptyList()
    private var hasReportedSearchFinished = false

    fun updates(snapshot: DiscoverySnapshot): List<DiscoveryUpdate> = buildList {
        val access = localNetworkAccess(snapshot.access)
        if (access != lastAccess) {
            lastAccess = access
            add(DiscoveryUpdate.Access(access))
        }
        val isAvailable = isAvailable(snapshot.network)
        if (isAvailable != null && isAvailable != lastNetworkAvailability) {
            lastNetworkAvailability = isAvailable
            add(DiscoveryUpdate.Network(isAvailable))
        }
        val devices = snapshot.results.filterNot(::isNeverControllable).map { it.device }
        if (devices != lastDevices) {
            lastDevices = devices
            add(DiscoveryUpdate.Devices(devices))
        }
        val unsupported = snapshot.results.filter(::isNeverControllable).map { it.device }
        if (unsupported != lastUnsupported) {
            lastUnsupported = unsupported
            add(DiscoveryUpdate.Unsupported(unsupported))
        }
        // After the lists above: a TV that answered is listed before it goes missing here.
        val unresponsive = snapshot.unreachableTVs.map(::unresponsiveTV)
        if (unresponsive != lastUnresponsive) {
            lastUnresponsive = unresponsive
            add(DiscoveryUpdate.Unresponsive(unresponsive))
        }
        // Only the first search counts: later background sweeps must not bring the spinner back.
        if (!snapshot.isSearching && !hasReportedSearchFinished) {
            hasReportedSearchFinished = true
            add(DiscoveryUpdate.SearchFinished)
        }
    }

    companion object {
        /** True for a TV that answered but that the app cannot control, whatever its protocol. */
        fun isNeverControllable(result: DiscoveryResult): Boolean = when (result.support) {
            is TVSupport.Unsupported -> true
            TVSupport.Supported, is TVSupport.NeedsSettingChange -> false
        }

        /**
         * Android 17 and later without the `ACCESS_LOCAL_NETWORK` permission: not asked yet, or
         * refused. Either way the list shows the recovery screen, which can ask again.
         */
        fun localNetworkAccess(access: DiscoverySnapshot.Access): LocalNetworkAccess = when (access) {
            DiscoverySnapshot.Access.Undetermined -> LocalNetworkAccess.Undetermined
            DiscoverySnapshot.Access.Granted -> LocalNetworkAccess.Granted
            DiscoverySnapshot.Access.PermissionNeeded -> LocalNetworkAccess.Denied
        }

        private fun unresponsiveTV(tv: UnreachableTV): UnresponsiveTV =
            UnresponsiveTV(id = tv.id, tvProtocol = tv.tvProtocol, host = tv.host, knownDevice = tv.knownDevice)

        /** Null while discovery does not know yet. */
        private fun isAvailable(status: DiscoverySnapshot.NetworkStatus): Boolean? = when (status) {
            DiscoverySnapshot.NetworkStatus.Unknown -> null
            DiscoverySnapshot.NetworkStatus.Available -> true
            DiscoverySnapshot.NetworkStatus.Unavailable -> false
        }
    }
}
