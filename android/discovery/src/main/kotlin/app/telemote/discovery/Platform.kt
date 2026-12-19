// Ported from ios/Packages/Discovery/Sources/Discovery/Model/Platform.swift.
package app.telemote.discovery

import app.telemote.core.Bytes
import kotlinx.coroutines.flow.Flow

/** A UDP datagram that arrived on a [DatagramChannel]. */
data class ReceivedDatagram(
    val payload: Bytes,
    /** The sender's IPv4 literal. */
    val host: String,
    val port: Int,
)

/**
 * An unconnected UDP socket that sends to any host and receives every answer, whatever port it comes
 * from (SSDP devices answer from their own port). Transport's `DatagramSending` cannot receive, so
 * discovery owns this one.
 */
interface DatagramChannel {
    /** Incoming datagrams, for a single collector. Completes when the channel closes. */
    val datagrams: Flow<ReceivedDatagram>

    /**
     * Sends one datagram to an IPv4 literal, the SSDP multicast group included. Throws an
     * [java.io.IOException] when the network refuses it.
     */
    suspend fun send(payload: Bytes, host: String, port: Int)

    /** Closes the socket; [datagrams] completes. Safe to call more than once. */
    fun close()
}

/** A network interface with an IPv4 address. */
data class NetworkInterface(
    /** For example `wlan0`. */
    val name: String,
    val address: String,
    val netmask: String,
    val isUp: Boolean = true,
    val isLoopback: Boolean = false,
)

fun interface NetworkInterfaceProviding {
    /** The IPv4 interfaces of the device right now. Empty when they cannot be read. */
    fun currentInterfaces(): List<NetworkInterface>
}

/**
 * The Wi-Fi multicast lock (`WifiManager.MulticastLock`): while it is held, the Wi-Fi chip passes
 * multicast traffic to the app. Each holder has its own, so letting one go takes it from nobody else.
 */
interface MulticastLockHolding {
    /** Takes the lock. False when it cannot be held (no Wi-Fi on this device, or not allowed). */
    fun acquire(): Boolean

    /** Lets the lock go. Safe to call when it is not held. */
    fun release()
}

/** Whether the app may reach the local network right now. */
fun interface LocalNetworkPermission {
    /**
     * Android 16 and earlier: always true. Android 17 and later: true when the `ACCESS_LOCAL_NETWORK`
     * runtime permission is granted. Cheap enough to call every few seconds.
     */
    fun isGranted(): Boolean

    companion object {
        /** For platforms and tests without the runtime permission. */
        val ALWAYS_GRANTED: LocalNetworkPermission = LocalNetworkPermission { true }
    }
}
