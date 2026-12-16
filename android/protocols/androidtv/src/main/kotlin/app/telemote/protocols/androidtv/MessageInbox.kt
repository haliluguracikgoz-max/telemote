package app.telemote.protocols.androidtv

import app.telemote.core.TVError
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Messages from one connection, in order, for one consumer. A reader coroutine calls [deliver] for
 * each message and [close] when the connection ends; [next] waits for the next message. After
 * [close], buffered messages still come out first, then every [next] throws the close error.
 */
internal class MessageInbox<M : Any> {
    private val channel = Channel<M>(MAXIMUM_BUFFERED_MESSAGES)

    fun deliver(message: M) {
        val result = channel.trySend(message)
        if (result.isFailure && !result.isClosed) {
            // The consumer stopped reading.
            close(TVError.ProtocolViolation("Too many messages"))
        }
    }

    /** Ends the inbox. Only the first error counts. */
    fun close(error: TVError) {
        channel.close(error)
    }

    /**
     * The next message. Throws [TVError.TimedOut] after [timeout] (null waits as long as it takes) or
     * the close error; a cancelled wait throws [CancellationException] and leaves the next message
     * for the next wait. A message that arrives as the wait times out may be dropped.
     */
    suspend fun next(timeout: Duration?): M {
        try {
            if (timeout == null) return channel.receive()
            return withTimeoutOrNull(timeout) { channel.receive() } ?: throw TVError.TimedOut
        } catch (error: CancellationException) {
            throw error
        } catch (error: TVError) {
            throw error
        } catch (_: Exception) {
            throw TVError.Unreachable
        }
    }

    companion object {
        /** More buffered messages than this means the consumer stopped reading: the inbox closes. */
        const val MAXIMUM_BUFFERED_MESSAGES: Int = 64
    }
}
