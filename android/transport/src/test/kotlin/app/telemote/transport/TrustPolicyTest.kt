// Ported from ios/Packages/Transport/Tests/TransportTests/TrustPolicyTests.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import app.telemote.core.encodeUtf8
import java.net.URI
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import org.junit.jupiter.api.Test

class TrustPolicyTest {
    private val leaf = "tv certificate".encodeUtf8()
    private val otherLeaf = "another certificate".encodeUtf8()
    private val tofu = ServerTrust.TrustOnFirstUse(pinnedSha256 = null)

    @Test
    fun preflightRefusesTrustOnFirstUseForNamesAndPublicAddresses() {
        ServerTrust.System.preflight("api.example.com")
        tofu.preflight("192.168.1.20")
        tofu.preflight("fe80::1%en0")
        for (host in listOf("samsung.local", "8.8.8.8", "localhost", "")) {
            val error = assertFailsWith<TransportError>(host) { tofu.preflight(host) }
            assertEquals(TransportError.Tls(TofuFailure.UntrustedHost), error, host)
        }
    }

    @Test
    fun systemTrustNeverBypassesValidation() {
        assertEquals(TlsVerdict.SystemValidation, ServerTrust.System.verdict("192.168.1.20", leaf))
        assertEquals(TlsVerdict.SystemValidation, ServerTrust.System.verdict("api.example.com", null))
    }

    @Test
    fun firstUseAcceptsAndReportsTheCertificate() {
        val verdict = tofu.verdict("192.168.1.20", leaf)
        assertEquals(TlsVerdict.Accept(PeerCertificate(leaf)), verdict)
        assertEquals(Hashing.sha256(leaf), assertIs<TlsVerdict.Accept>(verdict).certificate.sha256)
    }

    @Test
    fun pinsAreEnforced() {
        val pinned = ServerTrust.TrustOnFirstUse(pinnedSha256 = Hashing.sha256(leaf))
        assertEquals(TlsVerdict.Accept(PeerCertificate(leaf)), pinned.verdict("10.0.0.7", leaf))
        assertEquals(
            TlsVerdict.Reject(TransportError.Tls(TofuFailure.CertificateChanged)),
            pinned.verdict("10.0.0.7", otherLeaf),
        )
        assertEquals(TlsVerdict.Reject(TransportError.Tls(TofuFailure.UntrustedHost)), pinned.verdict("203.0.113.9", leaf))
    }

    @Test
    fun aMissingCertificateFailsTheHandshake() {
        assertEquals(TlsVerdict.Reject(TransportError.TlsHandshakeFailed), tofu.verdict("192.168.1.20", null))
        assertEquals(TlsVerdict.Reject(TransportError.TlsHandshakeFailed), tofu.verdict("192.168.1.20", Bytes.EMPTY))
    }
}

class UrlEndpointTest {
    @Test
    fun webSocketUrls() {
        val cases = mapOf(
            "ws://192.168.1.20:8001/api/v2/channels/samsung.remote.control" to UrlEndpoint("192.168.1.20", 8_001, usesTls = false),
            "wss://192.168.1.20/api" to UrlEndpoint("192.168.1.20", 443, usesTls = true),
            "WS://10.0.0.2" to UrlEndpoint("10.0.0.2", 80, usesTls = false),
            "ws://[fe80::1]:3000/" to UrlEndpoint("fe80::1", 3_000, usesTls = false),
        )
        for ((text, expected) in cases) {
            assertEquals(expected, UrlEndpoint.webSocket(URI(text)), text)
        }
    }

    @Test
    fun httpUrls() {
        assertEquals(
            UrlEndpoint("192.168.1.30", 8_060, usesTls = false),
            UrlEndpoint.http(URI("http://192.168.1.30:8060/query/device-info")),
        )
        assertEquals(UrlEndpoint("api.example.com", 443, usesTls = true), UrlEndpoint.http(URI("HTTPS://api.example.com/v1/config")))
    }

    @Test
    fun refusedWebSocketUrls() {
        for (text in listOf("http://192.168.1.20/", "ftp://192.168.1.20/", "ws://192.168.1.20:0/", "file:///tmp/x")) {
            assertEquals(TransportError.InvalidUrl, assertFailsWith<TransportError>(text) { UrlEndpoint.webSocket(URI(text)) }, text)
        }
    }

    @Test
    fun refusedHttpUrls() {
        for (text in listOf("ws://192.168.1.20/", "mailto:tv@example.com", "http://192.168.1.20:0/")) {
            assertEquals(TransportError.InvalidUrl, assertFailsWith<TransportError>(text) { UrlEndpoint.http(URI(text)) }, text)
        }
    }
}
