// Ported from ios/Packages/Discovery/Sources/Discovery/Announcements/SamsungAnnouncement.swift.
package app.telemote.discovery

import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol

/**
 * What a Samsung TV tells everyone on the network about its multiscreen service, every 2 s while it is
 * on (samsung.md §2). It goes on when no device can reach the TV any more (#28).
 */
internal data class SamsungAnnouncement(
    /** The sender's address. */
    val host: String,
    /** The UUID in the TV's device info as well, lower-cased. */
    val uuid: String,
    /** The TV says that its service ends. */
    val isGoodbye: Boolean,
) {
    companion object {
        const val MULTICAST_ADDRESS = "224.0.0.7"
        const val PORT = 8001

        /** Samsung's own clients read no more. */
        const val MAXIMUM_DATAGRAM_BYTES = 2_000
        private const val MAXIMUM_DEPTH = 8

        /**
         * Null for anything else, such as the search of another app, for a sender outside the network
         * of [networkInterface], and for a message that points at another device than its sender.
         */
        fun parse(datagram: ReceivedDatagram, networkInterface: NetworkInterface): SamsungAnnouncement? {
            if (!SubnetPlanner.isOnSubnet(IPv4Host.parse(datagram.host), networkInterface)) return null
            val message = JsonValue.decode(datagram.payload.toByteArray(), MAXIMUM_DATAGRAM_BYTES, MAXIMUM_DEPTH) ?: return null
            val uuid = HardwareId.uuidValue(message["sid"]?.stringValue) ?: return null
            val isGoodbye = when (message["type"]?.stringValue) {
                "alive", "up" -> false
                "down" -> true
                else -> return null
            }
            val location = message["data"]?.get("v2")?.get("uri")?.stringValue
            val isConsistent = if (location == null) isGoodbye else LocalHttpLocation.parse(location, datagram.host) != null
            return if (isConsistent) SamsungAnnouncement(datagram.host, uuid, isGoodbye) else null
        }
    }
}

/**
 * Whether the TV that announces itself as [uuid] at [host] is this saved one. A TV that was saved
 * without a UUID is known by its address.
 */
internal fun TVDevice.isAnnounced(uuid: String, host: String): Boolean {
    if (tvProtocol != TVProtocol.SamsungTizen) return false
    val hasUuid = hardwareIds.any(HardwareId::isUuid)
    return if (hasUuid) HardwareId.uuid(uuid) in hardwareIds else this.host == host
}
