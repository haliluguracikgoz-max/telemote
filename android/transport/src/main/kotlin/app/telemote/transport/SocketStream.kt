// Ported from ios/Packages/Transport/Sources/Transport/Apple/NWStreamConnector.swift.
package app.telemote.transport

import app.telemote.core.Bytes
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.X509KeyManager
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [StreamConnecting] on java.net sockets: plain TCP, or TLS with the [ServerTrust] rules (trust on
 * first use only for private IP literals) and an optional client certificate for mutual TLS (Android
 * TV Remote v2), which must be a [TlsClientIdentity]. Sockets are bound with [sockets]; their blocking
 * reads and writes run on [dispatcher], and so do the timeouts, which therefore follow the real clock
 * even when the caller runs on a test scheduler. A send the socket has not taken within [sendTimeout]
 * fails, and ends the connection, with [TransportError.TimedOut].
 */
class SocketStreamConnector(
    private val sockets: SocketBinding = SocketBinding.SYSTEM,
    private val sendTimeout: Duration = TransportTiming.SEND_TIMEOUT,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : StreamConnecting {
    override suspend fun connect(request: StreamRequest): StreamConnection = withContext(dispatcher) {
        val host = request.host.removeSurrounding("[", "]")
        if (host.isEmpty() || request.port !in 1..MAX_PORT) throw TransportError.InvalidUrl
        val keyManager = keyManager(request)
        val record = TlsHandshakeRecord()
        val tls = request.tls?.let { trust ->
            trust.preflight(host)
            TlsClientSetup(trust, host, request.port, keyManager, record)
        }
        val timeoutMillis = request.connectTimeout.inWholeMilliseconds.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        val socket = LayeredSocket(sockets, tls, timeoutMillis) { input -> input }
        val streams = try {
            // The connect timeout covers the name lookup, the TCP connect and the TLS handshake.
            withTimeoutOrNull(request.connectTimeout) {
                runBlockingIo(dispatcher, onCancel = socket::closeQuietly) {
                    socket.connect(InetSocketAddress(InetAddress.getByName(host), request.port), timeoutMillis)
                    socket.getInputStream() to socket.getOutputStream()
                }
            } ?: throw TransportError.TimedOut
        } catch (error: Throwable) {
            socket.closeQuietly()
            throw when (error) {
                is CancellationException, is TransportError -> error
                is IOException -> TransportErrors.from(error, record)
                is Exception -> TransportError.ConnectionFailed
                else -> error
            }
        }
        val peer = if (tls == null) null else record.accepted
        SocketStreamConnection(socket, peer, sendTimeout, dispatcher).also { it.start(streams.first, streams.second) }
    }

    /**
     * The key manager of the request's client certificate. A client certificate needs TLS, and it
     * must be a [TlsClientIdentity] (on Android, from the Keystore identity provider).
     */
    private fun keyManager(request: StreamRequest): X509KeyManager? {
        val identity = request.clientIdentity ?: return null
        if (request.tls == null) throw TransportError.InvalidUrl
        return (identity as? TlsClientIdentity)?.keyManager ?: throw TransportError.UnsupportedOnThisPlatform
    }

    private companion object {
        const val MAX_PORT = 65_535
    }
}

/**
 * An open TCP or TLS stream. A reader delivers what arrives in chunks of up to [READ_CHUNK] bytes and
 * reads ahead of the collector, as on iOS, so a peer that answers while a long send is still going out
 * never waits for the collector. A writer takes the sends in order.
 */
internal class SocketStreamConnection(
    private val socket: Socket,
    override val peerCertificate: PeerCertificate?,
    private val sendTimeout: Duration,
    private val dispatcher: CoroutineDispatcher,
) : StreamConnection {
    private class Outgoing(val bytes: ByteArray) {
        val written = CompletableDeferred<Unit>()
    }

    private val lock = Any()
    private val inbox = Channel<Bytes>(Channel.UNLIMITED)
    private val outbox = Channel<Outgoing>(Channel.UNLIMITED) { lost -> lost.written.completeExceptionally(failure()) }
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    // Guarded by lock.
    private var ended = false
    private var endReason: TransportError? = null

    override val incoming: Flow<Bytes> = inbox.receiveAsFlow()

    /** Starts reading from [input] and writing the sends to [output]. */
    fun start(input: InputStream, output: OutputStream) {
        scope.launch { read(input) }
        scope.launch { write(output) }
    }

    override suspend fun send(data: Bytes) {
        val item = Outgoing(data.toByteArray())
        synchronized(lock) {
            if (ended) throw failure()
            outbox.trySend(item)
        }
        val written = withContext(dispatcher) {
            withTimeoutOrNull(sendTimeout) {
                item.written.await()
                true
            }
        }
        if (written == null) {
            // The socket took nothing more for that long: the peer stopped reading.
            end(TransportError.TimedOut)
            throw TransportError.TimedOut
        }
    }

    /** Closes at once: the incoming bytes complete after what already arrived, and pending sends fail as closed. */
    override suspend fun close() {
        end(null)
    }

    private fun read(input: InputStream) {
        val buffer = ByteArray(READ_CHUNK)
        while (true) {
            val count = try {
                input.read(buffer)
            } catch (error: IOException) {
                return end(TransportErrors.from(error))
            } catch (_: RuntimeException) {
                return end(TransportError.ConnectionFailed) // a TLS layer that broke down
            }
            if (count < 0) return end(null) // the peer closed its side
            if (count > 0 && inbox.trySend(Bytes.wrap(buffer.copyOf(count))).isFailure) return
        }
    }

    private suspend fun write(output: OutputStream) {
        for (item in outbox) {
            val failure = try {
                output.write(item.bytes)
                output.flush()
                null
            } catch (error: IOException) {
                TransportErrors.from(error)
            } catch (_: RuntimeException) {
                TransportError.ConnectionFailed
            }
            if (failure == null) {
                item.written.complete(Unit)
            } else {
                end(failure)
                item.written.completeExceptionally(failure())
                return
            }
        }
    }

    /**
     * Ends the connection once: the socket closes (a blocked read or write ends with it), pending sends
     * fail with [reason] ([TransportError.Closed] when null), and the incoming bytes complete after what
     * already arrived, or fail with [reason].
     */
    private fun end(reason: TransportError?) {
        synchronized(lock) {
            if (ended) return
            ended = true
            endReason = reason
        }
        socket.closeQuietly()
        outbox.cancel()
        inbox.close(reason)
        scope.cancel()
    }

    /** What a send fails with once the connection has ended. */
    private fun failure(): TransportError = synchronized(lock) { endReason } ?: TransportError.Closed

    private companion object {
        /** The largest chunk one read delivers (as on iOS). */
        const val READ_CHUNK = 65_536
    }
}
