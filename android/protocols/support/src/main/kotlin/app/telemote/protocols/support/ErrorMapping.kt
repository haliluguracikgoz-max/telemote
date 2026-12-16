// Ported from ios/Packages/Protocols/Sources/ProtocolSupport/ErrorMapping.swift.
package app.telemote.protocols.support

import app.telemote.core.TVError
import app.telemote.transport.TofuFailure
import app.telemote.transport.TransportError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/**
 * The [TVError] the UI shows for any error an adapter meets (transport, decoding, cancellation).
 * The text stays static: never a payload, address or token.
 *
 * A coroutine that is itself being cancelled must rethrow its [CancellationException] rather than
 * this mapping: Kotlin cancellation travels as that exception (see [mapTVErrors]).
 */
fun Throwable.toTVError(): TVError = when (this) {
    is TVError -> this
    is TransportError -> toTVError()
    // A `withTimeout` the adapter called ran out.
    is TimeoutCancellationException -> TVError.TimedOut
    is CancellationException -> TVError.Cancelled
    // kotlinx.serialization's SerializationException is an IllegalArgumentException, and so is a
    // value a contract type refuses while decoding.
    is IllegalArgumentException -> TVError.ProtocolViolation("Undecodable message")
    else -> TVError.Unreachable
}

/** The [TVError] for a transport failure. */
fun TransportError.toTVError(): TVError = when (this) {
    TransportError.InvalidUrl, TransportError.ConnectionFailed, TransportError.Closed -> TVError.Unreachable
    TransportError.ConnectionRefused -> TVError.ConnectionRefused
    TransportError.TimedOut -> TVError.TimedOut
    is TransportError.Tls -> when (failure) {
        TofuFailure.CertificateChanged -> TVError.CertificateChanged
        TofuFailure.UntrustedHost -> TVError.UntrustedHost
    }
    TransportError.TlsHandshakeFailed -> TVError.ProtocolViolation("TLS handshake failed")
    TransportError.ResponseTooLarge -> TVError.ProtocolViolation("Response too large")
    TransportError.UnsupportedOnThisPlatform -> TVError.Unsupported
}

/**
 * Runs [block] and rethrows any failure as a [TVError] ([toTVError]), except the cancellation of
 * the calling coroutine, which stays a [CancellationException]. A `withTimeout` inside [block]
 * that runs out becomes [TVError.TimedOut].
 */
suspend inline fun <T> mapTVErrors(block: suspend () -> T): T =
    try {
        block()
    } catch (_: TimeoutCancellationException) {
        throw TVError.TimedOut
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        throw error.toTVError()
    }
