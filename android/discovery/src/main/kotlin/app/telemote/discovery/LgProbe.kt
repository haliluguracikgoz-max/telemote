// Ported from ios/Packages/Discovery/Sources/Discovery/Probe/LGProbe.swift.
package app.telemote.discovery

import app.telemote.transport.ServerTrust
import app.telemote.transport.TransportError
import app.telemote.transport.WebSocketConnecting
import app.telemote.transport.WebSocketConnection
import app.telemote.transport.WebSocketMessage
import app.telemote.transport.WebSocketRequest
import java.net.URI
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.withContext

/**
 * One attempt to identify an LG webOS TV on one WebSocket endpoint: `hello`, then the optional
 * `getSystemInfo`. What it learned is kept even when the deadline cuts the second step short. Each
 * step reads at most [MESSAGES_PER_STEP] messages, so a flooding device cannot keep it busy.
 */
internal class LgProbe(
    private val url: URI?,
    private val trust: ServerTrust,
    private val host: String,
    private val timeout: Duration,
) {
    sealed interface Attempt {
        data class Identified(val candidate: DeviceCandidate) : Attempt

        /** The port refused the connection: the host exists. */
        data object Refused : Attempt

        /** Something accepted the connection but did not answer like an LG TV. */
        data object Responded : Attempt

        data object Failed : Attempt

        val outcome: BrandOutcome
            get() = when (this) {
                is Identified -> BrandOutcome(candidate, true)
                Refused -> BrandOutcome.REFUSAL
                Responded -> BrandOutcome(null, true)
                Failed -> BrandOutcome(null, false)
            }
    }

    suspend fun run(connector: WebSocketConnecting): Attempt {
        val url = url ?: return Attempt.Failed
        val state = AtomicReference<Attempt>(Attempt.Failed)
        val request = WebSocketRequest(url = url, trust = trust, connectTimeout = timeout)
        withDeadline(timeout) { exchange(request, connector, state) }
        return state.get()
    }

    private suspend fun exchange(request: WebSocketRequest, connector: WebSocketConnecting, state: AtomicReference<Attempt>) {
        val connection = try {
            connector.connect(request)
        } catch (error: TransportError.ConnectionRefused) {
            state.set(Attempt.Refused)
            return
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            state.set(Attempt.Failed)
            return
        }
        state.set(Attempt.Responded)
        try {
            Handshake(connection, host, state).run()
        } finally {
            withContext(NonCancellable) { connection.close() }
        }
    }

    /** The two steps over one connection's messages, read one at a time as they arrive. */
    private class Handshake(
        private val connection: WebSocketConnection,
        private val host: String,
        private val state: AtomicReference<Attempt>,
    ) {
        private var identified: DeviceCandidate? = null
        private var read = 0

        suspend fun run() {
            try {
                connection.send(WebSocketMessage.Text(LgHandshake.HELLO))
                connection.messages.transformWhile<WebSocketMessage, Unit> { message -> handle(message) }.collect()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // A failed socket ends the attempt with what it learned.
            }
        }

        /** Handles one TV message; false when the handshake is over. */
        private suspend fun handle(message: WebSocketMessage): Boolean {
            read += 1
            val text = (message as? WebSocketMessage.Text)?.text
            val candidate = identified
            if (candidate == null) {
                val hello = text?.let(LgHandshake::parseHello) ?: return read < MESSAGES_PER_STEP
                val found = CandidateFactory.lg(hello, modelName = null, host = host)
                identified = found
                state.set(Attempt.Identified(found))
                read = 0
                connection.send(WebSocketMessage.Text(LgHandshake.SYSTEM_INFO_REQUEST))
                return true
            }
            if (text == null || !LgHandshake.isSystemInfoReply(text)) return read < MESSAGES_PER_STEP
            val model = LgHandshake.modelName(text) ?: return false
            state.set(Attempt.Identified(candidate.copy(model = model, name = RankedName.of(model, RankedName.Rank.Model))))
            return false
        }
    }

    private companion object {
        const val MESSAGES_PER_STEP = 8
    }
}
