// Ported from ios/Packages/Transport/Sources/Transport/Apple/NWWebSocketConnector.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import okio.utf8Size

/**
 * [WebSocketConnecting] on OkHttp: `ws` and `wss`, custom headers, a connect timeout, ping replies,
 * optional keep-alive checks, a send timeout, a message size limit and a clean close.
 *
 * OkHttp speaks HTTP/1.1 and RFC 6455 over a [LayeredSocket], which binds the socket with [sockets],
 * completes TLS itself ([ServerTrust], trust on first use only for private IP literals) and watches
 * the frames ([WebSocketInputGuard]). Network work and waits run on [dispatcher].
 */
class OkHttpWebSocketConnector(
    private val options: Options = Options(),
    private val sockets: SocketBinding = SocketBinding.SYSTEM,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : WebSocketConnecting {
    data class Options(
        /**
         * Liveness checks for every connection; off by default (see [WebSocketKeepAlive]). A
         * request's `idleTimeout` replaces `keepAlive.silenceTimeout` for that connection. Pings go
         * out through OkHttp, which also fails the connection when a ping is still unanswered at the
         * next one.
         */
        val keepAlive: WebSocketKeepAlive = WebSocketKeepAlive.NONE,
        /** Larger incoming messages fail the connection (defensive parsing). */
        val maximumMessageSize: Int = 4 shl 20,
        /** A send the network stack has not taken by then ends the connection with [TransportError.TimedOut]. */
        val sendTimeout: Duration = TransportTiming.SEND_TIMEOUT,
    )

    override suspend fun connect(request: WebSocketRequest): WebSocketConnection = withContext(dispatcher) {
        val endpoint = UrlEndpoint.webSocket(request.url)
        HttpHeaderRules.validate(request.headers)
        val record = TlsHandshakeRecord()
        val tls = if (endpoint.usesTls) {
            request.trust.preflight(endpoint.host)
            TlsClientSetup(request.trust, endpoint.host, endpoint.port, keyManager = null, record = record)
        } else {
            null
        }
        val route = OkHttpRoute.of(endpoint)
        val url = OkHttpRequests.url(request.url, route.urlHost, endpoint.port)
        val keepAlive = request.idleTimeout?.let { options.keepAlive.copy(silenceTimeout = it) } ?: options.keepAlive
        val connectMillis = request.connectTimeout.inWholeMilliseconds.coerceIn(1, Int.MAX_VALUE.toLong())
        val connection = OkHttpWebSocketConnection(keepAlive, options.sendTimeout, record, dispatcher)
        val maximumMessageSize = options.maximumMessageSize.coerceAtLeast(1).toLong()
        val client = SharedOkHttp.client.newBuilder()
            .socketFactory(
                LayeredSocketFactory(sockets, tls, connectMillis.toInt()) { input ->
                    WebSocketInputGuard(input, maximumMessageSize, connection::noteActivity)
                },
            )
            .apply { route.dns?.let(::dns) }
            .proxy(Proxy.NO_PROXY)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(connectMillis, TimeUnit.MILLISECONDS)
            .readTimeout(connectMillis, TimeUnit.MILLISECONDS)
            // A stalled send ends at sendTimeout by our own deadline, which cancels the socket. OkHttp's
            // write timeout is only a backstop for frames it writes itself (pings, pongs): it must not
            // race that deadline, because when it fires first, the reader sees the closed socket and
            // the connection ends as closed instead of timed out.
            .writeTimeout(
                (options.sendTimeout * WRITE_TIMEOUT_FACTOR).inWholeMilliseconds.coerceAtLeast(1),
                TimeUnit.MILLISECONDS,
            )
            .pingInterval(keepAlive.activePingInterval?.inWholeMilliseconds ?: 0, TimeUnit.MILLISECONDS)
            .addInterceptor(OfferNoExtensions)
            .build()
        val okRequest = Request.Builder().url(url).headers(OkHttpRequests.headers(request.headers, endpoint)).build()
        connection.open(client, okRequest, request.connectTimeout)
        connection
    }

    /**
     * OkHttp offers permessage-deflate on every upgrade; Telemote offers no extension at all. An
     * application interceptor: OkHttp runs no network interceptors for WebSocket calls.
     */
    private object OfferNoExtensions : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response =
            chain.proceed(chain.request().newBuilder().removeHeader("Sec-WebSocket-Extensions").build())
    }

    private companion object {
        /** OkHttp's own write timeout, in send timeouts. */
        const val WRITE_TIMEOUT_FACTOR = 2
    }
}

/**
 * One OkHttp WebSocket. Messages arrive on a channel; [send] waits until OkHttp has written the
 * message to the socket, [close] sends a close frame and gives the peer a second to answer.
 */
