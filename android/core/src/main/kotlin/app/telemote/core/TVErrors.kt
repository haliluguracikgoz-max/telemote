package app.telemote.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * This error as a [TVError]: cancellation becomes [TVError.Cancelled], an expired timeout
 * [TVError.TimedOut], anything unexpected a protocol violation with a static description.
 */
internal fun Throwable.asTVError(): TVError = when (this) {
    is TVError -> this
    is TimeoutCancellationException -> TVError.TimedOut
    is CancellationException -> TVError.Cancelled
    else -> TVError.ProtocolViolation("Unexpected error")
}

/**
 * Runs adapter code and turns its failures into [TVError]s. The caller's own cancellation stays a
 * [CancellationException]; a cancellation from inside the adapter while the caller is still active
 * becomes [TVError.Cancelled].
 */
internal suspend inline fun <T> tvErrors(block: () -> T): T = try {
    block()
} catch (error: Exception) {
    if (error is CancellationException && error !is TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
    }
    throw error.asTVError()
}

/** Closes the controller even when the caller is cancelled; a failure to close is ignored. */
internal suspend fun TVController.close() {
    withContext(NonCancellable) {
        try {
            disconnect()
        } catch (_: Exception) {
            // Nothing left to do with a controller that cannot even close.
        }
    }
}

/**
 * The TV may answer if we try again later. Not an unanswered prompt on the TV
 * ([TVError.PairingTimedOut]): another attempt would make the TV ask again, and the app never asks
 * for the TV's approval on its own (#21).
 */
internal val TVError.isTransient: Boolean
    get() = this == TVError.Unreachable || this == TVError.ConnectionRefused || this == TVError.TimedOut ||
        this is TVError.ProtocolViolation

/**
 * Nothing came back from the TV: it is off, or on and cannot be reached (#28). A TV that refuses the
 * connection was reached.
 */
internal val TVError.isNoAnswer: Boolean
    get() = this == TVError.Unreachable || this == TVError.TimedOut
