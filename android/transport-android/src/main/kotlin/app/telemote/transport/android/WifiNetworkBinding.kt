package app.telemote.transport.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import app.telemote.transport.Ipv4InterfaceAddress
import app.telemote.transport.LocalInterfaces
import app.telemote.transport.SocketBinding
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference

/**
 * Keeps LAN traffic on the local network. It follows the Wi-Fi (or Ethernet) network and binds every
 * socket to it, so TV connections stay on Wi-Fi while mobile data is on: unbound, they would go over
 * mobile data whenever that is the default network, for example on a Wi-Fi without internet access.
 * It also lists that network's IPv4 subnets, for Wake-on-LAN broadcasts. With no such network,
 * sockets keep the system's routing and there are no subnets. On every network, a TCP connection
 * ends soon after its TV vanished ([TcpSilenceLimit]). Needs `ACCESS_NETWORK_STATE`. The app keeps
 * one for its lifetime; [close] stops following the network.
 */
class WifiNetworkBinding internal constructor(
    private val connectivity: ConnectivityManager?,
) : SocketBinding, LocalInterfaces, AutoCloseable {
    constructor(context: Context) : this(context.applicationContext.getSystemService(ConnectivityManager::class.java))

    /** The local networks that are up, the most recently connected last. */
    private val networks = AtomicReference<List<Network>>(emptyList())

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            networks.updateAndGet { current -> current - network + network }
        }

        override fun onLost(network: Network) {
            networks.updateAndGet { current -> current - network }
        }
    }

    private val registered: Boolean = register()

    /** The network sockets are bound to now: the local network connected last, or null. */
    val network: Network? get() = networks.get().lastOrNull()

    override fun bind(socket: Socket) {
        network?.bindSocket(socket)
    }

    override fun bind(socket: DatagramSocket) {
        network?.bindSocket(socket)
    }

    override fun connected(socket: Socket) {
        TcpSilenceLimit.set(socket)
    }

    override fun ipv4(): List<Ipv4InterfaceAddress> {
        val network = network ?: return emptyList()
        val properties = try {
            connectivity?.getLinkProperties(network)
        } catch (_: SecurityException) {
            null
        }
        return properties?.let { subnets(it) }.orEmpty()
    }

    override fun close() {
        if (registered) {
            try {
                connectivity?.unregisterNetworkCallback(callback)
            } catch (_: IllegalArgumentException) {
                // Not registered (any more): nothing to stop.
            }
        }
        networks.set(emptyList())
    }

    /** Starts following the local networks; false when this process may not. */
    private fun register(): Boolean {
        val connectivity = connectivity ?: return false
        return try {
            connectivity.registerNetworkCallback(LOCAL_NETWORKS, callback)
            true
        } catch (_: RuntimeException) {
            false // SecurityException, or too many requests in this process
        }
    }

    internal companion object {
        private const val IPV4_BITS = 32

        /** Wi-Fi and Ethernet networks; the request's other defaults (internet, not a VPN) stay. */
        val LOCAL_NETWORKS: NetworkRequest = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()

        /** The IPv4 subnets of a network's addresses. */
        fun subnets(properties: LinkProperties): List<Ipv4InterfaceAddress> =
            properties.linkAddresses.mapNotNull { link ->
                val address = link.address as? Inet4Address
                val prefix = link.prefixLength
                if (address == null || prefix !in 0..IPV4_BITS) return@mapNotNull null
                val netmask = if (prefix == 0) 0 else -1 shl (IPV4_BITS - prefix)
                Ipv4InterfaceAddress(ByteBuffer.wrap(address.address).int, netmask)
            }
    }
}
