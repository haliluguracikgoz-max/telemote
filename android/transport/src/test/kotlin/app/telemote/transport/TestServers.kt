// Ported from ios/Packages/Transport/Tests/TransportTests/Integration/{IntegrationServers,
// HandshakeFailureTests,Waiting}.swift: in-process servers on loopback (127.0.0.1 counts as private,
// so trust on first use works there) and bounded waits.
package app.telemote.transport

import app.telemote.core.Bytes
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedTrustManager
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

/**
 * Integration tests against in-process loopback servers. Like the iOS integration suites, they run
 * only with TELEMOTE_INTEGRATION=1 (CI sets it): they take seconds and measure time.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@EnabledIfEnvironmentVariable(named = "TELEMOTE_INTEGRATION", matches = "1")
annotation class LoopbackIntegration

/** What a test server saw, each event with the milliseconds since the server was created. */
class EventLog {
    private val created = TimeSource.Monotonic.markNow()
    private val entries = Collections.synchronizedList(mutableListOf<String>())

    fun note(event: String) {
        entries += "${created.elapsedNow().inWholeMilliseconds} ms $event"
    }

    override fun toString(): String = synchronized(entries) { entries.toString() }
}

/**
 * A server on a loopback port that accepts on a thread of its own and handles each connection on
 * another; with [tls] it speaks TLS. Connections stay open after [handle] returns, until [close].
 */
abstract class LoopbackServer(tls: SSLContext? = null) : AutoCloseable {
    val events = EventLog()
    private val listener: ServerSocket = (tls?.serverSocketFactory?.createServerSocket(0, BACKLOG, LOOPBACK))
        ?: ServerSocket(0, BACKLOG, LOOPBACK)
    private val connections = CopyOnWriteArrayList<Socket>()
    private val threads: ExecutorService = Executors.newCachedThreadPool { Thread(it, "loopback-server").apply { isDaemon = true } }
    protected val timer: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { Thread(it, "loopback-timer").apply { isDaemon = true } }

    val port: Int get() = listener.localPort

    /** Starts accepting connections. */
    fun start() {
        threads.execute(::acceptLoop)
    }

    protected abstract fun handle(socket: Socket)

    private fun acceptLoop() {
        while (!listener.isClosed) {
            val socket = try {
                listener.accept()
            } catch (_: IOException) {
                return
            }
            connections += socket
            events.note("accepted")
            threads.execute {
                try {
                    handle(socket)
                } catch (error: IOException) {
                    events.note("failed: $error")
                }
            }
        }
    }

    override fun close() {
        quietly { listener.close() }
        connections.forEach { socket -> quietly { socket.close() } }
        threads.shutdownNow()
        timer.shutdownNow()
    }

    protected fun quietly(action: () -> Unit) {
        try {
            action()
        } catch (_: IOException) {
            // The peer may have closed first.
        }
    }

    private companion object {
        const val BACKLOG = 50
        val LOOPBACK: InetAddress = InetAddress.getLoopbackAddress()
    }
}

/** HTTP heads and WebSocket upgrades, for the test servers. */
object HttpHeads {
    private val END = "\r\n\r\n".toByteArray()

    /** Reads up to and including the blank line that ends an HTTP head; null when the peer closed first. */
    fun read(input: InputStream, limit: Int = 65_536): ByteArray? {
        val head = ByteArrayOutputStream()
        var matched = 0
        while (head.size() < limit) {
            val byte = input.read()
            if (byte < 0) return null
            head.write(byte)
            matched = if (byte == END[matched].toInt()) matched + 1 else if (byte == END[0].toInt()) 1 else 0
            if (matched == END.size) return head.toByteArray()
        }
        return null
    }

