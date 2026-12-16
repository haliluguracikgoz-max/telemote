package app.telemote.transport

import app.telemote.core.Bytes
import app.telemote.core.MacAddress
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class HostAddressTest {
    @Test
    fun ipv4LiteralsAreStrict() {
        assertEquals(listOf(192, 168, 1, 20), HostAddress.ipv4Octets("192.168.1.20"))
        listOf("192.168.01.20", "192.168.1", "256.1.1.1", "+1.1.1.1", " 1.1.1.1", "1.1.1.1.", "0x1.1.1.1").forEach {
            assertNull(HostAddress.ipv4Octets(it), it)
        }
    }

    @Test
    fun ipv6LiteralsParseCompressionTailsAndZones() {
        assertEquals(List(15) { 0 } + 1, HostAddress.ipv6Bytes("::1"))
        assertEquals(16, HostAddress.ipv6Bytes("[fe80::1%wlan0]")?.size)
        assertEquals(listOf(192, 168, 0, 1), HostAddress.ipv6Bytes("::ffff:192.168.0.1")?.subList(12, 16))
        listOf("1::2::3", "12345::1", "fe80::1%", "fe80::1%4a", ":::", "1:2:3:4:5:6:7:8:9", "+1::2").forEach {
            assertNull(HostAddress.ipv6Bytes(it), it)
        }
    }

    @Test
    fun onlyPrivateLiteralsQualifyForTrustOnFirstUse() {
        listOf("10.0.0.5", "172.16.4.4", "172.31.255.255", "192.168.1.1", "169.254.3.3", "127.0.0.1", "fe80::1", "fd00::7", "::ffff:10.1.1.1")
            .forEach { assertTrue(HostAddress.isPrivateLiteral(it), it) }
        listOf("8.8.8.8", "172.32.0.1", "tv.local", "2001:db8::1", "::ffff:8.8.8.8").forEach {
            assertFalse(HostAddress.isPrivateLiteral(it), it)
        }
    }

    @Test
    fun trustOnFirstUsePinsThenRejectsAChangedCertificate() {
        val first = Bytes.of(1, 2, 3)
        val tofu = ServerTrust.TrustOnFirstUse(pinnedSha256 = null)
        assertEquals(TrustDecision.TrustAndPin(first), tofu.evaluate("192.168.1.9", first))
        val pinned = ServerTrust.TrustOnFirstUse(pinnedSha256 = first)
        assertEquals(TrustDecision.Trust, pinned.evaluate("192.168.1.9", Bytes.of(1, 2, 3)))
        assertEquals(TrustDecision.Reject(TofuFailure.CertificateChanged), pinned.evaluate("192.168.1.9", Bytes.of(9)))
        assertEquals(TrustDecision.Reject(TofuFailure.UntrustedHost), tofu.evaluate("example.com", first))
    }

    @Test
    fun magicPacketIsSixFfThenSixteenAddresses() {
        val mac = MacAddress.parse("01:02:03:04:05:06")!!
        val packet = WakeOnLan.magicPacket(mac)
        assertEquals(102, packet.size)
        assertEquals(0xFF, packet.unsigned(5))
        assertEquals(0x01, packet.unsigned(6))
        assertEquals(0x06, packet.unsigned(101))
    }
}
