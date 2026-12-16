package app.telemote.protocols.lg

import app.telemote.core.Bytes
import app.telemote.transport.PeerCertificate
import app.telemote.transport.ServerTrust
import app.telemote.transport.TofuFailure
import app.telemote.transport.TransportError
import app.telemote.transport.TransportTiming
import app.telemote.transport.TrustDecision
import app.telemote.transport.WebSocketConnecting
import app.telemote.transport.WebSocketConnection
import app.telemote.transport.WebSocketMessage
import app.telemote.transport.WebSocketRequest
import java.io.ByteArrayOutputStream
import java.net.ConnectException
import java.net.Socket
import java.net.http.HttpClient
import java.net.http.HttpTimeoutException
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.CompletionStage
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLException
import javax.net.ssl.X509ExtendedTrustManager
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The WebSocket transport of the mock TV integration tests, on java.net.http (part of the JDK, no
 * dependency): `ws` and `wss`, trust on first use as [ServerTrust] decides it, a message size limit and
 * a send time-out. It stands in for the app's OkHttp connector, which :transport does not have on main
 * yet. It never pings and ignores `idleTimeout`: the LG keep-alive is an SSAP request.
 */
internal class JdkWebSocketConnector(private val maximumMessageSize: Int) : WebSocketConnecting {
    override suspend fun connect(request: WebSocketRequest): WebSocketConnection {
        val url = request.url
        val host = url.host ?: throw TransportError.InvalidUrl
        val secure = when (url.scheme) {
            "wss" -> true
            "ws" -> false
            else -> throw TransportError.InvalidUrl
        }
        val timeout = request.connectTimeout.toJavaDuration()
        val pinning = (request.trust as? ServerTrust.TrustOnFirstUse)?.takeIf { secure }?.let { PinningTrustManager(it, host) }
        // A context of its own for every connection: no TLS session is resumed, so every handshake shows the certificate.
        val client = HttpClient.newBuilder()
            .connectTimeout(timeout)
            .apply { pinning?.let { sslContext(SSLContext.getInstance("TLS").apply { init(null, arrayOf(it), null) }) } }
            .build()
        val connection = JdkWebSocketConnection(maximumMessageSize, pinning)
        val socket = try {
            client.newWebSocketBuilder()
                .connectTimeout(timeout)
                .apply { request.headers.forEach { (name, value) -> header(name, value) } }
                .buildAsync(url, connection.listener)
                .await()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            throw pinning?.failure?.let { TransportError.Tls(it) } ?: transportError(error)
        }
        connection.open(socket)
        return connection
    }

    private fun transportError(error: Throwable): TransportError {
        val causes = generateSequence(error) { it.cause }.take(8).toList()
        return when {
            causes.any { it is TransportError } -> causes.firstNotNullOf { it as? TransportError }
            causes.any { it is HttpTimeoutException } -> TransportError.TimedOut
            causes.any { it is ConnectException } -> TransportError.ConnectionRefused
            causes.any { it is SSLException } -> TransportError.TlsHandshakeFailed
            else -> TransportError.ConnectionFailed
        }
    }
}

/**
 * Trust on first use as the app's transport applies it: the presented certificate against the pin,
 * through [ServerTrust.evaluate]; no certificate authority and no host name check.
 */
private class PinningTrustManager(private val trust: ServerTrust, private val host: String) : X509ExtendedTrustManager() {
    /** The certificate of the last accepted handshake. */
    @Volatile
    var presented: PeerCertificate? = null
        private set

    /** Why the last handshake was refused, if it was. */
    @Volatile
    var failure: TofuFailure? = null
        private set

    private fun check(chain: Array<out X509Certificate>?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("no certificate")
        val der = leaf.encoded
        val sha256 = Bytes.wrap(MessageDigest.getInstance("SHA-256").digest(der))
        when (val decision = trust.evaluate(host, sha256)) {
            is TrustDecision.Reject -> {
                failure = decision.failure
                throw CertificateException("refused: ${decision.failure}")
            }
            TrustDecision.Trust, is TrustDecision.TrustAndPin -> presented = PeerCertificate(Bytes.wrap(der), sha256)
        }
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = check(chain)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = check(chain)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit = refuseClients()

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?): Unit = refuseClients()

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?): Unit = refuseClients()

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    private fun refuseClients(): Nothing = throw CertificateException("this side only checks servers")
}

private class JdkWebSocketConnection(
    private val maximumMessageSize: Int,
    private val pinning: PinningTrustManager?,
) : WebSocketConnection {
    private val incoming = Channel<WebSocketMessage>(Channel.UNLIMITED)
    private val sending = Mutex()

    @Volatile
    private var socket: WebSocket? = null

    override val peerCertificate: PeerCertificate? get() = pinning?.presented

    override val messages: Flow<WebSocketMessage> = incoming.receiveAsFlow()

    /** The JDK calls these one at a time, never concurrently. */
    val listener: WebSocket.Listener = object : WebSocket.Listener {
        private val text = StringBuilder()
        private var textBytes = 0L
        private val binary = ByteArrayOutputStream()

        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            // UTF-8 bytes: a surrogate counts 2, so a pair counts 4 even when parts split it.
            textBytes += data.sumOf { char -> if (char.code < 0x80) 1 else if (char.code < 0x800 || char.isSurrogate()) 2 else 3 }
            if (textBytes > maximumMessageSize) {
                tooLarge(webSocket)
                return null
            }
            text.append(data)
            if (last) {
                incoming.trySend(WebSocketMessage.Text(text.toString()))
                text.setLength(0)
                textBytes = 0
            }
            webSocket.request(1)
            return null
        }

        override fun onBinary(webSocket: WebSocket, data: ByteBuffer, last: Boolean): CompletionStage<*>? {
            if (binary.size().toLong() + data.remaining() > maximumMessageSize) {
                tooLarge(webSocket)
                return null
            }
            val chunk = ByteArray(data.remaining())
            data.get(chunk)
            binary.write(chunk)
            if (last) {
                incoming.trySend(WebSocketMessage.Binary(Bytes.wrap(binary.toByteArray())))
                binary.reset()
            }
            webSocket.request(1)
            return null
        }

        override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
            incoming.close()
            return null
        }

        override fun onError(webSocket: WebSocket, error: Throwable) {
            incoming.close(TransportError.ConnectionFailed)
        }

        private fun tooLarge(webSocket: WebSocket) {
            webSocket.abort()
            incoming.close(TransportError.ConnectionFailed)
        }
    }

    fun open(socket: WebSocket) {
        this.socket = socket
    }

    override suspend fun send(message: WebSocketMessage) {
        val webSocket = socket ?: throw TransportError.Closed
        // The JDK refuses a send while another one is pending.
        val sent = sending.withLock {
            withTimeoutOrNull(TransportTiming.SEND_TIMEOUT) {
                try {
                    when (message) {
                        is WebSocketMessage.Text -> webSocket.sendText(message.text, true).await()
                        is WebSocketMessage.Binary -> webSocket.sendBinary(ByteBuffer.wrap(message.bytes.toByteArray()), true).await()
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    throw TransportError.Closed
                }
            }
        }
        if (sent == null) {
            webSocket.abort()
            incoming.close(TransportError.TimedOut)
            throw TransportError.TimedOut
        }
    }

    override suspend fun close() {
        val webSocket = socket ?: return
        withContext(NonCancellable) {
            withTimeoutOrNull(1.seconds) {
                try {
                    webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "").await()
                } catch (_: Exception) {
                    // Already closed or failed: abort below.
                }
            }
        }
        webSocket.abort()
        incoming.close()
    }
}
