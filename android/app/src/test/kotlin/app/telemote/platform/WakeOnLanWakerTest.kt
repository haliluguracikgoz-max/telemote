package app.telemote.platform

import app.telemote.core.MacAddress
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.transport.TransportError
import app.telemote.transport.testing.FakeDatagramSender
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Wake TV": the magic packet goes to the TV's last address. */
class WakeOnLanWakerTest {
    private val mac = MacAddress.parse("AA:BB:CC:DD:EE:FF")

    @Test
    fun sendsTheMagicPacketToTheTvsLastAddress() = runTest {
        val datagrams = FakeDatagramSender()

        WakeOnLanWaker(datagrams, rounds = 1).wake(tv(host = "192.168.1.20"))

        assertTrue(datagrams.sent.isNotEmpty())
        assertTrue(datagrams.sent.all { it.host == "192.168.1.20" })
        val payload = datagrams.sent.first().payload.toByteArray()
        // Six 0xFF bytes, then the MAC address sixteen times.
        assertEquals(6 + 16 * 6, payload.size)
        assertTrue(payload.take(6).all { it == 0xFF.toByte() })
    }

    @Test
    fun aTvWhoseAddressChangedIsWokenThroughItsSubnet() = runTest {
        val datagrams = FakeDatagramSender(broadcastAddresses = mapOf("192.168.1.20" to "192.168.1.255"))

        WakeOnLanWaker(datagrams, rounds = 1).wake(tv(host = "192.168.1.20"))

        assertTrue(datagrams.broadcasts.isNotEmpty())
        assertTrue(datagrams.broadcasts.all { it.host == "192.168.1.255" })
    }

    @Test
    fun aTvWithoutAMacAddressCannotBeWoken() = runTest {
        val datagrams = FakeDatagramSender()

        val error = runCatching { WakeOnLanWaker(datagrams).wake(tv(host = "192.168.1.20", mac = null)) }.exceptionOrNull()

        assertEquals(TVError.Unsupported, error)
        assertTrue(datagrams.sent.isEmpty())
    }

    @Test
    fun aTvWithoutAnAddressCannotBeWoken() = runTest {
        val error = runCatching { WakeOnLanWaker(FakeDatagramSender()).wake(tv(host = "")) }.exceptionOrNull()

        assertEquals(TVError.Unsupported, error)
    }

    @Test
    fun aWakeWithoutASinglePacketSentReportsTheFirstError() = runTest {
        val datagrams = FakeDatagramSender(failure = TransportError.ConnectionRefused)

        val error = runCatching { WakeOnLanWaker(datagrams, rounds = 1).wake(tv(host = "192.168.1.20")) }.exceptionOrNull()

        assertEquals(TransportError.ConnectionRefused, error)
    }

    private fun tv(host: String, mac: MacAddress? = this.mac) =
        TVDevice(tvProtocol = TVProtocol.SamsungTizen, name = "Living room", host = host, macAddress = mac)
}
