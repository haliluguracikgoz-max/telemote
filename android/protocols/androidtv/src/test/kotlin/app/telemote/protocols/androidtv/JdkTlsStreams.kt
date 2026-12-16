package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import app.telemote.transport.ClientIdentity
import app.telemote.transport.ClientIdentityProviding
import app.telemote.transport.PeerCertificate
import app.telemote.transport.StreamConnecting
import app.telemote.transport.StreamConnection
import app.telemote.transport.StreamRequest
import app.telemote.transport.TransportError
import app.telemote.transport.TrustDecision
import app.telemote.transport.testing.Fixtures
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * Blocking JDK TLS streams for the mock TV tests, the way `RokuEcpIntegrationTest` uses a JDK HTTP
 * client: a stand-in for the JVM stream connector of `:transport` until it is committed. It presents
 * the request's [PemClientIdentity] and applies the request's TOFU policy to the server's leaf
 * certificate ([ServerTrust.evaluate][app.telemote.transport.ServerTrust.evaluate]).
 */
internal class JdkTlsStreamConnector : StreamConnecting {
    override suspend fun connect(request: StreamRequest): StreamConnection = withContext(Dispatchers.IO) {
        val trust = request.tls ?: throw TransportError.UnsupportedOnThisPlatform
        val identity = request.clientIdentity as? PemClientIdentity
        val serverTrust = RecordingTrustManager()
        val context = SSLContext.getInstance("TLS")
        context.init(identity?.let { arrayOf(it.keyManager) }, arrayOf(serverTrust), null)
        val timeout = request.connectTimeout.inWholeMilliseconds.toInt()
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(request.host, request.port), timeout)
        } catch (_: ConnectException) {
            socket.close()
            throw TransportError.ConnectionRefused
        } catch (_: SocketTimeoutException) {
            socket.close()
            throw TransportError.TimedOut
        } catch (_: IOException) {
            socket.close()
            throw TransportError.ConnectionFailed
        }
        val secure = try {
            (context.socketFactory.createSocket(socket, request.host, request.port, true) as SSLSocket).apply {
                soTimeout = timeout
                startHandshake()
                soTimeout = 0
            }
        } catch (_: SSLHandshakeException) {
            socket.close()
            throw TransportError.TlsHandshakeFailed
        } catch (_: IOException) {
            socket.close()
            throw TransportError.Closed
        }
        val der = serverTrust.presented?.encoded ?: run {
            secure.close()
            throw TransportError.TlsHandshakeFailed
        }
        val certificate = PeerCertificate(der = Bytes.wrap(der), sha256 = Bytes.wrap(sha256(der)))
        val decision = trust.evaluate(request.host, certificate.sha256)
        if (decision is TrustDecision.Reject) {
            secure.close()
            throw TransportError.Tls(decision.failure)
        }
        JdkStreamConnection(secure, certificate)
    }

    private companion object {
        fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)
    }
}

private class JdkStreamConnection(
    private val socket: SSLSocket,
    override val peerCertificate: PeerCertificate,
) : StreamConnection {
    override val incoming: Flow<Bytes> = flow {
        val input = socket.inputStream
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val count = try {
                input.read(buffer)
            } catch (error: SSLException) {
                // A fatal alert from the server: TLS 1.3 sends it after the client's handshake ended.
                throw if (error.message.orEmpty().contains("fatal alert")) TransportError.TlsHandshakeFailed else TransportError.Closed
            } catch (_: IOException) {
                throw TransportError.Closed
            }
            if (count < 0) break
            if (count > 0) emit(Bytes.wrap(buffer.copyOf(count)))
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun send(data: Bytes) {
        withContext(Dispatchers.IO) {
            try {
                socket.outputStream.write(data.toByteArray())
                socket.outputStream.flush()
            } catch (_: IOException) {
                throw TransportError.Closed
            }
        }
    }

    override suspend fun close() {
        withContext(NonCancellable + Dispatchers.IO) {
            try {
                socket.close()
            } catch (_: IOException) {
                // Already closed.
            }
        }
    }

    private companion object {
        const val BUFFER_SIZE = 16 * 1024
    }
}

/** Accepts any server certificate and keeps the leaf: the TOFU check runs after the handshake. */
private class RecordingTrustManager : X509ExtendedTrustManager() {
    @Volatile
    var presented: X509Certificate? = null
        private set

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        presented = chain?.firstOrNull() ?: throw CertificateException("no server certificate")
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
        checkServerTrusted(chain, authType)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
        checkServerTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit =
        throw CertificateException("client only")

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?): Unit =
        throw CertificateException("client only")

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?): Unit =
        throw CertificateException("client only")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/** A mock TV client identity: a TEST-ONLY certificate and key from `tools/mock-tvs/androidtv/certs`. */
internal class PemClientIdentity(private val certificate: X509Certificate, privateKey: PrivateKey) : ClientIdentity {
    override val certificateDer: Bytes = Bytes.wrap(certificate.encoded)

    /** Always presents this certificate, whatever issuers the server asks for. */
    val keyManager: X509ExtendedKeyManager = object : X509ExtendedKeyManager() {
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS

        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) =
            ALIAS

        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)

        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null

        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

        override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
            if (alias == ALIAS) arrayOf(certificate) else null

        override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == ALIAS) privateKey else null
    }

    companion object {
        private const val ALIAS = "client"

        /** Loads `<prefix>.cert.pem` and `<prefix>.TEST-ONLY.key.pem` (PKCS #8), relative to the repository. */
        fun load(prefix: String): PemClientIdentity {
            val der = Fixtures.pemCertificate("$prefix.cert.pem").toByteArray()
            val certificate = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
            val keyPem = Fixtures.string("$prefix.TEST-ONLY.key.pem")
            val keyBase64 = keyPem.lines().filterNot { it.startsWith("-----") }.joinToString("")
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(keyBase64)))
            return PemClientIdentity(certificate, key)
        }
    }
}

/** Hands out one TEST-ONLY identity under every label, and records deletions. */
internal class PemClientIdentityProvider(prefix: String) : ClientIdentityProviding {
    private val identity = PemClientIdentity.load(prefix)
    private val lock = Any()
    private val deleted = ArrayList<String>()

    val deletedLabels: List<String> get() = synchronized(lock) { deleted.toList() }

    override suspend fun identity(label: String, commonName: String): ClientIdentity = identity

    override suspend fun deleteIdentity(label: String) {
        synchronized(lock) { deleted.add(label) }
    }
}
