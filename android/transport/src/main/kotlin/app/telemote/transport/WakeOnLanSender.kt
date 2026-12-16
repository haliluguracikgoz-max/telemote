// Ported from ios/Packages/Transport/Sources/Transport/WakeOnLANSender.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import app.telemote.core.MacAddress
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay

/** A datagram sender that can also reach the directed broadcast address of a TV's subnet. */
interface DirectedBroadcastSending : DatagramSending {
    /**
     * The directed broadcast address of the local subnet that contains [host], or null when
     * broadcasting is not allowed or no local interface is on that subnet.
     */
    fun directedBroadcastAddress(host: String): String?

    /** Sends one datagram to a directed broadcast address. */
    suspend fun sendBroadcast(payload: Bytes, address: String, port: Int)
}

/**
 * Wakes a TV with Wake-on-LAN magic packets. [pause] waits between rounds; tests pass one that
 * returns at once or runs on virtual time.
 */
class WakeOnLanSender(
    val datagrams: DatagramSending,
    rounds: Int = 3,
    interval: Duration = 100.milliseconds,
    private val pause: suspend (Duration) -> Unit = { delay(it) },
) {
    /** How many times each packet goes out (Wi-Fi drops single datagrams). */
    val rounds: Int = rounds.coerceAtLeast(1)

    /** The pause between rounds (homebridge and Samsung's guidance: 3 rounds, 100 ms apart). */
    val interval: Duration = interval.coerceAtLeast(Duration.ZERO)

    /**
     * Sends the magic packet for [mac] to [lastKnownIp] on [WakeOnLan.PORTS], and to the directed
     * broadcast address of its subnet when the sender allows it, [rounds] times with [interval]
     * between rounds. Returns how many datagrams went out. Throws the first error only when none
     * did; cancellation always propagates.
     */
    suspend fun wake(mac: MacAddress, lastKnownIp: String): Int {
        val packet = WakeOnLan.magicPacket(mac)
        val broadcaster = datagrams as? DirectedBroadcastSending
        val broadcastAddress = broadcaster?.directedBroadcastAddress(lastKnownIp)
        var sent = 0
        var firstError: Exception? = null
        for (round in 0 until rounds) {
            if (round > 0 && interval > Duration.ZERO) {
                pause(interval)
            }
            for (port in WakeOnLan.PORTS) {
                try {
                    datagrams.send(packet, lastKnownIp, port)
                    sent += 1
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    firstError = firstError ?: error
                }
                if (broadcaster == null || broadcastAddress == null) continue
                try {
                    broadcaster.sendBroadcast(packet, broadcastAddress, port)
                    sent += 1
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    firstError = firstError ?: error
                }
            }
        }
        if (sent == 0) {
            throw firstError ?: TransportError.ConnectionFailed
        }
        return sent
    }
}

/** An IPv4 interface address and its netmask, as the system reports them. */
data class Ipv4InterfaceAddress(val address: Int, val netmask: Int) {
    /**
     * The directed broadcast address, or null for a non-contiguous netmask or a prefix outside /8
     * to /30 (no broadcast on /31 and /32, and never a whole /0 to /7).
     */
    val broadcastAddress: String?
        get() {
            val prefix = Integer.bitCount(netmask)
            if (prefix !in 8..30 || netmask != Ipv4Math.mask(prefix)) return null
            return Ipv4Math.text(address or netmask.inv())
        }

    /** True when [host] is an IPv4 literal on this interface's subnet. */
    fun contains(host: String): Boolean {
        val value = Ipv4Math.value(host) ?: return false
        return (value and netmask) == (address and netmask)
    }

    override fun toString(): String = "Ipv4InterfaceAddress(${Ipv4Math.text(address)}/${Ipv4Math.text(netmask)})"

    companion object {
        /** Parses dotted-quad strings, or null. */
        fun parse(address: String, netmask: String): Ipv4InterfaceAddress? {
            val addressValue = Ipv4Math.value(address) ?: return null
            val netmaskValue = Ipv4Math.value(netmask) ?: return null
            return Ipv4InterfaceAddress(addressValue, netmaskValue)
        }
    }
}

/** Picks the directed broadcast address for Wake-on-LAN. */
object DirectedBroadcast {
    /**
     * The broadcast address of the interface subnet that contains [host]. Only for private,
     * non-loopback IPv4 literals: a broadcast never leaves the local network.
     */
    fun address(host: String, interfaces: List<Ipv4InterfaceAddress>): String? {
        val octets = HostAddress.ipv4Octets(host) ?: return null
        if (octets[0] == 127 || !HostAddress.isPrivateLiteral(host)) return null
        return interfaces.firstOrNull { it.contains(host) && it.broadcastAddress != null }?.broadcastAddress
    }
}

/** IPv4 dotted-quad conversions; values are the 32 address bits in an [Int]. */
internal object Ipv4Math {
    fun value(text: String): Int? = HostAddress.ipv4Octets(text)?.fold(0) { value, octet -> (value shl 8) or octet }

    fun text(value: Int): String = listOf(24, 16, 8, 0).joinToString(".") { ((value ushr it) and 0xFF).toString() }

    /** The netmask with [prefix] leading one bits. */
    fun mask(prefix: Int): Int = when {
        prefix <= 0 -> 0
        prefix >= 32 -> -1
        else -> -1 shl (32 - prefix)
    }
}