    /** Header fields of a head, names lower-cased. */
    fun headers(head: ByteArray): Map<String, String> = String(head, Charsets.ISO_8859_1).split("\r\n").drop(1)
        .mapNotNull { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) null else line.substring(0, colon).trim().lowercase(Locale.ROOT) to line.substring(colon + 1).trim()
        }
        .toMap()

    /**
     * The `Sec-WebSocket-Accept` answer to the upgrade request [head] (RFC 6455 section 4.2.2): empty
     * when the request has no key, and the client then refuses the upgrade.
     */
    fun webSocketAccept(head: ByteArray): String {
        val key = headers(head)["sec-websocket-key"] ?: return ""
        val digest = MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray())
        return Base64.getEncoder().encodeToString(digest)
    }

    /** A WebSocket upgrade (101) answering [request], with its `Sec-WebSocket-Accept`. */
    fun upgradeAnswer(request: ByteArray): ByteArray = (
        "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: ${webSocketAccept(request)}\r\n\r\n"
        ).toByteArray()
}

/** RFC 6455 frames, for the test servers. */
object Frames {
    const val TEXT = 0x1
    const val BINARY = 0x2
    const val CLOSE = 0x8
    const val PING = 0x9
    const val PONG = 0xA

    class Frame(val opcode: Int, val payload: ByteArray)

    /** A server frame: [first] holds FIN, the reserved bits and the opcode; no mask; the shortest length. */
    fun server(first: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(first)
        when {
            payload.size <= 125 -> out.write(payload.size)
            payload.size <= 0xFFFF -> {
                out.write(126)
                out.write(payload.size shr 8)
                out.write(payload.size and 0xFF)
            }
            else -> {
                out.write(127)
                for (shift in 56 downTo 0 step 8) out.write((payload.size.toLong() shr shift).toInt() and 0xFF)
            }
        }
        out.write(payload)
        return out.toByteArray()
    }

    /** Reads one client frame and unmasks it; null at the end of the stream. */
    fun read(input: InputStream): Frame? {
        val first = input.read()
        val second = input.read()
        if (first < 0 || second < 0) return null
        var length = (second and 0x7F).toLong()
        if (length == 126L) length = readNumber(input, 2) ?: return null
        if (length == 127L) length = readNumber(input, 8) ?: return null
        if (length !in 0..MAX_TEST_FRAME) throw IOException("frame of $length bytes")
        val mask = if (second and 0x80 != 0) input.readNBytes(4) else ByteArray(4)
        val payload = input.readNBytes(length.toInt())
        if (mask.size < 4 || payload.size.toLong() != length) return null
        for (index in payload.indices) payload[index] = (payload[index].toInt() xor mask[index % 4].toInt()).toByte()
        return Frame(first and 0x0F, payload)
    }

    private fun readNumber(input: InputStream, count: Int): Long? {
        var value = 0L
        repeat(count) {
            val byte = input.read()
            if (byte < 0) return null
            value = (value shl 8) or byte.toLong()
        }
        return value
    }

    private const val MAX_TEST_FRAME = 16L shl 20
}

/**
 * A WebSocket server that echoes text and binary messages (unless [silent]), answers pings, records
 * the upgrade request's headers and the pongs it receives, and answers a close frame.
 */
class WebSocketTestServer(private val silent: Boolean = false, tls: SSLContext? = null) : LoopbackServer(tls) {
    @Volatile
    var requestHeaders: Map<String, String> = emptyMap()
        private set
    private val outputs = CopyOnWriteArrayList<OutputStream>()
    private val pongs = CopyOnWriteArrayList<String>()

    override fun handle(socket: Socket) {
        val input = BufferedInputStream(socket.getInputStream())
        val output = socket.getOutputStream()
        val head = HttpHeads.read(input) ?: return events.note("closed before the upgrade")
        requestHeaders = HttpHeads.headers(head)
        write(output, HttpHeads.upgradeAnswer(head))
        outputs += output
        while (true) {
            val frame = Frames.read(input) ?: return events.note("the client closed")
            when (frame.opcode) {
                Frames.TEXT, Frames.BINARY -> if (!silent) write(output, Frames.server(0x80 or frame.opcode, frame.payload))
                Frames.PING -> write(output, Frames.server(0x80 or Frames.PONG, frame.payload))
                Frames.PONG -> pongs += String(frame.payload)
                Frames.CLOSE -> {
                    events.note("received a close frame, closing")
                    write(output, Frames.server(0x80 or Frames.CLOSE, frame.payload))
                    socket.close()
                    return
                }
                else -> {
                    events.note("received opcode ${frame.opcode}, closing")
                    socket.close()
                    return
                }
            }
        }
    }

