// Ported from ios/Packages/Transport/Sources/Transport/Apple/NWDatagramSender.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.InterfaceAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.nio.ByteBuffer
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The IPv4 addresses of the interfaces a directed broadcast can leave through. [SYSTEM] lists the
 * machine's; on Android, `:transport-android` lists those of the Wi-Fi network instead.
 */
fun interface LocalInterfaces {
    fun ipv4(): List<Ipv4InterfaceAddress>

    companion object {
        /**
         * The up, non-loopback, broadcast-capable IPv4 interfaces of the machine; none when they
         * cannot be listed.
         */
        val SYSTEM: LocalInterfaces = LocalInterfaces { SystemInterfaces.ipv4() }
    }
}

/**
 * [DirectedBroadcastSending] on java.net datagram sockets. [send] sends one unicast UDP datagram.
 * [sendBroadcast] sends one datagram with SO_BROADCAST to the directed broadcast address of a local
 * subnet (Wake-on-LAN), only when [directedBroadcastAllowed]; [interfaces] says which subnets are
 * local. Each datagram goes out on a fresh socket bound with [sockets] (on Android, to Wi-Fi). The
 * name lookup, the binding and the send run on [dispatcher] and give up after [timeout] with
 * [TransportError.TimedOut].
 */
class DatagramSocketSender(
    val directedBroadcastAllowed: Boolean = false,
    private val sockets: SocketBinding = SocketBinding.SYSTEM,
    private val interfaces: LocalInterfaces = LocalInterfaces.SYSTEM,
    val timeout: Duration = 2.seconds,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DirectedBroadcastSending {
    override suspend fun send(payload: Bytes, host: String, port: Int) {
        val name = host.removeSurrounding("[", "]")
        // An empty name would resolve to the loopback address.
        if (name.isEmpty() || port !in 1..MAX_PORT || payload.size > MAXIMUM_PAYLOAD_SIZE) {
            throw TransportError.InvalidUrl
        }
        transmit(payload, port, broadcast = false) { InetAddress.getByName(name) }
    }

    override fun directedBroadcastAddress(host: String): String? =
        if (directedBroadcastAllowed) DirectedBroadcast.address(host, interfaces.ipv4()) else null

    override suspend fun sendBroadcast(payload: Bytes, address: String, port: Int) {
        if (!directedBroadcastAllowed) throw TransportError.UnsupportedOnThisPlatform
        val octets = HostAddress.ipv4Octets(address)
        if (octets == null || port !in 1..MAX_PORT || payload.size > MAXIMUM_PAYLOAD_SIZE) {
            throw TransportError.InvalidUrl
        }
        val destination = ByteArray(octets.size) { octets[it].toByte() }
        transmit(payload, port, broadcast = true) { InetAddress.getByAddress(destination) }
    }

    /** Sends [payload] from a fresh socket to [port] of the address [resolve] gives. */
    private suspend fun transmit(payload: Bytes, port: Int, broadcast: Boolean, resolve: () -> InetAddress) {
        withContext(dispatcher) {
            try {
                DatagramSocket().use { socket ->
                    withTimeoutOrNull(timeout) {
                        runBlockingIo(dispatcher, onCancel = socket::close) {
                            sockets.bind(socket)
                            socket.broadcast = broadcast
                            val data = payload.toByteArray()
                            socket.send(DatagramPacket(data, data.size, InetSocketAddress(resolve(), port)))
                        }
                    } ?: throw TransportError.TimedOut
                }
            } catch (error: Throwable) {
                throw when (error) {
                    is CancellationException, is TransportError -> error
                    is IOException -> TransportErrors.from(error)
                    is Exception -> TransportError.ConnectionFailed
                    else -> error
                }
            }
        }
    }

    companion object {
        /** The largest UDP payload over IPv4. */
        const val MAXIMUM_PAYLOAD_SIZE = 65_507

        private const val MAX_PORT = 65_535
    }
}

/** The machine's IPv4 interfaces, from java.net. */
internal object SystemInterfaces {
    /** The up, non-loopback IPv4 interface addresses that have a broadcast address. */
    fun ipv4(): List<Ipv4InterfaceAddress> {
        val networks = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        } catch (_: SocketException) {
            return emptyList()
        }
        return networks.flatMap { network ->
            val usable = try {
                network.isUp && !network.isLoopback
            } catch (_: SocketException) {
                false
            }
            if (usable) network.interfaceAddresses.orEmpty().mapNotNull(::subnet) else emptyList()
        }
    }

    /** The subnet of [entry] when it is an IPv4 address with a broadcast address. */
    private fun subnet(entry: InterfaceAddress): Ipv4InterfaceAddress? {
        val address = entry.address as? Inet4Address ?: return null
        val prefix = entry.networkPrefixLength.toInt()
        if (entry.broadcast == null || prefix !in 0..IPV4_BITS) return null
        return Ipv4InterfaceAddress(ByteBuffer.wrap(address.address).int, Ipv4Math.mask(prefix))
    }

    private const val IPV4_BITS = 32
}
