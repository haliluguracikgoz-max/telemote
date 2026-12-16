// Ported from ios/Packages/Transport/Sources/TransportTesting/TransportTesting.swift.
// Test doubles for the transport contracts. Adapters are tested against these on the JVM: a fake
// records what the adapter sends and lets the test (or a scripted responder) play the TV.
package app.telemote.transport.testing

import app.telemote.core.Bytes
import app.telemote.transport.ClientIdentity
import app.telemote.transport.ClientIdentityProviding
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
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

// region WebSocket

/**
 * A fake WebSocket peer. [responder] answers each message the adapter sends; [receive] pushes
 * unsolicited messages from the "TV".
 */
class FakeWebSocketConnection(
    override val peerCertificate: PeerCertificate? = null,
    private val responder: (WebSocketMessage) -> List<WebSocketMessage> = { emptyList() },
) : WebSocketConnection {
    private val inbox = Channel<WebSocketMessage>(Channel.UNLIMITED)
    private val log = RecordedList<WebSocketMessage>()
    private val isClosed = AtomicBoolean(false)

    override val messages: Flow<WebSocketMessage> = inbox.receiveAsFlow()

    /** Everything the adapter sent, in order. */
    val sent: List<WebSocketMessage> get() = log.values

    /** Text frames the adapter sent, in order. */
    val sentText: List<String> get() = sent.mapNotNull { (it as? WebSocketMessage.Text)?.text }

    val closed: Boolean get() = isClosed.get()

    override suspend fun send(message: WebSocketMessage) {
        if (isClosed.get()) throw TransportError.Closed
        log.add(message)
        for (reply in responder(message)) {
            inbox.trySend(reply)
        }
    }

    /** Delivers a message from the TV. */
    fun receive(message: WebSocketMessage) {
        inbox.trySend(message)
    }

    /** Ends the incoming messages with an error (connection dropped). */
    fun fail(error: Throwable) {
        inbox.close(error)
    }

    override suspend fun close() {
        isClosed.set(true)
        inbox.close()
    }
}

/** Hands out connections chosen by the test and records every request. */
class FakeWebSocketConnector(
    private val handler: suspend (WebSocketRequest) -> WebSocketConnection,
) : WebSocketConnecting {
    /** Hands out [connection] for every request. */
    constructor(connection: WebSocketConnection) : this({ _ -> connection })

    /**
     * Hands out [connections] in order, one per request; later requests fail with
     * [TransportError.ConnectionRefused].
     */
    constructor(connections: List<WebSocketConnection>) : this(handingOut(connections))

    /** Fails every request with [failingWith]. */
    constructor(failingWith: Throwable) : this({ _ -> throw failingWith })

    private val log = RecordedList<WebSocketRequest>()

    val requests: List<WebSocketRequest> get() = log.values

    override suspend fun connect(request: WebSocketRequest): WebSocketConnection {
        log.add(request)
        return handler(request)
    }

    private companion object {
        fun handingOut(connections: List<WebSocketConnection>): suspend (WebSocketRequest) -> WebSocketConnection {
            val queue = HandOutQueue(connections)
            return { queue.next() }
        }
    }
}

// endregion

// region HTTP

/**
 * Answers requests with a handler and records them. A body larger than the request's
 * `maximumResponseBytes` fails with [TransportError.ResponseTooLarge], as the real client does.
 */
class FakeHttpClient(
    private val handler: suspend (HttpRequest) -> HttpResponse,
) : HttpClient {
    /** Answers with the first route that matches the request, or 404 with an empty body. */
    constructor(routes: List<HttpRoute>) : this(routing(routes))

    private val log = RecordedList<HttpRequest>()

    val requests: List<HttpRequest> get() = log.values

    override suspend fun send(request: HttpRequest): HttpResponse {
        log.add(request)
        val response = handler(request)
        if (response.body.size > request.maximumResponseBytes) throw TransportError.ResponseTooLarge
        return response
    }

    private companion object {
        fun routing(routes: List<HttpRoute>): suspend (HttpRequest) -> HttpResponse = { request ->
            routes.firstOrNull { it.matches(request) }?.respond?.invoke(request) ?: HttpResponse(status = 404)
        }
    }
}

// endregion

// region Byte streams