    /** Pings the first client; true when its pong arrives within [limit]. */
    suspend fun pingFirstClient(limit: Duration): Boolean {
        val output = outputs.firstOrNull() ?: return false
        val payload = "tv-${System.nanoTime()}"
        write(output, Frames.server(0x80 or Frames.PING, payload.toByteArray()))
        return Waiting.poll(limit) { payload in pongs }
    }

    private fun write(output: OutputStream, bytes: ByteArray) {
        synchronized(output) {
            output.write(bytes)
            output.flush()
        }
    }
}

/**
 * A stream server that echoes every byte back. With [tls] it speaks TLS; with
 * [needClientCertificate] it also asks each client for a certificate (see
 * [TestCertificates.recordingServerContext]). With [closeAfterAnswer] it closes after its first echo
 * (over TLS with a close_notify).
 */
class EchoServer(
    tls: SSLContext? = null,
    private val needClientCertificate: Boolean = false,
    private val closeAfterAnswer: Boolean = false,
) : LoopbackServer(tls) {
    override fun handle(socket: Socket) {
        if (socket is SSLSocket && needClientCertificate) socket.needClientAuth = true
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        val buffer = ByteArray(65_536)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return events.note("the client closed")
            output.write(buffer, 0, count)
            output.flush()
            if (closeAfterAnswer) {
                events.note("answered, closing")
                return socket.close()
            }
        }
    }

    companion object {
        /** A server listening on a loopback port. */
        fun started(
            tls: SSLContext? = null,
            needClientCertificate: Boolean = false,
            closeAfterAnswer: Boolean = false,
        ): EchoServer = EchoServer(tls, needClientCertificate, closeAfterAnswer).apply { start() }
    }
}

/**
 * A TLS server, over [protocol] only, that asks for a client certificate and answers the handshake as
 * [context] decides (see [TestCertificates.recordingServerContext] with `acceptClients = false`). A
 * refusal goes out as an alert; then the server reads what the client still sends until the client
 * closes, as a TV does, and only then closes. The JDK's own server socket closes at once instead, so
 * the client's last handshake bytes draw a reset, and on Windows a reset discards the alert before
 * the client reads it.
 */
class RefusingTlsServer(private val context: SSLContext, private val protocol: String) : LoopbackServer() {
    override fun handle(socket: Socket) {
        val secure = context.socketFactory.createSocket(socket, socket.inetAddress.hostAddress, socket.port, false)
            as SSLSocket
        secure.useClientMode = false
        secure.needClientAuth = true
        secure.enabledProtocols = arrayOf(protocol)
        try {
            secure.startHandshake()
            events.note("handshake completed")
        } catch (error: IOException) {
            events.note("refused: $error")
        }
        socket.soTimeout = DRAIN_MILLIS
        val buffer = ByteArray(4096)
        quietly {
            val input = socket.getInputStream()
            while (input.read(buffer) >= 0) {
                // Drop what the client still sends.
            }
        }
        quietly { socket.close() }
    }

    companion object {
        private const val DRAIN_MILLIS = 5_000

        fun started(context: SSLContext, protocol: String): RefusingTlsServer =
            RefusingTlsServer(context, protocol).apply { start() }
    }
}

/**
 * A loopback TCP server that breaks the handshake its client starts. It reads the first bytes (a TLS
 * ClientHello, a WebSocket upgrade or an HTTP request), answers with a TLS alert, an HTTP error, a
 * close, an abort or given bytes, and otherwise leaves the connection open until [close]. To stall a
 * client's sends, it never reads at all, or never again after accepting a WebSocket upgrade.
 */
