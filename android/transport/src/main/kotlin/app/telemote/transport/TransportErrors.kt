// Ported from NetworkErrors in ios/Packages/Transport/Sources/Transport/Apple/NetworkSupport.swift.
package app.telemote.transport

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLException

/** A [TransportError] carried through code that only lets [IOException]s through (OkHttp, streams). */
internal class TransportFailure(val error: TransportError) : IOException(error.message) {
    override fun fillInStackTrace(): Throwable = this
}

/** Maps JVM and Android (Conscrypt) network exceptions to [TransportError]. */
internal object TransportErrors {
    /** Messages of a peer that closed or reset the connection, from the JDK and from Conscrypt. */
    private val closedMarkers = listOf(
        "closed by peer",
        "connection reset",
        "reset by peer",
        "broken pipe",
        "remote host terminated the handshake",
        "peer shut down",
        "socket closed",
        "socket is closed",
        "connection abort",
        "unexpected end of stream",
        "i/o error during system call",
    )

    /**
     * The system's text for ETIMEDOUT, in the JDK's and in Android's messages: the peer of an open
     * connection stopped answering, and TCP gave up on it ([SocketBinding.connected] sets when).
     */
    private const val PEER_VANISHED = "connection timed out"

    /**
     * The error for [error]. A TLS rejection recorded in [record] wins; then a [TransportFailure] or
     * [TransportError] anywhere in the cause chain; then a timeout, ours or TCP's own, which says
     * nothing about TLS even when the TLS layer wraps it; then the platform exception. A
     * peer that closes or resets the connection is [TransportError.Closed], even during a TLS
     * handshake: an Android TV that drops a connection must not look like one that refused our
     * certificate with an alert (docs/protocols/androidtv.md section 9). Alerts and other TLS failures
     * are [TransportError.TlsHandshakeFailed].
     */
    fun from(error: Throwable, record: TlsHandshakeRecord? = null): TransportError {
        record?.rejection?.let { return it }
        val chain = generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }.take(16).toList()
        chain.firstNotNullOfOrNull { (it as? TransportFailure)?.error ?: it as? TransportError }?.let { return it }
        // A timeout closes the socket, so "socket closed" is often the cause of OkHttp's "timeout":
        // the timeout wins.
        val timedOut = chain.any {
            it is SocketTimeoutException || (it is InterruptedIOException && it.mentions("timeout")) ||
                it.mentions(PEER_VANISHED)
        }
        if (timedOut) return TransportError.TimedOut
        if (chain.any { it is SSLException }) return tlsError(chain)
        if (chain.any { it is ConnectException && it.mentions("refused") }) return TransportError.ConnectionRefused
        if (chain.any { it is EOFException || (it is SocketException && it.mentionsAny(closedMarkers)) }) {
            return TransportError.Closed
        }
        val unreachable = chain.any {
            it is NoRouteToHostException || it is UnknownHostException || it is PortUnreachableException
        }
        if (unreachable) {
            return TransportError.ConnectionFailed
        }
        if (chain.any { it.mentionsAny(closedMarkers) }) return TransportError.Closed
        return TransportError.ConnectionFailed
    }

    private fun tlsError(chain: List<Throwable>): TransportError = when {
        chain.any { it.mentions("alert") } -> TransportError.TlsHandshakeFailed
        chain.any { it is EOFException || it.mentionsAny(closedMarkers) } -> TransportError.Closed
        chain.any { it.mentions("timed out") } -> TransportError.TimedOut
        else -> TransportError.TlsHandshakeFailed
    }

    private fun Throwable.mentions(text: String): Boolean =
        message?.lowercase(Locale.ROOT)?.contains(text) == true

    private fun Throwable.mentionsAny(texts: List<String>): Boolean {
        val lowered = message?.lowercase(Locale.ROOT) ?: return false
        return texts.any { lowered.contains(it) }
    }
}