/** A fake TCP/TLS peer, like [FakeWebSocketConnection] but for raw bytes. */
class FakeStreamConnection(
    override val peerCertificate: PeerCertificate? = null,
    private val responder: (Bytes) -> List<Bytes> = { emptyList() },
) : StreamConnection {
    private val inbox = Channel<Bytes>(Channel.UNLIMITED)
    private val log = RecordedList<Bytes>()
    private val isClosed = AtomicBoolean(false)

    override val incoming: Flow<Bytes> = inbox.receiveAsFlow()

    /** Every chunk the adapter sent, in order. */
    val sent: List<Bytes> get() = log.values

    val closed: Boolean get() = isClosed.get()

    override suspend fun send(data: Bytes) {
        if (isClosed.get()) throw TransportError.Closed
        log.add(data)
        for (reply in responder(data)) {
            inbox.trySend(reply)
        }
    }

    /** Delivers bytes from the TV. */
    fun receive(data: Bytes) {
        inbox.trySend(data)
    }

    /** Ends the incoming bytes with an error (connection dropped). */
    fun fail(error: Throwable) {
        inbox.close(error)
    }

    override suspend fun close() {
        isClosed.set(true)
        inbox.close()
    }
}

/** Hands out stream connections chosen by the test and records every request. */
class FakeStreamConnector(
    private val handler: suspend (StreamRequest) -> StreamConnection,
) : StreamConnecting {
    /** Hands out [connection] for every request. */
    constructor(connection: StreamConnection) : this({ _ -> connection })

    /**
     * Hands out [connections] in order, one per request; later requests fail with
     * [TransportError.ConnectionRefused].
     */
    constructor(connections: List<StreamConnection>) : this(handingOut(connections))

    /** Fails every request with [failingWith]. */
    constructor(failingWith: Throwable) : this({ _ -> throw failingWith })

    private val log = RecordedList<StreamRequest>()

    /** Every request, in order. */
    val requests: List<StreamRequest> get() = log.values

    /** Host and port of every request, in order. */
    val requestedEndpoints: List<String> get() = requests.map { "${it.host}:${it.port}" }

    override suspend fun connect(request: StreamRequest): StreamConnection {
        log.add(request)
        return handler(request)
    }

    private companion object {
        fun handingOut(connections: List<StreamConnection>): suspend (StreamRequest) -> StreamConnection {
            val queue = HandOutQueue(connections)
            return { queue.next() }
        }
    }
}

// endregion

// region Datagrams

/**
 * Records datagrams instead of sending them. It also plays a sender that may broadcast:
 * [broadcastAddresses] maps a TV address to the directed broadcast address of its subnet (empty: no
 * broadcast). With [failure] set, every send throws it and records nothing.
 */
class FakeDatagramSender(
    private val broadcastAddresses: Map<String, String> = emptyMap(),
    private val failure: Throwable? = null,
) : DirectedBroadcastSending {
    data class Datagram(val payload: Bytes, val host: String, val port: Int)

    private val log = RecordedList<Datagram>()
    private val broadcastLog = RecordedList<Datagram>()

    /** Unicast datagrams, in order. */
    val sent: List<Datagram> get() = log.values

    /** Directed broadcast datagrams, in order. */
    val broadcasts: List<Datagram> get() = broadcastLog.values

    override suspend fun send(payload: Bytes, host: String, port: Int) {
        failure?.let { throw it }
        log.add(Datagram(payload, host, port))
    }

    override fun directedBroadcastAddress(host: String): String? = broadcastAddresses[host]

    override suspend fun sendBroadcast(payload: Bytes, address: String, port: Int) {
        failure?.let { throw it }
        broadcastLog.add(Datagram(payload, address, port))
    }
}

// endregion

// region Client identities

/** A client identity with a fixed certificate (tests use a certificate from the fixtures). */
data class FakeClientIdentity(override val certificateDer: Bytes) : ClientIdentity

/** An in-memory identity store: one identity per label, made by [make], and recorded deletions. */
class FakeClientIdentityProvider(
    private val make: (label: String, commonName: String) -> ClientIdentity,
) : ClientIdentityProviding {
    private val lock = Any()
    private val identities = HashMap<String, ClientIdentity>()
    private val deletions = ArrayList<String>()

    /** Labels passed to [deleteIdentity], in order. */
    val deletedLabels: List<String> get() = synchronized(lock) { deletions.toList() }

    override suspend fun identity(label: String, commonName: String): ClientIdentity =
        synchronized(lock) { identities.getOrPut(label) { make(label, commonName) } }

    override suspend fun deleteIdentity(label: String) {
        synchronized(lock) {
            identities.remove(label)
            deletions.add(label)
        }
    }
}

// endregion

/** A list that several coroutines append to; [values] is a snapshot. */
internal class RecordedList<T> {
    private val lock = Any()
    private val items = ArrayList<T>()

    val values: List<T> get() = synchronized(lock) { items.toList() }

    fun add(item: T) {
        synchronized(lock) { items.add(item) }
    }
}

/** Hands out values in order, one per call, then fails with [TransportError.ConnectionRefused]. */
internal class HandOutQueue<T : Any>(values: List<T>) {
    private val lock = Any()
    private val remaining = ArrayDeque(values)

    fun next(): T = synchronized(lock) { remaining.removeFirstOrNull() } ?: throw TransportError.ConnectionRefused
}
