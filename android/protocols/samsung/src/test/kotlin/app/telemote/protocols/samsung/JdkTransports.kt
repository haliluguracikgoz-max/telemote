// Test-only transports for the mock TV integration tests, on java.net.http and java.net (part of the
// JDK, no dependency). The Roku and Android TV tests take the same approach. They stand in for the
// app's transports until :transport has its JVM connectors on main.
package app.telemote.protocols.samsung

import app.telemote.core.Bytes
import app.telemote.transport.DatagramSending
import app.telemote.transport.HttpClient
import app.telemote.transport.HttpRequest
import app.telemote.transport.HttpResponse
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
import java.io.IOException
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.net.http.HttpClient.Version
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandlers
import java.net.http.HttpTimeoutException
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.CompletionStage
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.X509ExtendedTrustManager
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The HTTP transport of the mock TV tests. The adapter fetches the device info over plain HTTP. Only
 * the WebSocket applies TOFU here, so this client refuses a TOFU request.
 */
internal class JdkHttpClient : HttpClient {
    private val client = java.net.http.HttpClient.newBuilder()
        .version(Version.HTTP_1_1)
        .connectTimeout(java.time.Duration.ofSeconds(5))
        .build()

    override suspend fun send(request: HttpRequest): HttpResponse {
        if (request.trust != ServerTrust.System) throw TransportError.UnsupportedOnThisPlatform
        val body = request.body?.let { BodyPublishers.ofByteArray(it.toByteArray()) } ?: BodyPublishers.noBody()
        val builder = java.net.http.HttpRequest.newBuilder(request.url)
            .method(request.method.verb, body)
            .timeout(request.timeout.toJavaDuration())
        request.headers.forEach { (name, value) -> builder.header(name, value) }
        val response = try {
            client.sendAsync(builder.build(), BodyHandlers.ofByteArray()).await()
        } catch (error: IOException) {
            throw transportError(error)
        }
        val bytes = response.body()
        if (bytes.size > request.maximumResponseBytes) throw TransportError.ResponseTooLarge
        val headers = response.headers().map().entries.associate { (name, values) ->
            name.lowercase() to values.joinToString(", ")
        }
        return HttpResponse(response.statusCode(), headers, Bytes.wrap(bytes))
    }
}

/**
 * The WebSocket transport of the mock TV tests.
 *
 * For `wss://` it applies the request's TOFU policy ([ServerTrust.evaluate]) to the server's leaf
 * certificate during the TLS handshake. That check comes before the upgrade request, which carries the
 * token. The leaf it accepted is the connection's peer certificate. It answers the TV's pings
 * (java.net.http does that itself) and never sends its own.
 */
internal class JdkWebSocketConnector : WebSocketConnecting {
    override suspend fun connect(request: WebSocketRequest): WebSocketConnection {
        val tofu = request.trust as? ServerTrust.TrustOnFirstUse
        val secure = request.url.scheme == "wss"
        val trust = if (tofu != null && secure) TofuTrustManager(request.url.host.orEmpty(), tofu) else null
        val client = java.net.http.HttpClient.newBuilder()
            .connectTimeout(request.connectTimeout.toJavaDuration())
            .apply { if (trust != null) sslContext(trust.sslContext()) }
            .build()
        val listener = MessageListener()
        val builder = client.newWebSocketBuilder().connectTimeout(request.connectTimeout.toJavaDuration())
        request.headers.forEach { (name, value) -> builder.header(name, value) }
        val socket = try {
            builder.buildAsync(request.url, listener).await()
        } catch (error: IOException) {
            throw trust?.rejection?.let { TransportError.Tls(it) } ?: transportError(error)
        }
        return JdkWebSocketConnection(socket, listener, trust?.certificate)
    }
}

/**
 * Sends the magic packets meant for port 9 to the mock's Wake-on-LAN port and drops the copies for
 * port 7. Real TVs listen on 9, which needs privileges on some systems.
 */
internal class MockWakeOnLanPort(private val wakeOnLanPort: Int) : DatagramSending {
    override suspend fun send(payload: Bytes, host: String, port: Int) {
        if (port != 9) return
        withContext(Dispatchers.IO) {
            DatagramSocket().use { socket ->
                val bytes = payload.toByteArray()
                socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName(host), wakeOnLanPort))
            }
        }
    }
}

