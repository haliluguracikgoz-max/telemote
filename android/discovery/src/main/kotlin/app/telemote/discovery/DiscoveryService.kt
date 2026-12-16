// Ported from ios/Packages/Discovery/Sources/Discovery/Engine/DiscoveryService.swift (its public face).
package app.telemote.discovery

import app.telemote.core.TVDevice
import kotlinx.coroutines.flow.Flow

/**
 * Finds TVs on the local network (spec §5) and identifies a TV at a typed address. The app uses
 * `LocalNetworkDiscovery`; tests and previews can pass fakes.
 */
interface DiscoveryService {
    /**
     * A scan: collecting starts it, and cancelling the collection stops it (sockets, the multicast
     * lock and NSD requests are released). Each collection runs its own scan. The first TVs
     * typically arrive within 3 seconds. Each snapshot replaces the previous one, and a slow
     * collector only sees the newest. The flow never completes on its own.
     *
     * The scan searches actively ([DiscoverySnapshot.isSearching]) for 5 minutes of running time
     * (issue #28): NSD throughout, SSDP searches and subnet sweeps often at first, then at a calm
     * pace. Afterwards it keeps watching at that pace until it is cancelled.
     *
     * On Android 17 and later the scan reports [DiscoverySnapshot.Access.PermissionNeeded] while the
     * `ACCESS_LOCAL_NETWORK` permission is missing, sends nothing meanwhile, and starts searching as
     * soon as the permission is granted.
     *
     * [knownDevices] (saved TVs) are probed first at their last address and keep their identity
     * (id, custom name, room) when found again.
     */
    fun discover(knownDevices: List<TVDevice> = emptyList()): Flow<DiscoverySnapshot>

    /**
     * Identifies the TV at an address the user typed: probes every brand endpoint on that host only.
     * [host] is checked with [ManualAddress] first; a refused address gives
     * [IdentificationResult.Refused] without sending anything. [allowsLoopback] also accepts
     * `127.0.0.1` and `::1` (a mock TV on this device). Returns promptly when the calling coroutine
     * is cancelled.
     */
    suspend fun identify(
        host: String,
        allowsLoopback: Boolean = false,
        knownDevices: List<TVDevice> = emptyList(),
    ): IdentificationResult
}
