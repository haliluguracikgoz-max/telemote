// Ported from ios/Packages/Transport/Tests/TransportTests/TransportContractTests.swift: the contract
// types (host addresses, trust on first use, Wake-on-LAN packets), case for case. HostAddressTest
// holds the Kotlin contract's own smoke tests.
package app.telemote.transport

import app.telemote.core.Bytes
import app.telemote.core.MacAddress
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class TransportContractTest {
    @Nested
    inner class HostAddresses {
        @ParameterizedTest(name = "{0}")
        @ValueSource(
            strings = [
                "10.0.0.5", "172.16.0.1", "172.31.255.254", "192.168.1.20", "169.254.10.1", "127.0.0.1",
                "fe80::1", "fe80::1%en0", "[fe80::abcd]", "fd12:3456:789a::1", "::1", "::ffff:192.168.0.10",
            ],
        )
        fun privateLiteralsAllowTofu(host: String) {
            assertTrue(HostAddress.isPrivateLiteral(host))
        }

        @ParameterizedTest(name = "\"{0}\"")
        @ValueSource(
            strings = [
                "8.8.8.8", "172.32.0.1", "172.15.255.255", "100.64.0.1", "192.169.0.1", "2001:4860:4860::8888",
                "::ffff:8.8.8.8", "samsung.local", "localhost", "", "192.168.1", "192.168.1.256", "192.168.01.1",
                "1:2:3:4:5:6:7:8:9", "fe80:::1", "::", "gggg::1",
            ],
        )
        fun everythingElseRefusesTofu(host: String) {
            assertFalse(HostAddress.isPrivateLiteral(host))
        }

        @Test
        fun parsesIpv6Forms() {
            assertEquals(List(15) { 0 } + 1, HostAddress.ipv6Bytes("::1"))
            assertEquals(16, HostAddress.ipv6Bytes("1:2:3:4:5:6:7:8")?.size)
            assertEquals(listOf(10, 0, 0, 1), HostAddress.ipv6Bytes("::ffff:10.0.0.1")?.takeLast(4))
            assertNull(HostAddress.ipv6Bytes("1::2::3"))
            assertNull(HostAddress.ipv6Bytes("12345::1"))
            val uppercase = HostAddress.ipv6Bytes("FE80::ABCD")
            assertEquals(listOf(0xFE, 0x80), uppercase?.take(2))
            assertEquals(listOf(0xAB, 0xCD), uppercase?.takeLast(2))
        }

        /** A group is 1 to 4 ASCII hex digits, nothing else: no sign, no whitespace, no fifth digit. */
        @ParameterizedTest(name = "\"{0}\"")
        @ValueSource(
            strings = [
                "fe80::+1", "fe80::-1", "fe80::-0", "fe80:: 1", "fe80::1 ", "fe80::12345", "+fe8::1",
                "1:2:3:4:5:6:7:+8", "[fe80::+1]", "fe80::+1%en0", "fe80::１",
            ],
        )
        fun rejectsGroupsThatAreNotOneToFourHexDigits(host: String) {
            assertNull(HostAddress.ipv6Bytes(host))
            assertFalse(HostAddress.isPrivateLiteral(host))
        }
    }

    @Nested
    inner class TrustOnFirstUse {
        private val fingerprint = Bytes.wrap(ByteArray(32) { 0xAB.toByte() })
        private val other = Bytes.wrap(ByteArray(32) { 0xCD.toByte() })

        @Test
        fun firstUsePinsTheCertificate() {
            val decision = ServerTrust.TrustOnFirstUse(pinnedSha256 = null).evaluate("192.168.1.20", fingerprint)
            assertEquals(TrustDecision.TrustAndPin(fingerprint), decision)
        }

        @Test
        fun matchingPinIsTrusted() {
            val trust = ServerTrust.TrustOnFirstUse(pinnedSha256 = fingerprint)
            assertEquals(TrustDecision.Trust, trust.evaluate("192.168.1.20", fingerprint))
        }

        @Test
        fun changedCertificateIsRejected() {
            val trust = ServerTrust.TrustOnFirstUse(pinnedSha256 = fingerprint)
            assertEquals(TrustDecision.Reject(TofuFailure.CertificateChanged), trust.evaluate("192.168.1.20", other))
        }

        @Test
        fun publicHostsNeverGetTofu() {
            val trust = ServerTrust.TrustOnFirstUse(pinnedSha256 = null)
            assertEquals(TrustDecision.Reject(TofuFailure.UntrustedHost), trust.evaluate("8.8.8.8", fingerprint))
            assertEquals(TrustDecision.Reject(TofuFailure.UntrustedHost), trust.evaluate("tv.example.com", fingerprint))
        }
    }

    @Test
    fun magicPacketLayout() {
        val mac = assertNotNull(MacAddress.parse("01:23:45:67:89:ab"))
        val packet = WakeOnLan.magicPacket(mac)
        assertEquals(102, packet.size)
        assertTrue((0 until 6).all { packet.unsigned(it) == 0xFF })
        assertEquals(Bytes.wrap(mac.bytes), packet.copyOfRange(96, 102))
    }
}
