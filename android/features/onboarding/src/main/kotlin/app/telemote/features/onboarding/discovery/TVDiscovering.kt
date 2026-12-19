package app.telemote.features.onboarding.discovery

import app.telemote.core.TVDevice
import kotlin.time.Duration
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Whether the app may talk to devices on the local network. On Android 17 and later this is the
 * `ACCESS_LOCAL_NETWORK` runtime permission ("Nearby devices" in Settings); discovery reports it.
 * Earlier versions always allow it.
 */
enum class LocalNetworkAccess {
    Granted,
    Denied,

    /** Not known yet. */
    Undetermined,
}

/** One update from a running scan. */
sealed interface DiscoveryUpdate {
    /**
     * Every TV found so far in this scan that the app may control, one entry per physical TV (the
     * best protocol for it). Each update replaces the previous list. TVs whose protocol this build
     * does not control are counted, not listed.
     */
    data class Devices(val devices: List<TVDevice>) : DiscoveryUpdate

    /**
     * TVs found so far that the app can never control, whatever their protocol (for example a
     * 2014-2015 Samsung set that pairs only with encrypted PIN pairing). They are counted, not
     * listed. Each update replaces the previous list.
     */
    data class Unsupported(val devices: List<TVDevice>) : DiscoveryUpdate

    /**
     * TVs that are on the network now but do not respond, in the order they were first heard. A TV is
     * missing as soon as it responds, or when it stops announcing itself, as it does while it restarts.
     * Each update replaces the previous list.
     */
    data class Unresponsive(val tvs: List<UnresponsiveTV>) : DiscoveryUpdate

    /** Whether the app may use the local network. */
    data class Access(val access: LocalNetworkAccess) : DiscoveryUpdate

    /** Whether the device has a usable local network (Wi-Fi or Ethernet). */
    data class Network(val isAvailable: Boolean) : DiscoveryUpdate

    /**
     * The active search is over. The scan goes on watching, so TVs can still arrive after it. The
     * discovery list does not end its search on this: its own search window
     * ([DiscoveryTimings.emptyAfter]) does, which waits while the app is in the background.
     */
    data object SearchFinished : DiscoveryUpdate
}

/** What answered at an address the user typed. */
sealed interface ProbeResult {
    /** A TV answered. It is offered for pairing when this build controls its protocol. */
    data class Found(val device: TVDevice) : ProbeResult

    /** A TV answered that the app can never control, whatever its protocol. */
    data class Unsupported(val device: TVDevice) : ProbeResult

    /** No TV answered: nothing did, or the device that did is not a TV. */
    data object NotFound : ProbeResult
}

/**
 * What the onboarding and discovery screens need from discovery. The app passes the live bridge to
 * `:discovery`; tests and previews pass fakes such as [StaticTVDiscovery].
 */
interface TVDiscovering {
    /**
     * A scan: collecting starts it, and cancelling the collection must stop it. The flow completes
     * when the scan ends on its own. The discovery list stops its scan while the app is in the
     * background and collects a new one when the app comes back, so each collection starts a
     * fresh search.
     */
    fun scan(): Flow<DiscoveryUpdate>

    /**
     * Identifies the TV at an address the user typed: a normalized IP literal that
     * [ManualHostParser] accepted. Must return promptly when the calling coroutine is cancelled.
     * An exception counts as [ProbeResult.NotFound].
     */
    suspend fun probe(host: String): ProbeResult
}

/**
 * A scanner with fixed results, for previews, UI tests and store screenshots. Each scan reports
 * [devices] and [unresponsiveTVs] after [resultsAfter] and then keeps watching without ending its
 * search, so only the list's own search window leads to the empty state.
 */
class StaticTVDiscovery(
    private val devices: List<TVDevice>,
    private val resultsAfter: Duration = Duration.ZERO,
    private val unresponsiveTVs: List<UnresponsiveTV> = emptyList(),
) : TVDiscovering {
    override fun scan(): Flow<DiscoveryUpdate> = flow {
        if (resultsAfter > Duration.ZERO) {
            delay(resultsAfter)
        }
        emit(DiscoveryUpdate.Access(LocalNetworkAccess.Granted))
        emit(DiscoveryUpdate.Devices(devices))
        if (unresponsiveTVs.isNotEmpty()) {
            emit(DiscoveryUpdate.Unresponsive(unresponsiveTVs))
        }
        awaitCancellation()
    }

    override suspend fun probe(host: String): ProbeResult =
        devices.firstOrNull { it.host == host }?.let { ProbeResult.Found(it) } ?: ProbeResult.NotFound
}
