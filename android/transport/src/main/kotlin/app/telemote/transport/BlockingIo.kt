package app.telemote.transport

import java.io.IOException
import java.net.Socket
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Runs blocking [work] on [dispatcher] and suspends until it returns. Cancelling the caller (or its
 * timeout) runs [onCancel], which must end a blocked [work] at once, for example by closing its
 * socket; the caller does not wait for [work] to notice. What [work] throws reaches the caller.
 */
internal suspend fun <T> runBlockingIo(dispatcher: CoroutineDispatcher, onCancel: () -> Unit, work: () -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { onCancel() }
        dispatcher.asExecutor().execute {
            val result = try {
                Result.success(work())
            } catch (error: Throwable) {
                Result.failure(error)
            }
            continuation.resumeWith(result)
        }
    }

/** Closes this socket, ignoring a failure to: it is closed either way. */
internal fun Socket.closeQuietly() {
    try {
        close()
    } catch (_: IOException) {
        // Already closed, or the peer reset it.
    }
}
