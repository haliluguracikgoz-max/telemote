// CEO contract (ADR 0005), ported from ios/Packages/Transport/Sources/Transport/Timing.swift.
// Propose changes through the CEO session.
package app.telemote.transport

import app.telemote.core.Bytes
import app.telemote.core.MacAddress
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Time limits of the transport layer. */
object TransportTiming {
    /**
     * The longest a WebSocket or stream send waits for the network stack to take its data, far above
     * a send on a LAN (milliseconds). A send still waiting means the peer stopped reading: the
     * connection ends with [TransportError.TimedOut], and so does the send.
     */
    val SEND_TIMEOUT: Duration = 5.seconds
}

/** Wake-on-LAN magic packets. */
object WakeOnLan {
    /** The usual discard port; some TVs listen on 7 instead. */
    val PORTS: List<Int> = listOf(9, 7)

    /** Six 0xFF bytes followed by the MAC address sixteen times (102 bytes). */
    fun magicPacket(mac: MacAddress): Bytes {
        val address = mac.bytes
        val packet = ByteArray(6 + 16 * 6) { 0xFF.toByte() }
        for (repeat in 0 until 16) {
            address.copyInto(packet, destinationOffset = 6 + repeat * 6)
        }
        return Bytes.wrap(packet)
    }
}
