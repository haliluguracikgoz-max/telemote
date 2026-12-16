// Ported from ios/Packages/Transport/Sources/Transport/TrustPolicy.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import java.net.URI
import java.util.Locale

/** What a TLS handshake does with the certificate the server presents. */
sealed interface TlsVerdict {
    /** The platform validates the chain and the host name as usual ([ServerTrust.System]). */
    data object SystemValidation : TlsVerdict

    /** Accept this leaf certificate: it matches the pin, or there is no pin yet (TOFU). */
    data class Accept(val certificate: PeerCertificate) : TlsVerdict

    /** Abort the handshake with this error. */
    data class Reject(val error: TransportError) : TlsVerdict
}

/**
 * Fails before any packet is sent when the policy cannot apply to [host]: trust on first use is only
 * for private IP literals (RFC 1918, loopback, link-local, ULA), never a host name.
 */
fun ServerTrust.preflight(host: String) {
    if (this is ServerTrust.TrustOnFirstUse && !HostAddress.isPrivateLiteral(host)) {
        throw TransportError.Tls(TofuFailure.UntrustedHost)
    }
}

/**
 * The verdict for the leaf certificate [leafDer] that [host] presented. The system policy never
 * bypasses platform validation; TOFU accepts only a self-consistent pin match.
 */
fun ServerTrust.verdict(host: String, leafDer: Bytes?): TlsVerdict = when (this) {
    ServerTrust.System -> TlsVerdict.SystemValidation
    is ServerTrust.TrustOnFirstUse -> {
        if (leafDer == null || leafDer.isEmpty()) {
            TlsVerdict.Reject(TransportError.TlsHandshakeFailed)
        } else {
            val certificate = PeerCertificate(leafDer)
            when (val decision = evaluate(host, certificate.sha256)) {
                TrustDecision.Trust, is TrustDecision.TrustAndPin -> TlsVerdict.Accept(certificate)
                is TrustDecision.Reject -> TlsVerdict.Reject(TransportError.Tls(decision.failure))
            }
        }
    }
}

/** Host, port and TLS flag of a `ws`, `wss`, `http` or `https` URL. */
data class UrlEndpoint(val host: String, val port: Int, val usesTls: Boolean) {
    companion object {
        /** Throws [TransportError.InvalidUrl] unless [url] is a `ws` or `wss` URL with a host. */
        fun webSocket(url: URI): UrlEndpoint = make(url, plain = "ws", secure = "wss")

        /** Throws [TransportError.InvalidUrl] unless [url] is an `http` or `https` URL with a host. */
        fun http(url: URI): UrlEndpoint = make(url, plain = "http", secure = "https")

        private fun make(url: URI, plain: String, secure: String): UrlEndpoint {
            val scheme = url.scheme?.lowercase(Locale.ROOT)
            if (scheme != plain && scheme != secure) throw TransportError.InvalidUrl
            var host = url.host ?: throw TransportError.InvalidUrl
            if (host.length >= 2 && host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length - 1)
            }
            if (host.isEmpty()) throw TransportError.InvalidUrl
            val usesTls = scheme == secure
            val port = when (val explicit = url.port) {
                -1 -> if (usesTls) 443 else 80
                in 1..65_535 -> explicit
                else -> throw TransportError.InvalidUrl
            }
            return UrlEndpoint(host, port, usesTls)
        }
    }
}
