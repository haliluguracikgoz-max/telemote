// Ported from ios/Packages/Discovery/Sources/Discovery/Announcements/AnnouncementPresence.swift.
package app.telemote.discovery

import app.telemote.core.TVDevice
import app.telemote.core.TVPresence
import app.telemote.core.TVProtocol
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext

/**
 * Tells whether a TV that does not answer is on (#28). Samsung TVs announce themselves on the network
 * every 2 s while they are on, also when nobody can reach them.
 *
 * The app passes it to the session manager, which shows such a TV as unreachable instead of off.
 * `AnnouncementPresence.live` builds it for this device.
 */
class AnnouncementPresence internal constructor(
    private val interfaces: NetworkInterfaceProviding,
    private val permission: LocalNetworkPermission,
    private val makeMulticastLock: () -> MulticastLockHolding,
    private val makeChannel: (NetworkInterface) -> DatagramChannel,
    /** Opens and reads the sockets, so that the caller's thread never waits for them. */
    private val dispatcher: CoroutineDispatcher,
    /** Long enough for two announcements, so one may get lost. */
    private val listeningTime: Duration = 4_500.milliseconds,
) : TVPresence {
    /**
     * True as soon as [device] announces itself. False when it did not within a few seconds, and at once
     * for a kind of TV that does not announce itself, for a TV that says it goes off, and where nothing
     * can be heard: without the local network permission or without a local network. Returns promptly when
     * it is cancelled. It holds a multicast lock only while it listens.
     */
    override suspend fun isAnnouncing(device: TVDevice): Boolean {
        if (device.tvProtocol != TVProtocol.SamsungTizen) return false
        return withContext(dispatcher) {
            val network = if (permission.isGranted()) SubnetPlanner.preferredInterface(interfaces.currentInterfaces()) else null
            network != null && isHeard(device, network)
        }
    }

    private suspend fun isHeard(device: TVDevice, network: NetworkInterface): Boolean {
        val lock = makeMulticastLock()
        val isHeld = lock.acquire()
        try {
            val channel = openQuietly(network, makeChannel) ?: return false
            try {
                val announcement = withDeadline(listeningTime) {
                    channel.datagrams
                        .mapNotNull { SamsungAnnouncement.parse(it, network) }
                        .firstOrNull { device.isAnnounced(it.uuid, it.host) }
                }
                return announcement != null && !announcement.isGoodbye
            } finally {
                channel.close()
            }
        } finally {
            if (isHeld) lock.release()
        }
    }

    /** `live` is for Android (AndroidPlatform.kt). */
    companion object
}
