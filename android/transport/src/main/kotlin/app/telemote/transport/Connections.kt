// CEO contract (ADR 0005), ported from ios/Packages/Transport/Sources/Transport/Connections.swift.
// Protocol adapters depend only on these interfaces, so they are unit tested on the JVM with the
// fakes in :transport-testing that replay shared/protocol-fixtures. Propose changes through the CEO.
package app.telemote.transport

import app.telemote.core.Bytes
import java.net.URI
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.Flow

// region WebSocket

sealed interface WebSocketMessage {
    data class Text(val text: String) : WebSocketMessage

    data class Binary(val bytes: Bytes) : WebSocketMessage
}

data class WebSocketRequest(
    val url: URI,
    val trust: ServerTrust = ServerTrust.System,
    val headers: Map<String, String> = emptyMap(),
    val connectTimeout: Duration = 5.seconds,
    /**
     * Silence limit, counted from when `connect` returns. The transport answers the server's pings
     * itself, and once no frame at all (data, ping or pong) has arrived for this long it fails
     * [WebSocketConnection.messages] with [TransportError.TimedOut] and closes the socket. For
     * servers that ping but never answer client pings (Samsung, docs/protocols/samsung.md §4.3).
     * Null: no limit. Fakes ignore it; tests simulate the timeout by failing the flow.
     */
    val idleTimeout: Duration? = null,
)

interface WebSocketConnection {
    /** The server certificate, for `wss://` connections. */
    val peerCertificate: PeerCertificate?

    /**
     * Incoming messages, for a single collector. Completes when the socket closes; throws on
     * failure.
     */
    val messages: Flow<WebSocketMessage>

    /**
     * Returns once the message is handed to the network stack. Throws [TransportError.TimedOut]
     * after [TransportTiming.SEND_TIMEOUT] when the peer stopped reading; that also ends the
     * connection.
     */
    suspend fun send(message: WebSocketMessage)

    suspend fun close()
}

interface WebSocketConnecting {
    suspend fun connect(request: WebSocketRequest): WebSocketConnection
}

// endregion

// region HTTP

data class HttpRequest(
    val method: Method = Method.Get,
    val url: URI,
    val headers: Map<String, String> = emptyMap(),
    val body: Bytes? = null,
    val timeout: Duration = 5.seconds,
    val trust: ServerTrust = ServerTrust.System,
    /** Larger responses fail with [TransportError.ResponseTooLarge] (defensive parsing). */
    val maximumResponseBytes: Int = 2_000_000,
) {
    enum class Method(val verb: String) {
        Get("GET"),
        Post("POST"),
        Put("PUT"),
        Delete("DELETE"),
    }
}

data class HttpResponse(
    val status: Int,
    /** Header names are lower-cased. */
    val headers: Map<String, String> = emptyMap(),
    val body: Bytes = Bytes.EMPTY,
)

interface HttpClient {
    suspend fun send(request: HttpRequest): HttpResponse
}

// endregion

// region Byte streams (TCP / TLS with an optional client certificate)

/**
 * A client certificate with its private key for mutual TLS (Android TV Remote v2). The Android
 * implementation (:transport-android) wraps an Android Keystore key that never leaves the Keystore.
 */
interface ClientIdentity {
    /** DER-encoded X.509 certificate (its RSA public key feeds the Android TV pairing secret). */
    val certificateDer: Bytes
}

/**
 * Creates and keeps client identities. The Android implementation generates an RSA 2048 key in the
 * Android Keystore with a self-signed certificate; the private key is never exported.
 */
interface ClientIdentityProviding {
    /**
     * The identity stored under [label], created when missing. [commonName] is only used when
     * creating it (e.g. "Telemote"; it is shown on some TVs).
     */
    suspend fun identity(label: String, commonName: String): ClientIdentity

    /** Deletes the identity (unpairing, account deletion, reset). */
    suspend fun deleteIdentity(label: String)
}

data class StreamRequest(
    val host: String,
    val port: Int,
    /** Null for plain TCP. */
    val tls: ServerTrust? = null,
    val clientIdentity: ClientIdentity? = null,
    val connectTimeout: Duration = 5.seconds,
)

interface StreamConnection {
    val peerCertificate: PeerCertificate?

    /** Incoming bytes, for a single collector; chunk boundaries are arbitrary. */
    val incoming: Flow<Bytes>

    /**
     * Returns once the data is handed to the network stack. Throws [TransportError.TimedOut] after
     * [TransportTiming.SEND_TIMEOUT] when the peer stopped reading; that also ends the connection.
     */
    suspend fun send(data: Bytes)

    suspend fun close()
}

interface StreamConnecting {
    suspend fun connect(request: StreamRequest): StreamConnection
}

// endregion

// region Datagrams

interface DatagramSending {
    /** Sends one unicast UDP datagram. */
    suspend fun send(payload: Bytes, host: String, port: Int)
}

// endregion

/** Transport failures. Adapters map them to `TVError` for the UI. No stack traces (expected outcomes). */
sealed class TransportError(message: String) : Exception(message) {
    override fun fillInStackTrace(): Throwable = this

    data object InvalidUrl : TransportError("invalid url")

    data object ConnectionFailed : TransportError("connection failed")

    data object ConnectionRefused : TransportError("connection refused")

    data object TimedOut : TransportError("timed out")

    data object Closed : TransportError("closed")

    data class Tls(val failure: TofuFailure) : TransportError("tls: $failure")

    data object TlsHandshakeFailed : TransportError("tls handshake failed")

    data object ResponseTooLarge : TransportError("response too large")

    data object UnsupportedOnThisPlatform : TransportError("unsupported on this platform")
}