private class JdkWebSocketConnection(
    private val socket: WebSocket,
    private val listener: MessageListener,
    override val peerCertificate: PeerCertificate?,
) : WebSocketConnection {
    /** java.net.http allows one pending send at a time. */
    private val sending = Mutex()

    override val messages: Flow<WebSocketMessage> = listener.incoming.receiveAsFlow()

    override suspend fun send(message: WebSocketMessage) {
        sending.withLock {
            val sent = withTimeoutOrNull(TransportTiming.SEND_TIMEOUT) {
                try {
                    when (message) {
                        is WebSocketMessage.Text -> socket.sendText(message.text, true).await()
                        is WebSocketMessage.Binary ->
                            socket.sendBinary(ByteBuffer.wrap(message.bytes.toByteArray()), true).await()
                    }
                } catch (_: IOException) {
                    throw TransportError.Closed
                }
            }
            if (sent == null) {
                // The peer stopped reading: the contract ends the connection.
                socket.abort()
                listener.incoming.close(TransportError.TimedOut)
                throw TransportError.TimedOut
            }
        }
    }

    override suspend fun close() {
        try {
            withTimeoutOrNull(CLOSE_GRACE) { socket.sendClose(WebSocket.NORMAL_CLOSURE, "").await() }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Closed already, or a send is pending: abort ends it either way.
        } finally {
            socket.abort()
            listener.incoming.close()
        }
    }

    private companion object {
        val CLOSE_GRACE = 1.seconds
    }
}

/** Collects whole messages. java.net.http calls it for one message part at a time, never concurrently. */
private class MessageListener : WebSocket.Listener {
    val incoming = Channel<WebSocketMessage>(Channel.UNLIMITED)
    private val text = StringBuilder()
    private val binary = ByteArrayOutputStream()

    override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
        text.append(data)
        if (last) {
            incoming.trySend(WebSocketMessage.Text(text.toString()))
            text.setLength(0)
        }
        webSocket.request(1)
        return null
    }

    override fun onBinary(webSocket: WebSocket, data: ByteBuffer, last: Boolean): CompletionStage<*>? {
        val part = ByteArray(data.remaining())
        data.get(part)
        binary.write(part)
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
        incoming.close(TransportError.Closed)
    }
}

/**
 * Applies a TOFU policy to the server's leaf certificate and records the leaf it accepts. As an
 * [X509ExtendedTrustManager] it replaces the JDK's host name check, which a TV's self-signed
 * certificate would fail.
 */
private class TofuTrustManager(
    private val host: String,
    private val trust: ServerTrust.TrustOnFirstUse,
) : X509ExtendedTrustManager() {
    @Volatile
    var certificate: PeerCertificate? = null
        private set

    @Volatile
    var rejection: TofuFailure? = null
        private set

    fun sslContext(): SSLContext =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@TofuTrustManager), null) }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val der = chain?.firstOrNull()?.encoded ?: throw CertificateException("no server certificate")
        val presented = PeerCertificate(Bytes.wrap(der), Bytes.wrap(MessageDigest.getInstance("SHA-256").digest(der)))
        val decision = trust.evaluate(host, presented.sha256)
        if (decision is TrustDecision.Reject) {
            rejection = decision.failure
            throw CertificateException("refused by the TOFU policy: ${decision.failure}")
        }
        certificate = presented
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
        checkServerTrusted(chain, authType)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
        checkServerTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit =
        throw CertificateException("client certificates are not checked here")

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?): Unit =
        checkClientTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?): Unit =
        checkClientTrusted(chain, authType)

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/**
 * The transport error for a JDK failure: a time-out, refusal or TLS failure among its causes, else a
 * failed connection.
 */
private fun transportError(error: Throwable): TransportError {
    val causes = generateSequence(error) { it.cause }.take(10).toList()
    return when {
        causes.any { it is HttpTimeoutException } -> TransportError.TimedOut
        causes.any { it is ConnectException } -> TransportError.ConnectionRefused
        causes.any { it is SSLHandshakeException } -> TransportError.TlsHandshakeFailed
        else -> TransportError.ConnectionFailed
    }
}
