// Android counterparts of ios/Packages/Discovery/Sources/Discovery/Platform/POSIXDatagramChannel.swift
// and SystemNetworkInterfaces.swift, on java.net.
package app.telemote.discovery

import app.telemote.core.Bytes
import app.telemote.transport.SocketBinding
import java.io.IOException
import java.net.BindException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.net.NetworkInterface as PlatformInterface

/** Why a [UdpDatagramChannel] did not open or send. */
class DatagramChannelException(val reason: Reason, cause: Throwable? = null) : IOException(reason.name, cause) {
    enum class Reason {
        /**
         * Not an IPv4 literal, port 0, a payload too large for one datagram, or nothing to listen to:
         * no multicast group, or no interface with that address.
         */
        InvalidAddress,

        /** The channel is closed. */
        Closed,

        /** The network refused the datagram: no route (multicast on some networks), or no network. */
        SendFailed,
    }
}

/**
 * An unconnected UDP socket. Blocking socket calls run on [ioDispatcher]; a receive wakes up every
 * [RECEIVE_POLL_MILLIS] to notice a cancelled collector, so the socket stays usable after one stops.
 */
class UdpDatagramChannel private constructor(
    private val socket: DatagramSocket,
    private val ioDispatcher: CoroutineDispatcher,
) : DatagramChannel {
    private val isClosed = AtomicBoolean(false)

    /**
     * Sends to any host and receives the answers: on a free port of every interface, routed by [binding]
     * (Wi-Fi in the app). Sending to the SSDP group works where the network passes multicast.
     */
    constructor(binding: SocketBinding = SocketBinding.SYSTEM, ioDispatcher: CoroutineDispatcher = Dispatchers.IO) :
        this(searchSocket(binding), ioDispatcher)

    /**
     * Receives what the devices on the network of the interface with [interfaceAddress] send to the
     * multicast [group] on [port]. Bound to the group, it receives nothing else, and other sockets may do
     * the same at the same time: those of other apps, or a second one of this app.
     */
    constructor(
        group: String,
        port: Int,
        interfaceAddress: String,
        binding: SocketBinding = SocketBinding.SYSTEM,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(groupSocket(group, port, interfaceAddress, binding), ioDispatcher)

    /** The bound port, for tests that send to the channel itself. */
    val localPort: Int get() = socket.localPort

    override val datagrams: Flow<ReceivedDatagram> = flow {
        val buffer = ByteArray(RECEIVE_BUFFER_SIZE)
        while (!isClosed.get()) {
            currentCoroutineContext().ensureActive()
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                break
            }
            val sender = (packet.address as? Inet4Address)?.hostAddress ?: continue
            emit(ReceivedDatagram(Bytes.wrap(buffer.copyOf(packet.length)), sender, packet.port))
        }
    }.buffer(DATAGRAM_BUFFER, BufferOverflow.DROP_OLDEST).flowOn(ioDispatcher)

    override suspend fun send(payload: Bytes, host: String, port: Int) {
        val address = IPv4Host.parse(host)
        if (address == null || port !in 1..MAXIMUM_PORT || payload.size > MAXIMUM_PAYLOAD) {
            throw DatagramChannelException(DatagramChannelException.Reason.InvalidAddress)
        }
        if (isClosed.get()) throw DatagramChannelException(DatagramChannelException.Reason.Closed)
        val bytes = payload.toByteArray()
        val destination = inetAddress(address)
        withContext(ioDispatcher) {
            try {
                socket.send(DatagramPacket(bytes, bytes.size, destination, port))
            } catch (error: IOException) {
                val reason = if (isClosed.get()) DatagramChannelException.Reason.Closed else DatagramChannelException.Reason.SendFailed
                throw DatagramChannelException(reason, error)
            }
        }
    }

    override fun close() {
        if (isClosed.compareAndSet(false, true)) socket.close()
    }

    private companion object {
        /** Larger datagrams are cut; SSDP answers are far smaller. */
        const val RECEIVE_BUFFER_SIZE = 9000
        const val RECEIVE_POLL_MILLIS = 250
        const val DATAGRAM_BUFFER = 256
        const val MAXIMUM_PORT = 65_535

        /** The largest UDP payload over IPv4. */
        const val MAXIMUM_PAYLOAD = 65_507

        fun searchSocket(binding: SocketBinding): DatagramSocket = DatagramSocket(null as SocketAddress?).prepared {
            bind(InetSocketAddress(0))
            binding.bind(this)
        }

        fun groupSocket(group: String, port: Int, interfaceAddress: String, binding: SocketBinding): DatagramSocket {
            val groupAddress = IPv4Host.parse(group)?.let(::inetAddress)?.takeIf { it.isMulticastAddress }
            val networkInterface = IPv4Host.parse(interfaceAddress)?.let { PlatformInterface.getByInetAddress(inetAddress(it)) }
            if (groupAddress == null || networkInterface == null || port !in 1..MAXIMUM_PORT) {
                throw DatagramChannelException(DatagramChannelException.Reason.InvalidAddress)
            }
            val destination = InetSocketAddress(groupAddress, port)
            // A MulticastSocket shares its port from the start (SO_REUSEADDR).
            return MulticastSocket(null as SocketAddress?).prepared {
                try {
                    bind(destination)
                } catch (_: BindException) {
                    // Windows, where the tests run as well, binds no group.
                    bind(InetSocketAddress(port))
                }
                binding.bind(this)
                joinGroup(destination, networkInterface)
            }
        }

        /** This socket after [prepare], or closed when that fails. */
        private fun <S : DatagramSocket> S.prepared(prepare: S.() -> Unit): S {
            try {
                soTimeout = RECEIVE_POLL_MILLIS
                prepare()
                return this
            } catch (error: Throwable) {
                close()
                throw error
            }
        }

        fun inetAddress(host: IPv4Host): InetAddress = InetAddress.getByAddress(ByteArray(4) { host.octets[it].toByte() })
    }
}

/** The device's IPv4 interfaces, from [java.net.NetworkInterface]. Never throws. */
class SystemNetworkInterfaces : NetworkInterfaceProviding {
    override fun currentInterfaces(): List<NetworkInterface> {
        val interfaces = try {
            PlatformInterface.getNetworkInterfaces()?.toList().orEmpty()
        } catch (_: SocketException) {
            return emptyList()
        } catch (_: SecurityException) {
            return emptyList()
        }
        return interfaces.flatMap(::ipv4Interfaces)
    }

    private fun ipv4Interfaces(platform: PlatformInterface): List<NetworkInterface> = try {
        val isUp = platform.isUp
        val isLoopback = platform.isLoopback
        platform.interfaceAddresses.mapNotNull { entry ->
            val address = (entry?.address as? Inet4Address)?.hostAddress
            val prefixLength = entry?.networkPrefixLength?.toInt()
            if (address == null || prefixLength == null || prefixLength !in 0..IPV4_BITS) {
                null
            } else {
                NetworkInterface(platform.name, address, netmask(prefixLength), isUp, isLoopback)
            }
        }
    } catch (_: SocketException) {
        emptyList()
    }

    internal companion object {
        private const val IPV4_BITS = 32

        /** The dotted netmask of a prefix length in 0..32 (24 gives 255.255.255.0). */
        fun netmask(prefixLength: Int): String {
            val value = if (prefixLength == 0) 0L else (IPv4Host.MAXIMUM_VALUE shl (IPV4_BITS - prefixLength)) and IPv4Host.MAXIMUM_VALUE
            return IPv4Host(value).toString()
        }
    }
}
