// Ported from the "Platform networking" suite of ios/Packages/Discovery/Tests/DiscoveryTests/PlatformTests.swift.
package app.telemote.discovery

import app.telemote.core.Bytes
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.NetworkInterface as PlatformInterface

/** The real UDP socket and interface list, over the loopback interface, in real time. */
class PlatformNetworkingTest {
    /** A datagram sent to the channel's own port on the loopback interface comes back with its sender. */
    @Test
    fun roundTripsADatagramOverLoopback() = runBlocking {
        val channel = UdpDatagramChannel()
        try {
            val payload = Bytes.wrap("M-SEARCH * HTTP/1.1\r\n\r\n".encodeToByteArray())
            channel.send(payload, "127.0.0.1", channel.localPort)
            val datagram = required(withTimeoutOrNull(5.seconds) { channel.datagrams.first() }, "the datagram")
            assertEquals(payload, datagram.payload)
            assertEquals("127.0.0.1", datagram.host)
            assertEquals(channel.localPort, datagram.port)
        } finally {
            channel.close()
        }
    }

    @Test
    fun refusesInvalidDestinationsAndSendingAfterClose() = runBlocking {
        val channel = UdpDatagramChannel()
        val payload = Bytes.wrap("x".encodeToByteArray())
        assertRefused(DatagramChannelException.Reason.InvalidAddress) { channel.send(payload, "fe80::1", 1900) }
        assertRefused(DatagramChannelException.Reason.InvalidAddress) { channel.send(payload, "tv.local", 1900) }
        assertRefused(DatagramChannelException.Reason.InvalidAddress) { channel.send(payload, "127.0.0.1", 0) }
        assertRefused(DatagramChannelException.Reason.InvalidAddress) {
            channel.send(Bytes.wrap(ByteArray(65_508)), "127.0.0.1", 1900)
        }
        channel.close()
        channel.close()
        assertRefused(DatagramChannelException.Reason.Closed) { channel.send(payload, "127.0.0.1", 1900) }
    }

    /** A collector that stops leaves the socket open; closing it ends every collection. */
    @Test
    fun theSocketOutlivesACollectorAndClosingEndsTheDatagrams() = runBlocking {
        val channel = UdpDatagramChannel()
        try {
            assertNull(withTimeoutOrNull(300) { channel.datagrams.first() })
            val payload = Bytes.wrap("again".encodeToByteArray())
            channel.send(payload, "127.0.0.1", channel.localPort)
            assertEquals(payload, withTimeoutOrNull(5.seconds) { channel.datagrams.first() }?.payload)
            val remaining = async { channel.datagrams.toList() }
            channel.close()
            assertEquals(emptyList<ReceivedDatagram>(), withTimeout(5.seconds) { remaining.await() })
        } finally {
            channel.close()
        }
    }

    /**
     * The loopback interface plays the network here: both listeners on one port get what a TV sends to
     * the group.
     */
    @Test
    fun everyListenerHearsWhatIsSentToTheGroup() = runBlocking {
        val group = SamsungAnnouncement.MULTICAST_ADDRESS
        val channels = ArrayList<UdpDatagramChannel>()
        try {
            repeat(2) { channels += UdpDatagramChannel(group, port = 28_001, interfaceAddress = "127.0.0.1") }
            val payload = Announcement.samsung().payload
            sendOverLoopback(payload, group, port = 28_001)
            for (channel in channels) {
                val datagram = required(withTimeoutOrNull(5.seconds) { channel.datagrams.first() }, "the announcement")
                assertEquals(payload, datagram.payload)
                assertEquals("127.0.0.1", datagram.host)
            }
        } finally {
            channels.forEach { it.close() }
        }
    }

    @Test
    fun joinsOnlyMulticastGroupsOnItsOwnInterfaces() = runBlocking {
        val group = SamsungAnnouncement.MULTICAST_ADDRESS
        // No address, no group, no port, and an address that no interface has (RFC 5737).
        for ((address, port, interfaceAddress) in listOf(
            Triple("somewhere", 28_002, "127.0.0.1"),
            Triple("127.0.0.1", 28_002, "127.0.0.1"),
            Triple(group, 0, "127.0.0.1"),
            Triple(group, 28_002, "192.0.2.1"),
        )) {
            assertRefused(DatagramChannelException.Reason.InvalidAddress) {
                UdpDatagramChannel(address, port, interfaceAddress).close()
            }
        }
    }

    @Test
    fun readsTheLoopbackInterface() {
        val interfaces = SystemNetworkInterfaces().currentInterfaces()
        val loopback = interfaces.firstOrNull { it.address == "127.0.0.1" }
        assertTrue(loopback?.isLoopback == true)
        assertEquals("255.0.0.0", loopback?.netmask)
        assertNull(SubnetPlanner.preferredInterface(interfaces.filter { it.isLoopback }))
    }

    @Test
    fun netmasksComeFromPrefixLengths() {
        assertEquals("0.0.0.0", SystemNetworkInterfaces.netmask(0))
        assertEquals("255.0.0.0", SystemNetworkInterfaces.netmask(8))
        assertEquals("255.255.255.0", SystemNetworkInterfaces.netmask(24))
        assertEquals("255.255.255.240", SystemNetworkInterfaces.netmask(28))
        assertEquals("255.255.255.255", SystemNetworkInterfaces.netmask(32))
    }

    /** Sends [payload] to a multicast group through the loopback interface. */
    private fun sendOverLoopback(payload: Bytes, group: String, port: Int) {
        val loopback = PlatformInterface.getByInetAddress(InetAddress.getByName("127.0.0.1"))
        MulticastSocket(InetSocketAddress("127.0.0.1", 0)).use { socket ->
            socket.networkInterface = loopback
            val bytes = payload.toByteArray()
            socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName(group), port))
        }
    }

    private suspend fun assertRefused(reason: DatagramChannelException.Reason, send: suspend () -> Unit) {
        try {
            send()
            fail("Expected $reason")
        } catch (error: DatagramChannelException) {
            assertEquals(reason, error.reason)
        }
    }
}
