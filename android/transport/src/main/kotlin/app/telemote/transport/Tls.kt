// Ported from the TLS parts of ios/Packages/Transport/Sources/Transport/Apple/NetworkSupport.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager

/** What a TLS handshake saw: the leaf certificate it accepted, or why it refused the server. */
internal class TlsHandshakeRecord {
    @Volatile
    var accepted: PeerCertificate? = null

    @Volatile
    var rejection: TransportError? = null
}

/**
 * TLS client settings for one connection. [ServerTrust.System] keeps the platform's chain and host
 * name validation. Trust on first use replaces it, for this connection only, with a pin check on the
 * leaf certificate ([ServerTrust.verdict]); callers run [ServerTrust.preflight] first, so it only
 * applies to private IP literals. Each setup has its own [SSLContext]: no session is resumed, so
 * every handshake shows its certificate to the trust check.
 */
internal class TlsClientSetup(
    val trust: ServerTrust,
    val host: String,
    val port: Int,
    keyManager: X509KeyManager?,
    val record: TlsHandshakeRecord,
) {
    val trustManager: X509TrustManager = when (trust) {
        ServerTrust.System -> SystemTrust.manager
        is ServerTrust.TrustOnFirstUse -> TofuTrustManager(trust, host, record)
    }

    val context: SSLContext = SSLContext.getInstance("TLS").apply {
        init(keyManager?.let { arrayOf(it) }, arrayOf(trustManager), null)
    }

    /**
     * Applies TLS 1.2 or later to a new client socket and, for system trust, the platform's host name
     * check (endpoint identification), which runs inside the handshake.
     */
    fun configure(socket: SSLSocket) {
        val protocols = socket.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }
        if (protocols.isNotEmpty()) socket.enabledProtocols = protocols.toTypedArray()
        if (trust == ServerTrust.System) {
            socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        }
    }

    /**
     * Wraps the connected [socket] in TLS and completes the handshake, waiting at most
     * [timeoutMillis] for each read (0: no limit). Records the server's certificate.
     */
    fun handshake(socket: Socket, timeoutMillis: Int): SSLSocket {
        val secure = context.socketFactory.createSocket(socket, host, port, true) as SSLSocket
        configure(secure)
        val readTimeout = socket.soTimeout
        secure.soTimeout = timeoutMillis
        secure.startHandshake()
        secure.soTimeout = readTimeout
        if (record.accepted == null) {
            record.accepted = leafCertificate(secure)
        }
        return secure
    }

    companion object {
        /** The leaf certificate [socket]'s peer presented, or null. */
        fun leafCertificate(socket: SSLSocket): PeerCertificate? {
            val leaf = runCatching { socket.session.peerCertificates.firstOrNull() }.getOrNull() ?: return null
            val der = runCatching { leaf.encoded }.getOrNull() ?: return null
            return PeerCertificate(Bytes.wrap(der))
        }
    }
}

/** The platform's default trust manager (Android: the network security config's trust anchors). */
internal object SystemTrust {
    val manager: X509TrustManager by lazy {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }
}

/**
 * Trust on first use for one connection: accepts the leaf certificate whose SHA-256 matches the pin,
 * or any leaf without a pin, and records what it decided. It is an [X509ExtendedTrustManager], so the
 * platform adds no checks of its own (host names, algorithm constraints) to the pin check.
 */
internal class TofuTrustManager(
    private val trust: ServerTrust.TrustOnFirstUse,
    private val host: String,
    private val record: TlsHandshakeRecord,
) : X509ExtendedTrustManager() {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        check(chain)
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {
        check(chain)
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
        check(chain)
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("a client does not check client certificates")
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {
        throw CertificateException("a client does not check client certificates")
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
        throw CertificateException("a client does not check client certificates")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    private fun check(chain: Array<out X509Certificate>?) {
        val leaf = chain?.firstOrNull()?.let { certificate ->
            runCatching { Bytes.wrap(certificate.encoded) }.getOrNull()
        }
        when (val verdict = trust.verdict(host, leaf)) {
            is TlsVerdict.Accept -> record.accepted = verdict.certificate
            is TlsVerdict.Reject -> {
                record.rejection = verdict.error
                throw CertificateException("the server certificate was rejected")
            }
            TlsVerdict.SystemValidation -> throw CertificateException("unexpected system validation")
        }
    }
}
