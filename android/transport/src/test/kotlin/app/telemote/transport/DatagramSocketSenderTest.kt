// Ported from the datagram tests of ios/Packages/Transport/Tests/TransportTests/Integration/
// AppleTransportIntegrationTests.swift (datagramsArrive, wakeOnLANSendsTheMagicPacketByUnicast), plus
// the checks NWDatagramSender makes before it sends anything.
package app.telemote.transport

import app.telemote.core.Bytes
import app.telemote.core.MacAddress
import app.telemote.core.encodeUtf8
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class DatagramSocketSenderTest {
    private val payload = "magic".encodeUtf8()

    /** One local subnet, 192.168.1.0/24. */
    private val subnet = LocalInterfaces {
        listOf(Ipv4InterfaceAddress(address = assertNotNull(Ipv4Math.value("192.168.1.5")), netmask = Ipv4Math.mask(24)))
    }

    @Test
    fun refusesWhatItCannotSend() = runTest {
        val sender = DatagramSocketSender(directedBroadcastAllowed = true, interfaces = subnet)
        for ((host, port) in listOf("" to 9, "[]" to 9, "192.168.1.20" to 0, "192.168.1.20" to -1, "192.168.1.20" to 65_536)) {
            assertFailsWith<TransportError.InvalidUrl>("$host:$port") { sender.send(payload, host, port) }
        }
        val tooLarge = Bytes.wrap(ByteArray(DatagramSocketSender.MAXIMUM_PAYLOAD_SIZE + 1))
        assertFailsWith<TransportError.InvalidUrl> { sender.send(tooLarge, "192.168.1.20", 9) }
        for (address in listOf("", "tv.local", "fe80::1", "192.168.1.256", "0x7f.0.0.1", "192.168.1.255 ", "[192.168.1.255]")) {
            assertFailsWith<TransportError.InvalidUrl>(address) { sender.sendBroadcast(payload, address, 9) }
        }
        assertFailsWith<TransportError.InvalidUrl> { sender.sendBroadcast(payload, "192.168.1.255", 0) }
        assertFailsWith<TransportError.InvalidUrl> { sender.sendBroadcast(payload, "192.168.1.255", 65_536) }
        assertFailsWith<TransportError.InvalidUrl> { sender.sendBroadcast(tooLarge, "192.168.1.255", 9) }
    }

    @Test
    fun broadcastsOnlyWhenAllowed() = runTest {
        val closed = DatagramSocketSender(interfaces = subnet)
        assertFalse(closed.directedBroadcastAllowed)
        assertNull(closed.directedBroadcastAddress("192.168.1.20"))
        assertFailsWith<TransportError.UnsupportedOnThisPlatform> { closed.sendBroadcast(payload, "192.168.1.255", 9) }
        val open = DatagramSocketSender(directedBroadcastAllowed = true, interfaces = subnet)
        assertEquals("192.168.1.255", open.directedBroadcastAddress("192.168.1.20"))
        for (host in listOf("10.0.0.5", "8.8.8.8", "127.0.0.1", "192.168.1.20 ", "tv.local", "fe80::1", "")) {
            assertNull(open.directedBroadcastAddress(host), host)
        }
        assertNull(DatagramSocketSender(directedBroadcastAllowed = true, interfaces = { emptyList() }).directedBroadcastAddress("192.168.1.20"))
    }

    /** Whatever the machine has: only non-loopback IPv4 subnets with a contiguous netmask. */
    @Test
    fun theSystemListsIpv4Subnets() {
        for (local in LocalInterfaces.SYSTEM.ipv4()) {
            assertNotEquals(127, local.address ushr 24)
            assertEquals(Ipv4Math.mask(Integer.bitCount(local.netmask)), local.netmask)
        }
    }

    @Test
    fun aFailedBindingFailsTheSend() = runTest {
        val failing = object : SocketBinding {
            override fun bind(socket: Socket) = Unit

            override fun bind(socket: DatagramSocket): Unit = throw SocketException("Binding socket to network 100 failed: EPERM")
        }
        val sender = DatagramSocketSender(directedBroadcastAllowed = true, sockets = failing)
        assertFailsWith<TransportError.ConnectionFailed> { sender.send(payload, "127.0.0.1", 9) }
        assertFailsWith<TransportError.ConnectionFailed> { sender.sendBroadcast(payload, "127.0.0.1", 9) }
    }

    /** A send that hangs (here in the binding; on a phone, a slow name lookup) ends after the timeout. */
    @Test
    fun aHungSendTimesOut() = runTest {
        val release = CountDownLatch(1)
        val hanging = object : SocketBinding {
            override fun bind(socket: Socket) = Unit

            override fun bind(socket: DatagramSocket) {
                release.await(10, TimeUnit.SECONDS)
            }
        }
        val sender = DatagramSocketSender(sockets = hanging, timeout = 200.milliseconds)
        try {
            val start = TimeSource.Monotonic.markNow()
            assertFailsWith<TransportError.TimedOut> { sender.send(payload, "127.0.0.1", 9) }
            assertTrue(start.elapsedNow() < 3.seconds, "took ${start.elapsedNow()}")
        } finally {
            release.countDown()
        }
    }

    @Nested
    @LoopbackIntegration
    inner class Loopback {
        @Test
        fun datagramsArrive() = runTest {
            DatagramSink().use { sink ->
                val sender = DatagramSocketSender()
                sender.send("magic".encodeUtf8(), "127.0.0.1", sink.port)
                sender.send("packet".encodeUtf8(), "127.0.0.1", sink.port)
                assertEquals(setOf("magic".encodeUtf8(), "packet".encodeUtf8()), sink.take(2).toSet())
                assertNull(sender.directedBroadcastAddress("192.168.1.20"))
            }
        }

        /** Every round's magic packet arrives by unicast, byte for byte. The sink stands in for the TV's ports 9 and 7. */
        @Test
        fun wakeOnLanSendsTheMagicPacketByUnicast() = runTest {
            DatagramSink().use { sink ->
                val mac = assertNotNull(MacAddress.parse("AA:BB:CC:DD:EE:FF"))
                val waker = WakeOnLanSender(datagrams = OnePortDatagrams(sink.port), interval = Duration.ZERO)
                val sent = waker.wake(mac, lastKnownIp = "127.0.0.1")
                val packet = WakeOnLan.magicPacket(mac)
                assertEquals(6, sent)
                assertEquals(102, packet.size)
                assertEquals(List(sent) { packet }, sink.take(sent))
            }
        }

        /**
         * Broadcast sockets (SO_BROADCAST) send to any IPv4 address: here the sink's, as no test can count
         * on a real broadcast reaching it. Every socket goes through the binding.
         */
        @Test
        fun broadcastAndNamedSendsArriveThroughTheBinding() = runTest {
            DatagramSink().use { sink ->
                val bound = AtomicInteger()
                val counting = object : SocketBinding {
                    override fun bind(socket: Socket) = Unit

                    override fun bind(socket: DatagramSocket) {
                        bound.incrementAndGet()
                    }
                }
                val sender = DatagramSocketSender(directedBroadcastAllowed = true, sockets = counting)
                sender.sendBroadcast("wake".encodeUtf8(), "127.0.0.1", sink.port)
                sender.send("named".encodeUtf8(), "localhost", sink.port)
                val largest = Bytes.wrap(ByteArray(DatagramSocketSender.MAXIMUM_PAYLOAD_SIZE) { it.toByte() })
                sender.send(largest, "[127.0.0.1]", sink.port)
                assertEquals(setOf("wake".encodeUtf8(), "named".encodeUtf8(), largest), sink.take(3).toSet())
                assertEquals(3, bound.get())
            }
        }
    }

    /** Sends every datagram to one port: the sink's, in place of the TV's. */
    private class OnePortDatagrams(private val port: Int) : DatagramSending {
        private val sender = DatagramSocketSender()

        override suspend fun send(payload: Bytes, host: String, port: Int) = sender.send(payload, host, this.port)
    }

    /** A UDP socket on a loopback port that keeps every datagram it receives. */
    private class DatagramSink : AutoCloseable {
        private val socket = DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
        private val received = LinkedBlockingQueue<Bytes>()
        private val reader = thread(isDaemon = true, name = "datagram-sink") {
            val buffer = ByteArray(65_535)
            while (true) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: IOException) {
                    break // closed
                }
                received.add(Bytes.wrap(packet.data.copyOfRange(packet.offset, packet.offset + packet.length)))
            }
        }

        val port: Int get() = socket.localPort

        /** The first [count] datagrams, waiting up to five seconds for them. */
        fun take(count: Int): List<Bytes> {
            val deadline = TimeSource.Monotonic.markNow() + 5.seconds
            val result = ArrayList<Bytes>()
            while (result.size < count) {
                val left = -deadline.elapsedNow()
                if (!left.isPositive()) break
                result += received.poll(left.inWholeMilliseconds.coerceAtLeast(1), TimeUnit.MILLISECONDS) ?: break
            }
            return result
        }

        override fun close() {
            socket.close()
            reader.join(TimeUnit.SECONDS.toMillis(5))
        }
    }
}