internal class OkHttpWebSocketConnection(
    private val keepAlive: WebSocketKeepAlive,
    private val sendTimeout: Duration,
    private val record: TlsHandshakeRecord,
    private val dispatcher: CoroutineDispatcher,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) : WebSocketConnection {
    private val lock = Any()
    private val inbox = Channel<WebSocketMessage>(Channel.UNLIMITED)
    private val opened = CompletableDeferred<Unit>()
    private val ended = CompletableDeferred<Unit>()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    // Guarded by lock.
    private var socket: WebSocket? = null
    private var closing = false
    private var endReason: TransportError? = null
    private var enqueuedBytes = 0L
    private var monitor = KeepAliveMonitor(keepAlive, timeSource.markNow())

    @Volatile
    private var peer: PeerCertificate? = null

    override val peerCertificate: PeerCertificate? get() = peer

    override val messages: Flow<WebSocketMessage> = inbox.receiveAsFlow()

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            opened.complete(Unit)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            inbox.trySend(WebSocketMessage.Text(text))
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            inbox.trySend(WebSocketMessage.Binary(Bytes.wrap(bytes.toByteArray())))
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            // The peer closed: answer its close frame and let OkHttp close the socket.
            webSocket.close(NORMAL_CLOSURE, null)
            end(null, cancelSocket = false)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            end(null)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val refused = !opened.isCompleted && response != null && response.code != SWITCHING_PROTOCOLS
            end(if (refused) TransportError.ConnectionRefused else TransportErrors.from(t, record))
        }
    }

    /** Starts the upgrade and returns once it succeeded; throws what failed it. */
    suspend fun open(client: OkHttpClient, request: Request, timeout: Duration) {
        val webSocket = client.newWebSocket(request, listener)
        val cancel = synchronized(lock) {
            socket = webSocket
            ended.isCompleted
        }
        if (cancel) webSocket.cancel()
        val upgraded = try {
            withTimeoutOrNull(timeout) {
                opened.await()
                true
            }
        } catch (error: TransportError) {
            end(error)
            throw error
        } catch (error: CancellationException) {
            end(TransportError.Closed)
            throw error
        }
        if (upgraded == null) {
            end(TransportError.TimedOut)
            throw TransportError.TimedOut
        }
        peer = record.accepted
        // The keep-alive clock starts now: the upgrade's own time is no silence.
        synchronized(lock) { monitor = KeepAliveMonitor(keepAlive, timeSource.markNow()) }
        startWatchdog()
    }

    /** A read from the peer (any frame, ping and pong included). */
    fun noteActivity() {
        synchronized(lock) { monitor.noteActivity(timeSource.markNow()) }
    }

    override suspend fun send(message: WebSocketMessage) {
        val target = synchronized(lock) {
            val webSocket = socket
            if (ended.isCompleted || closing || webSocket == null) throw endReason ?: TransportError.Closed
            val size: Long
            val accepted = when (message) {
                is WebSocketMessage.Text -> {
                    size = message.text.utf8Size()
                    webSocket.send(message.text)
                }
                is WebSocketMessage.Binary -> {
                    size = message.bytes.size.toLong()
                    webSocket.send(message.bytes.toByteArray().toByteString())
                }
            }
            if (!accepted) throw endReason ?: TransportError.Closed
            enqueuedBytes += size
            enqueuedBytes
        }
        withContext(dispatcher) { awaitWritten(target) }
    }

    /**
     * Waits until OkHttp has written every queued byte up to [target] to the socket. OkHttp reports
     * no write completions, so this checks its queue, quickly at first. A write still pending after
     * the send timeout means the peer stopped reading: the send and the connection end with
     * [TransportError.TimedOut].
     */
    private suspend fun awaitWritten(target: Long) {
        val deadline = timeSource.markNow() + sendTimeout
        var pause = 1.milliseconds
        while (true) {
            val written = synchronized(lock) { enqueuedBytes - (socket?.queueSize() ?: 0L) }
            if (written >= target) return
            if (ended.isCompleted) throw synchronized(lock) { endReason } ?: TransportError.Closed
            val remaining = -deadline.elapsedNow()
            if (remaining <= Duration.ZERO) {
                end(TransportError.TimedOut)
                throw TransportError.TimedOut
            }
            delay(minOf(pause, remaining))
            pause = minOf(pause * 2, MAX_SEND_POLL)
        }
    }

    /**
     * Sends a close frame and closes. Returns within about a second even when the frame cannot go out,
     * for example to a TV that stopped reading. The messages then complete.
     */
    override suspend fun close() {
        val webSocket = synchronized(lock) {
            closing = true
            if (ended.isCompleted) null else socket
        }
        try {
            if (webSocket != null && webSocket.close(NORMAL_CLOSURE, null)) {
                withContext(dispatcher) { withTimeoutOrNull(CLOSE_GRACE) { ended.await() } }
            }
        } finally {
            end(null)
        }
    }

    /**
     * Ends the connection once: the messages complete ([reason] null) or fail with [reason], pending
     * sends fail, the keep-alive stops and the socket closes (unless OkHttp is still closing it).
     * After [close] began, every end is a normal one: the peer dropping the connection then is no
     * failure.
     */
    private fun end(reason: TransportError?, cancelSocket: Boolean = true) {
        val (webSocket, effective) = synchronized(lock) {
            if (ended.isCompleted) return
            val effective = if (closing) null else reason
            endReason = effective
            ended.complete(Unit)
            socket to effective
        }
        opened.completeExceptionally(reason ?: TransportError.Closed)
        scope.cancel()
        inbox.close(effective)
        if (cancelSocket) webSocket?.cancel()
    }

    private fun startWatchdog() {
        val tick = keepAlive.tickInterval ?: return
        if (keepAlive.activeSilenceTimeout == null) return
        scope.launch {
            while (isActive) {
                delay(tick)
                val action = synchronized(lock) { monitor.action(timeSource.markNow()) }
                if (action == KeepAliveMonitor.Action.TimeOut) {
                    end(TransportError.TimedOut)
                    return@launch
                }
            }
        }
    }

    private companion object {
        const val NORMAL_CLOSURE = 1000
        const val SWITCHING_PROTOCOLS = 101
        val CLOSE_GRACE = 1.seconds
        val MAX_SEND_POLL = 20.milliseconds
    }
}
