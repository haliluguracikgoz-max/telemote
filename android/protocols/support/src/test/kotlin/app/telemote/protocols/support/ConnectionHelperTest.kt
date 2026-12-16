package app.telemote.protocols.support

import app.telemote.core.TVError
import app.telemote.transport.TofuFailure
import app.telemote.transport.TransportError
import java.io.IOException
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Ported from the "Error mapping" suite of ProtocolSupportTests/ConnectionHelperTests.swift. */
class ErrorMappingTest {
    @Test
    fun mapsTransportErrors() {
        assertEquals(TVError.ConnectionRefused, TransportError.ConnectionRefused.toTVError())
        assertEquals(TVError.TimedOut, TransportError.TimedOut.toTVError())
        assertEquals(TVError.Unreachable, TransportError.Closed.toTVError())
        assertEquals(TVError.CertificateChanged, TransportError.Tls(TofuFailure.CertificateChanged).toTVError())
        assertEquals(TVError.UntrustedHost, TransportError.Tls(TofuFailure.UntrustedHost).toTVError())
        assertEquals(TVError.Unsupported, TransportError.UnsupportedOnThisPlatform.toTVError())
        val asThrowable: Throwable = TransportError.ResponseTooLarge
        assertEquals(TVError.ProtocolViolation("Response too large"), asThrowable.toTVError())
    }

    @Test
    fun keepsTVErrorsAndCancellation() {
        assertEquals(TVError.PairingRejected, TVError.PairingRejected.toTVError())
        assertEquals(TVError.Cancelled, CancellationException("stop").toTVError())
        assertEquals(TVError.Unreachable, IOException("reset").toTVError())
    }

    @Test
    fun anExpiredTimeoutIsATimeout() = runTest {
        val timeout = runCatching { withTimeout(1.seconds) { delay(2.seconds) } }.exceptionOrNull()
        assertNotNull(timeout)
        assertEquals(TVError.TimedOut, timeout.toTVError())
        val mapped = assertFailsWith<TVError> { mapTVErrors { withTimeout(1.seconds) { delay(2.seconds) } } }
        assertEquals(TVError.TimedOut, mapped)
    }

    @Test
    fun decodingFailuresAreProtocolViolations() {
        assertEquals(TVError.ProtocolViolation("Undecodable message"), SerializationException("bad").toTVError())
        assertEquals(TVError.ProtocolViolation("Undecodable message"), IllegalArgumentException("bad").toTVError())
    }

    @Test
    fun mapTVErrorsMapsFailuresAndKeepsCancellation() = runTest {
        assertEquals(TVError.Unreachable, assertFailsWith<TVError> { mapTVErrors { throw TransportError.Closed } })
        assertEquals(5, mapTVErrors { 5 })
        assertFailsWith<CancellationException> { mapTVErrors { throw CancellationException("stop") } }
    }
}

/** Ported from the "Endpoint URLs" suite of ProtocolSupportTests/ConnectionHelperTests.swift. */
class EndpointUrlTest {
    @Test
    fun buildsIPv4Urls() {
        val url = EndpointUrl.make(
            scheme = "wss",
            host = "192.168.1.20",
            port = 8_002,
            path = "/api/v2/channels/samsung.remote.control",
        )
        assertEquals("wss://192.168.1.20:8002/api/v2/channels/samsung.remote.control", url.toString())
    }

    @Test
    fun bracketsIPv6Literals() {
        val url = EndpointUrl.make(scheme = "http", host = "fd00::1", port = 8_060, path = "/query/device-info")
        assertEquals("http://[fd00::1]:8060/query/device-info", url.toString())
        assertEquals("[fd00::1]", EndpointUrl.authority(host = "[fd00::1]", port = null))
    }

    @Test
    fun escapesIPv6Zones() {
        assertEquals("[fe80::1%25wlan0]:3000", EndpointUrl.authority(host = "fe80::1%wlan0", port = 3_000))
        assertEquals("[fe80::1%25wlan0]", EndpointUrl.authority(host = "[fe80::1%25wlan0]", port = null))
        EndpointUrl.make(scheme = "ws", host = "fe80::1%wlan0", port = 3_000)
    }

    @Test
    fun encodesQueryItems() {
        val url = EndpointUrl.make(
            scheme = "wss",
            host = "10.0.0.2",
            port = 8_002,
            path = "/api/v2/channels/samsung.remote.control",
            query = listOf("name" to "VGVsZW1vdGU=", "token" to null),
        )
        assertEquals("name=VGVsZW1vdGU=&token", url?.rawQuery)
        val escaped = EndpointUrl.make(scheme = "http", host = "10.0.0.2", query = listOf("q" to "a+b&c d/é"))
        assertEquals("q=a%2Bb%26c%20d/%C3%A9", escaped?.rawQuery)
        assertEquals("q=a+b&c d/é", escaped?.query)
    }

    @ParameterizedTest
    @ValueSource(strings = ["evil.com/x", "a@b", "", "tv local", "[::1", "1.2.3.4:80", "fe80::1%", "fe80::1%e/n"])
    fun rejectsInvalidHosts(host: String) {
        assertNull(EndpointUrl.make(scheme = "http", host = host, port = 80))
    }

    @Test
    fun rejectsInvalidPortsSchemesAndPaths() {
        assertNull(EndpointUrl.authority(host = "10.0.0.1", port = 0))
        assertNull(EndpointUrl.authority(host = "10.0.0.1", port = 70_000))
        assertNull(EndpointUrl.make(scheme = "1ws", host = "10.0.0.1"))
        assertNull(EndpointUrl.make(scheme = "ws", host = "10.0.0.1", path = "no-slash"))
        assertEquals("ws://tv.local", EndpointUrl.make(scheme = "ws", host = "tv.local").toString())
    }

    /**
     * A saved host may be damaged: whatever URL comes out of a random host keeps the scheme, port
     * and path it was given, with no user info, query or fragment slipped in through the host.
     */
    @Test
    fun randomHostsStayInsideTheAuthority() {
        val random = Random(0xE4D0001)
        val alphabet = "abcXYZ019-.:%[]/@?#&= é"
        var built = 0
        repeat(4_000) {
            val host = String(CharArray(random.nextInt(0, 25)) { alphabet[random.nextInt(alphabet.length)] })
            val port = if (random.nextBoolean()) null else random.nextInt(-1, 70_001)
            val url = EndpointUrl.make(scheme = "http", host = host, port = port, path = "/x") ?: return@repeat
            built += 1
            assertEquals("http", url.scheme, host)
            assertNull(url.userInfo, host)
            assertEquals("/x", url.path, host)
            assertNull(url.query, host)
            assertNull(url.fragment, host)
            assertEquals(port ?: -1, url.port, host)
        }
        assertTrue(built > 50, "$built")
    }
}
