// Ported from ios/Packages/Transport/Sources/TransportTesting/Latency.swift.
package app.telemote.transport.testing

import app.telemote.core.Bytes
import app.telemote.transport.DatagramSending
import app.telemote.transport.DirectedBroadcastSending
import app.telemote.transport.HttpClient
import app.telemote.transport.HttpRequest
import app.telemote.transport.HttpResponse
import app.telemote.transport.PeerCertificate
import app.telemote.transport.StreamConnecting
import app.telemote.transport.StreamConnection
import app.telemote.transport.StreamRequest
import app.telemote.transport.TransportError
import app.telemote.transport.WebSocketConnecting
import app.telemote.transport.WebSocketConnection
import app.telemote.transport.WebSocketMessage
import app.telemote.transport.WebSocketRequest
import kotlin.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach

/** Delays added around a transport, to test timeouts, slow TVs and the latency budget. */
data class InjectedLatency(
    /** Before a connection opens, or before an HTTP request or a datagram goes out. */
    val connect: Duration = Duration.ZERO,
    /** Before each message or byte chunk the adapter sends. */
    val send: Duration = Duration.ZERO,
    /** Before each message, byte chunk or HTTP response reaches the adapter. */
    val receive: Duration = Duration.ZERO,
)

/** Waits for a delay; in `runTest` the default `delay` runs on virtual time. */
typealias LatencyPause = suspend (Duration) -> Unit

/** Waits through [pause]; zero and negative delays return at once. */
private suspend fun LatencyPause.waitFor(duration: Duration) {
    if (duration > Duration.ZERO) this(duration)
}

// region WebSocket

/** Adds [latency] to every connection of [base]. */
class LatencyWebSocketConnector(
    val base: WebSocketConnecting,
    val latency: InjectedLatency,
    private val pause: LatencyPause = { delay(it) },
) : WebSocketConnecting {
    override suspend fun connect(request: WebSocketRequest): WebSocketConnection {
        pause.waitFor(latency.connect)
        return LatencyWebSocketConnection(base.connect(request), latency, pause)
    }
}

internal class LatencyWebSocketConnection(
    private val base: WebSocketConnection,
    private val latency: InjectedLatency,
    private val pause: LatencyPause,
) : WebSocketConnection {
    override val peerCertificate: PeerCertificate? get() = base.peerCertificate

    override val messages: Flow<WebSocketMessage> = base.messages.onEach { pause.waitFor(latency.receive) }

    override suspend fun send(message: WebSocketMessage) {
        pause.waitFor(latency.send)
        base.send(message)
    }

    override suspend fun close() {
        base.close()
    }
}

// endregion

// region Byte streams

/** Adds [latency] to every connection of [base]. */
class LatencyStreamConnector(
    val base: StreamConnecting,
    val latency: InjectedLatency,
    private val pause: LatencyPause = { delay(it) },
) : StreamConnecting {
    override suspend fun connect(request: StreamRequest): StreamConnection {
        pause.waitFor(latency.connect)
        return LatencyStreamConnection(base.connect(request), latency, pause)
    }
}

internal class LatencyStreamConnection(
    private val base: StreamConnection,
    private val latency: InjectedLatency,
    private val pause: LatencyPause,
) : StreamConnection {
    override val peerCertificate: PeerCertificate? get() = base.peerCertificate

    override val incoming: Flow<Bytes> = base.incoming.onEach { pause.waitFor(latency.receive) }

    override suspend fun send(data: Bytes) {
        pause.waitFor(latency.send)
        base.send(data)
    }

    override suspend fun close() {
        base.close()
    }
}

// endregion

// region HTTP and datagrams

/** Adds [latency] to every request of [base]: `connect` and `send` before it, `receive` after it. */
class LatencyHttpClient(
    val base: HttpClient,
    val latency: InjectedLatency,
    private val pause: LatencyPause = { delay(it) },
) : HttpClient {
    override suspend fun send(request: HttpRequest): HttpResponse {
        pause.waitFor(latency.connect + latency.send)
        val response = base.send(request)
        pause.waitFor(latency.receive)
        return response
    }
}

/**
 * Adds `latency.connect + latency.send` before every datagram of [base]. Directed broadcast stays
 * available when [base] offers it.
 */
class LatencyDatagramSender(
    val base: DatagramSending,
    val latency: InjectedLatency,
    private val pause: LatencyPause = { delay(it) },
) : DirectedBroadcastSending {
    override suspend fun send(payload: Bytes, host: String, port: Int) {
        pause.waitFor(latency.connect + latency.send)
        base.send(payload, host, port)
    }

    override fun directedBroadcastAddress(host: String): String? =
        (base as? DirectedBroadcastSending)?.directedBroadcastAddress(host)

    override suspend fun sendBroadcast(payload: Bytes, address: String, port: Int) {
        val broadcaster = base as? DirectedBroadcastSending ?: throw TransportError.UnsupportedOnThisPlatform
        pause.waitFor(latency.connect + latency.send)
        broadcaster.sendBroadcast(payload, address, port)
    }
}

// endregion
