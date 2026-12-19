// The counterpart of NetworkErrorMappingTests in
// ios/Packages/Transport/Tests/TransportTests/Integration/HandshakeFailureTests.swift, for the JDK's
// and Android's (Conscrypt) exceptions.
package app.telemote.transport

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class TransportErrorsTest {
    private fun cause(error: Throwable, cause: Throwable): Throwable = error.apply { initCause(cause) }

    @Test
    fun peerClosesAreClosedAndAlertsFailTheHandshake() {
        val cases = listOf(
            // JDK
            SSLHandshakeException("Received fatal alert: handshake_failure") to TransportError.TlsHandshakeFailed,
            cause(SSLHandshakeException("Remote host terminated the handshake"), EOFException("SSL peer shut down incorrectly")) to
                TransportError.Closed,
            SocketException("Connection reset") to TransportError.Closed,
            SSLHandshakeException("PKIX path building failed") to TransportError.TlsHandshakeFailed,
            SSLPeerUnverifiedException("the certificate does not match the host") to TransportError.TlsHandshakeFailed,
            cause(SSLHandshakeException("Couldn't kickstart handshaking"), SocketTimeoutException("Read timed out")) to
                TransportError.TimedOut,
            // Conscrypt
            SSLHandshakeException(
                "Read error: ssl=0x7b: Failure in SSL library, usually a protocol error\n" +
                    "error:10000410:SSL routines:OPENSSL_internal:SSLV3_ALERT_HANDSHAKE_FAILURE",
            ) to TransportError.TlsHandshakeFailed,
            SSLHandshakeException("Connection closed by peer") to TransportError.Closed,
            SSLException("Read error: ssl=0x7b: I/O error during system call, Connection reset by peer") to TransportError.Closed,
        )
        for ((error, expected) in cases) {
            assertEquals(expected, TransportErrors.from(error), error.toString())
        }
    }

    /**
     * ETIMEDOUT: the peer of an open connection vanished and TCP gave up on it. That is a connection
     * lost to a timeout, also where the TLS layer wraps it, and never a failed handshake: an adapter
     * would take that for a lost pairing.
     */
    @Test
    fun aVanishedPeerTimesOut() {
        val errors = listOf(
            // Plain, and over TLS since Android 10, whose TLS socket reads through the plain one.
            SocketException("Connection timed out"),
            SocketException("Connection timed out (Read failed)"),
            SocketException("recvfrom failed: ETIMEDOUT (Connection timed out)"),
            // The TLS socket of Android 8 and 9.
            SSLException("Read error: ssl=0x7b: I/O error during system call, Connection timed out"),
            SSLException("Write error: ssl=0x7b: I/O error during system call, Connection timed out"),
            // JDK
            cause(SSLException("Connection timed out"), SocketException("Connection timed out")),
        )
        for (error in errors) {
            assertEquals(TransportError.TimedOut, TransportErrors.from(error), error.toString())
            assertEquals(TransportError.TimedOut, TransportErrors.from(error, TlsHandshakeRecord()), error.toString())
        }
    }

    @Test
    fun socketFailures() {
        val cases = listOf(
            SocketTimeoutException("connect timed out") to TransportError.TimedOut,
            // The system's own limit for a connect, should it come first.
            ConnectException("isConnected failed: ETIMEDOUT (Connection timed out)") to TransportError.TimedOut,
            InterruptedIOException("timeout") to TransportError.TimedOut,
            // OkHttp's call timeout closes the socket and wraps what that did to the exchange.
            cause(InterruptedIOException("timeout"), SocketException("Socket closed")) to TransportError.TimedOut,
            cause(InterruptedIOException("timeout"), SSLException("Connection closed by peer")) to TransportError.TimedOut,
            ConnectException("Connection refused") to TransportError.ConnectionRefused,
            cause(ConnectException("Failed to connect to /127.0.0.1:1"), ConnectException("Connection refused: connect")) to
                TransportError.ConnectionRefused,
            ConnectException("Network is unreachable (connect failed)") to TransportError.ConnectionFailed,
            NoRouteToHostException("No route to host") to TransportError.ConnectionFailed,
            UnknownHostException("tv.invalid") to TransportError.ConnectionFailed,
            EOFException() to TransportError.Closed,
            cause(IOException("unexpected end of stream on http://127.0.0.1:8001/..."), EOFException("\\n not found: limit=0")) to
                TransportError.Closed,
            SocketException("Broken pipe") to TransportError.Closed,
            SocketException("Software caused connection abort: recv failed") to TransportError.Closed,
            SocketException("Socket closed") to TransportError.Closed,
            ProtocolException("Expected 'Sec-WebSocket-Accept' header value") to TransportError.ConnectionFailed,
            IllegalStateException("anything else") to TransportError.ConnectionFailed,
        )
        for ((error, expected) in cases) {
            assertEquals(expected, TransportErrors.from(error), error.toString())
        }
    }

    @Test
    fun carriedErrorsAndRecordedRejectionsWin() {
        val carried = cause(IOException("wrapped"), TransportFailure(TransportError.ResponseTooLarge))
        assertEquals(TransportError.ResponseTooLarge, TransportErrors.from(carried))
        assertEquals(TransportError.InvalidUrl, TransportErrors.from(cause(IOException("wrapped"), TransportError.InvalidUrl)))
        val record = TlsHandshakeRecord().apply { rejection = TransportError.Tls(TofuFailure.CertificateChanged) }
        val alert = SSLHandshakeException("Received fatal alert: certificate_unknown")
        assertEquals(TransportError.Tls(TofuFailure.CertificateChanged), TransportErrors.from(alert, record))
        assertEquals(TransportError.TlsHandshakeFailed, TransportErrors.from(alert, TlsHandshakeRecord()))
    }

    @Test
    fun causeLoopsEnd() {
        val first = IOException("first")
        val second = IOException("second", first)
        first.initCause(second)
        assertEquals(TransportError.ConnectionFailed, TransportErrors.from(first))
    }
}
