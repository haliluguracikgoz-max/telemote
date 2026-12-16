// Ported from the "Platform networking" suite of ios/Packages/Discovery/Tests/DiscoveryTests/PlatformTests.swift.
package app.telemote.discovery

import app.telemote.core.Bytes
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

    private suspend fun assertRefused(reason: DatagramChannelException.Reason, send: suspend () -> Unit) {
        try {
            send()
            fail("Expected $reason")
        } catch (error: DatagramChannelException) {
            assertEquals(reason, error.reason)
        }
    }
}