class HandshakeBreaker private constructor(private val behavior: Behavior) : LoopbackServer() {
    sealed interface Behavior {
        /** A fatal handshake_failure alert in answer to the ClientHello. */
        data object TlsAlert : Behavior

        /** A close (FIN) once the first bytes arrive. */
        data object Close : Behavior

        /** An abortive close (RST) once the first bytes arrive. */
        data object Abort : Behavior

        /** This HTTP status in answer to the whole upgrade request. */
        data class HttpStatus(val status: Int) : Behavior

        /** No reading at all: the client's sends stall once the buffers between them are full. */
        data object Ignore : Behavior

        /** A WebSocket upgrade (101) in answer to the whole upgrade request, then no more reading. */
        data object UpgradeThenIgnore : Behavior

        /** These bytes in answer to the whole request head, then silence, or a close (FIN); no more reading. */
        class Answer(val bytes: ByteArray, val thenClose: Boolean) : Behavior {
            override fun toString(): String = "${bytes.size} bytes" + if (thenClose) ", then close" else ""
        }

        /** A WebSocket upgrade (101), these bytes 300 ms later (once the client has opened), then silence. */
        class UpgradeThenSend(val bytes: ByteArray) : Behavior {
            override fun toString(): String = "upgrade, then ${bytes.size} bytes"
        }
    }

    /** Whether it answered a client as its behavior says. */
    @Volatile
    var reacted: Boolean = false
        private set

    override fun handle(socket: Socket) {
        if (behavior == Behavior.Ignore) {
            reacted = true
            return
        }
        val input = socket.getInputStream()
        val received = ByteArrayOutputStream()
        val buffer = ByteArray(65_536)
        while (!hasEnough(received.toByteArray())) {
            val count = input.read(buffer)
            if (count < 0) return events.note("the client closed")
            received.write(buffer, 0, count)
        }
        react(socket, received.toByteArray())
    }

    private fun hasEnough(received: ByteArray): Boolean = when (behavior) {
        is Behavior.HttpStatus, Behavior.UpgradeThenIgnore, is Behavior.Answer, is Behavior.UpgradeThenSend ->
            String(received, Charsets.ISO_8859_1).contains("\r\n\r\n")
        Behavior.TlsAlert, Behavior.Close, Behavior.Abort, Behavior.Ignore -> received.isNotEmpty()
    }

    private fun react(socket: Socket, received: ByteArray) {
        events.note("$behavior after ${received.size} bytes")
        reacted = true
        val output = socket.getOutputStream()
        when (behavior) {
            Behavior.TlsAlert -> output.write(HANDSHAKE_FAILURE_ALERT)
            Behavior.Close -> socket.shutdownOutput()
            Behavior.Abort -> {
                socket.setSoLinger(true, 0)
                socket.close()
            }
            is Behavior.HttpStatus -> {
                val reason = REASON_PHRASES[behavior.status] ?: "Error"
                output.write("HTTP/1.1 ${behavior.status} $reason\r\nContent-Length: 0\r\n\r\n".toByteArray())
            }
            Behavior.UpgradeThenIgnore -> output.write(HttpHeads.upgradeAnswer(received))
            is Behavior.Answer -> {
                output.write(behavior.bytes)
                if (behavior.thenClose) socket.shutdownOutput()
            }
            is Behavior.UpgradeThenSend -> {
                output.write(HttpHeads.upgradeAnswer(received))
                timer.schedule(Runnable { quietly { output.write(behavior.bytes) } }, 300, TimeUnit.MILLISECONDS)
            }
            Behavior.Ignore -> Unit
        }
    }

    companion object {
        /** A TLS record: alert (21), version 1.2, length 2, fatal (2), handshake_failure (40). */
        private val HANDSHAKE_FAILURE_ALERT = byteArrayOf(0x15, 0x03, 0x03, 0x00, 0x02, 0x02, 0x28)

        /** Reason phrases (RFC 9110) for the statuses the tests send. */
        private val REASON_PHRASES = mapOf(
            401 to "Unauthorized",
            403 to "Forbidden",
            404 to "Not Found",
            500 to "Internal Server Error",
            503 to "Service Unavailable",
        )

        /** A server listening on a loopback port. */
        fun started(behavior: Behavior): HandshakeBreaker = HandshakeBreaker(behavior).apply { start() }
    }
}

