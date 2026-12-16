// Ported from ios/Packages/Transport/Tests/TransportTests/WakeOnLANTests.swift.
package app.telemote.transport

import app.telemote.core.MacAddress
import app.telemote.transport.testing.FakeDatagramSender
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class WakeOnLanSenderTest {
    private val mac = assertNotNull(MacAddress.parse("AA:BB:CC:DD:EE:FF"))

    @Test
    fun unicastsToEveryPortEachRound() = runTest {
        val datagrams = FakeDatagramSender()
        val sender = WakeOnLanSender(datagrams = datagrams, pause = {})
        val sent = sender.wake(mac, lastKnownIp = "192.168.1.20")
        assertEquals(6, sent)
        assertEquals(listOf(9, 7, 9, 7, 9, 7), datagrams.sent.map { it.port })
        val packet = WakeOnLan.magicPacket(mac)
        assertTrue(datagrams.sent.all { it.host == "192.168.1.20" && it.payload == packet })
        assertEquals(emptyList(), datagrams.broadcasts)
    }

    @Test
    fun alsoBroadcastsWhenTheSenderMay() = runTest {
        val datagrams = FakeDatagramSender(broadcastAddresses = mapOf("192.168.1.20" to "192.168.1.255"))
        val sent = WakeOnLanSender(datagrams = datagrams, rounds = 1).wake(mac, lastKnownIp = "192.168.1.20")
        assertEquals(4, sent)
        assertEquals(listOf(9, 7), datagrams.sent.map { it.port })
        assertEquals(listOf("192.168.1.255", "192.168.1.255"), datagrams.broadcasts.map { it.host })
        assertEquals(listOf(9, 7), datagrams.broadcasts.map { it.port })
    }

    @Test
    fun failsOnlyWhenNothingWentOut() = runTest {
        val datagrams = FakeDatagramSender(failure = TransportError.ConnectionFailed)
        val sender = WakeOnLanSender(datagrams = datagrams, pause = {})
        assertFailsWith<TransportError.ConnectionFailed> { sender.wake(mac, lastKnownIp = "192.168.1.20") }
        assertEquals(1, WakeOnLanSender(datagrams = datagrams, rounds = 0).rounds)
        assertEquals(Duration.ZERO, WakeOnLanSender(datagrams = datagrams, interval = (-1).seconds).interval)
    }

    @Test
    fun aPartlyFailingSenderStillCounts() = runTest {
        var calls = 0
        val flaky = object : DatagramSending {
            override suspend fun send(payload: app.telemote.core.Bytes, host: String, port: Int) {
                calls += 1
                if (port == 9) throw TransportError.ConnectionFailed
            }
        }
        assertEquals(3, WakeOnLanSender(datagrams = flaky, pause = {}).wake(mac, lastKnownIp = "192.168.1.20"))
        assertEquals(6, calls)
    }

    @Test
    fun pausesBetweenRounds() = runTest {
        val pauses = mutableListOf<Duration>()
        val sender = WakeOnLanSender(datagrams = FakeDatagramSender(), rounds = 3, pause = { pauses.add(it) })
        sender.wake(mac, lastKnownIp = "192.168.1.20")
        assertEquals(listOf(100.milliseconds, 100.milliseconds), pauses)
    }

    @Test
    fun theDefaultPauseRunsOnVirtualTime() = runTest {
        val start = testScheduler.timeSource.markNow()
        WakeOnLanSender(datagrams = FakeDatagramSender()).wake(mac, lastKnownIp = "192.168.1.20")
        assertEquals(200.milliseconds, start.elapsedNow())
    }

    @Test
    fun aCancelledPauseStopsTheWake() = runTest {
        val datagrams = FakeDatagramSender()
        val sender = WakeOnLanSender(datagrams = datagrams, pause = { throw CancellationException("stopped") })
        assertFailsWith<CancellationException> { sender.wake(mac, lastKnownIp = "192.168.1.20") }
        assertEquals(2, datagrams.sent.size)
    }
}

class DirectedBroadcastTest {
    @Test
    fun broadcastAddresses() {
        val cases = listOf(
            Triple("192.168.1.10", "255.255.255.0", "192.168.1.255"),
            Triple("10.1.2.3", "255.0.0.0", "10.255.255.255"),
            Triple("172.16.5.9", "255.255.240.0", "172.16.15.255"),
            Triple("192.168.1.9", "255.255.255.252", "192.168.1.11"),
        )
        for ((address, netmask, broadcast) in cases) {
            val parsed = assertNotNull(Ipv4InterfaceAddress.parse(address, netmask), address)
            assertEquals(broadcast, parsed.broadcastAddress, address)
            assertTrue(parsed.contains(Ipv4Math.text(parsed.address)), address)
            assertTrue(parsed.contains(broadcast), address)
        }
    }

    @Test
    fun netmasksWithoutABroadcast() {
        for (netmask in listOf("255.255.255.254", "255.255.255.255", "254.0.0.0", "255.0.255.0", "0.0.0.0")) {
            val parsed = assertNotNull(Ipv4InterfaceAddress.parse("192.168.1.10", netmask), netmask)
            assertNull(parsed.broadcastAddress, netmask)
        }
    }

    @Test
    fun picksTheSubnetOfTheTv() {
        val interfaces = listOf(
            "192.168.1.10" to "255.255.255.0",
            "10.0.0.5" to "255.0.0.0",
            "8.8.8.1" to "255.255.255.0",
            "127.0.0.1" to "255.0.0.0",
        ).map { (address, netmask) -> assertNotNull(Ipv4InterfaceAddress.parse(address, netmask)) }
        assertEquals("192.168.1.255", DirectedBroadcast.address("192.168.1.20", interfaces))
        assertEquals("10.255.255.255", DirectedBroadcast.address("10.20.30.40", interfaces))
        assertNull(DirectedBroadcast.address("172.16.0.5", interfaces))
        assertNull(DirectedBroadcast.address("8.8.8.8", interfaces))
        assertNull(DirectedBroadcast.address("127.0.0.2", interfaces))
        assertNull(DirectedBroadcast.address("fe80::1", interfaces))
        assertNull(DirectedBroadcast.address("samsung.local", interfaces))
    }

    @Test
    fun dottedQuadConversions() {
        assertEquals(0xC0A8_01FF.toInt(), Ipv4Math.value("192.168.1.255"))
        assertEquals("192.168.1.255", Ipv4Math.text(0xC0A8_01FF.toInt()))
        assertNull(Ipv4Math.value("192.168.1"))
        assertEquals(0, Ipv4Math.mask(0))
        assertEquals(0xFFFF_FF00.toInt(), Ipv4Math.mask(24))
        assertEquals(-1, Ipv4Math.mask(32))
        assertNull(Ipv4InterfaceAddress.parse("192.168.1.300", "255.255.255.0"))
        assertEquals("Ipv4InterfaceAddress(192.168.1.10/255.255.255.0)", Ipv4InterfaceAddress.parse("192.168.1.10", "255.255.255.0").toString())
    }
}