/** TEST-ONLY certificates for the loopback TLS servers, made fresh by okhttp-tls. */
object TestCertificates {
    fun server(commonName: String = "Telemote test server"): HeldCertificate = HeldCertificate.Builder()
        .commonName(commonName)
        .addSubjectAlternativeName("127.0.0.1")
        .addSubjectAlternativeName("localhost")
        .build()

    fun serverContext(certificate: HeldCertificate): SSLContext =
        HandshakeCertificates.Builder().heldCertificate(certificate).build().sslContext()

    /** An RSA-2048 client identity with a self-signed certificate, like the Keystore provider's. */
    fun client(commonName: String = "Telemote test client"): PrivateKeyClientIdentity {
        val held = HeldCertificate.Builder().commonName(commonName).rsa2048().build()
        return PrivateKeyClientIdentity(held.keyPair.private, listOf(held.certificate))
    }

    /**
     * A server context that presents [certificate], asks clients for a certificate from any issuer and
     * adds the leaf they present to [presented]. It takes every client certificate, or with
     * [acceptClients] false refuses every one, as a TV that no longer knows the client does.
     */
    fun recordingServerContext(
        certificate: HeldCertificate,
        presented: MutableList<Bytes>,
        acceptClients: Boolean = true,
    ): SSLContext {
        val keyManager = HandshakeCertificates.Builder().heldCertificate(certificate).build().keyManager
        val anyClient = object : X509ExtendedTrustManager() {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                chain?.firstOrNull()?.let { presented += Bytes.wrap(it.encoded) }
                if (!acceptClients) throw CertificateException("TEST-ONLY: this server refuses every client")
            }

            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
                checkClientTrusted(chain, authType)

            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
                checkClientTrusted(chain, authType)

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit =
                throw CertificateException("a server only")

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?): Unit =
                throw CertificateException("a server only")

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?): Unit =
                throw CertificateException("a server only")

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply { init(arrayOf(keyManager), arrayOf(anyClient), null) }
    }
}

/**
 * A client socket whose peer can vanish without a word. No kernel waits for that here: after
 * [vanish], whatever still arrives makes the read fail as it does once TCP gave up (ETIMEDOUT). A
 * test sends something the server echoes, which wakes the read that waits (closing or shutting down
 * the input does not wake it on every system).
 */
class VanishingSocket : Socket() {
    @Volatile
    private var vanished = false

    fun vanish() {
        vanished = true
    }

    override fun getInputStream(): InputStream = object : FilterInputStream(super.getInputStream()) {
        override fun read(): Int = super.read().also { failIfVanished() }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            super.read(buffer, offset, length).also { failIfVanished() }
    }

    private fun failIfVanished() {
        if (vanished) throw SocketException("Connection timed out")
    }
}

/**
 * Bounded waits for the integration tests, on the real clock. A test that awaits a stuck call
 * directly hangs; these wait from the outside, so a stuck call fails the test on time.
 */
object Waiting {
    /** Checks [condition] every 20 ms until it holds or [limit] passes; returns whether it held. */
    suspend fun poll(limit: Duration, condition: () -> Boolean): Boolean {
        val deadline = TimeSource.Monotonic.markNow() + limit
        while (!condition()) {
            if (deadline.hasPassedNow()) return false
            delay(20.milliseconds)
        }
        return true
    }

    /**
     * Runs [operation] in [scope] and waits up to [limit] for its result: null when it has not
     * finished by then (it is then cancelled, and the caller reports a hang).
     */
    suspend fun <T> outcome(scope: CoroutineScope, limit: Duration, operation: suspend () -> T): Result<T>? {
        val running = scope.async { runCatching { operation() } }
        val result = withTimeoutOrNull(limit) { running.await() }
        if (result == null) running.cancel()
        return result
    }
}
