package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import app.telemote.core.CodeFormat
import app.telemote.core.PairingInteraction
import app.telemote.core.PairingPrompt
import app.telemote.core.TVError
import app.telemote.protocols.support.mapTVErrors
import app.telemote.protocols.support.toTVError
import app.telemote.transport.ClientIdentity
import app.telemote.transport.ServerTrust
import app.telemote.transport.StreamConnecting
import app.telemote.transport.StreamConnection
import app.telemote.transport.StreamRequest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext

/**
 * Pairs this remote with the TV on port 6467 (§6), asking the user for the code the TV shows. One
 * instance runs once.
 *
 * A wrong code is caught locally when its check byte does not match, and the user is asked again on
 * the same connection. When the TV refuses the secret (`STATUS_BAD_SECRET`) or closes its code
 * dialog, a new connection makes it show a new code. Nothing here logs codes or secrets.
 */
internal class PairingFlow(
    private val host: String,
    private val port: Int,
    private val clientName: String,
    private val identity: ClientIdentity,
    private val streams: StreamConnecting,
    private val interaction: PairingInteraction,
    /** Called each time a TV starts showing a code, after [PairingInteraction.show]. */
    private val codeShown: suspend () -> Unit,
) {
    /** The attempt number the next code request carries; it grows after a wrong code. */
    private var attempt = 1

    private sealed interface Outcome {
        data object Paired : Outcome

        /** The TV ended this pairing session: start a new one, which shows a new code. */
        data class Restart(val error: TVError) : Outcome
    }

    private sealed interface CodeEvent {
        data class Code(val input: String) : CodeEvent

        data class Message(val message: PoloOuterMessage) : CodeEvent

        data class Failure(val error: TVError) : CodeEvent
    }

    /**
     * Pairs, or throws: [TVError.Cancelled] when the user cancels, [TVError.PairingRejected] when the
     * TV refuses, [TVError.InvalidPairingCode] after too many wrong codes, or a connection error.
     */
    suspend fun run() {
        var lastError: TVError = TVError.Unreachable
        var connections = 0
        while (connections < MAXIMUM_CONNECTIONS && attempt <= MAXIMUM_CODE_REQUESTS) {
            connections += 1
            when (val outcome = pairOnce()) {
                Outcome.Paired -> return
                is Outcome.Restart -> {
                    lastError = outcome.error
                    attempt += 1
                }
            }
        }
        throw lastError
    }

    private suspend fun pairOnce(): Outcome {
        val request = StreamRequest(
            host = host,
            port = port,
            tls = ServerTrust.TrustOnFirstUse(pinnedSha256 = null),
            clientIdentity = identity,
        )
        val connection = mapTVErrors { streams.connect(request) }
        val inbox = MessageInbox<PoloOuterMessage>()
        return coroutineScope {
            val reader = launch { read(connection, inbox) }
            try {
                converse(connection, inbox)
            } finally {
                reader.cancel()
                // Before the scope waits for the reader: a read that waits on a socket ends only when
                // the socket closes, not when its coroutine is cancelled.
                withContext(NonCancellable) { connection.close() }
            }
        }
    }

    private suspend fun converse(connection: StreamConnection, inbox: MessageInbox<PoloOuterMessage>): Outcome {
        val serverCertificate = connection.peerCertificate?.der ?: throw TVError.ProtocolViolation("No server certificate")
        val handshake = PairingHandshake()
        send(PairingHandshake.request(clientName), connection)
        while (true) {
            val message = try {
                inbox.next(REPLY_TIMEOUT)
            } catch (error: TVError) {
                // The TV may close instead of answering a wrong secret (§6.4).
                if (handshake.step != PairingHandshake.Step.SecretSent || error != TVError.Unreachable) throw error
                return Outcome.Restart(error)
            }
            val next = try {
                handshake.receive(message)
            } catch (error: TVError) {
                if (error != TVError.InvalidPairingCode) throw error
                return Outcome.Restart(error)
            }
            when (next) {
                is PairingHandshake.Next.Send -> send(next.message, connection)
                PairingHandshake.Next.EnterCode -> {
                    interaction.show(PairingPrompt.EnterCode(CodeFormat.SIX_HEX))
                    codeShown()
                    val alpha = askForSecret(serverCertificate, inbox) ?: return Outcome.Restart(TVError.Unreachable)
                    try {
                        connection.send(Framing.frame(handshake.secret(alpha).serialized()))
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        // The TV closed its dialog just before the code arrived.
                        return Outcome.Restart(error.toTVError())
                    }
                }
                PairingHandshake.Next.Paired -> return Outcome.Paired
            }
        }
    }

    /**
     * The secret for a code with a matching check byte, or null when the TV ended the session while
     * the user was typing (its dialog timed out or was dismissed).
     */
    private suspend fun askForSecret(serverCertificate: Bytes, inbox: MessageInbox<PoloOuterMessage>): Bytes? {
        while (true) {
            if (attempt > MAXIMUM_CODE_REQUESTS) throw TVError.InvalidPairingCode
            when (val event = nextCodeEvent(inbox)) {
                is CodeEvent.Code -> {
                    secret(event.input, serverCertificate)?.let { return it }
                    attempt += 1
                }
                is CodeEvent.Message -> {
                    PairingHandshake.check(event.message.status)
                    throw TVError.ProtocolViolation("Unexpected pairing message")
                }
                is CodeEvent.Failure -> {
                    if (event.error != TVError.Unreachable) throw event.error
                    return null
                }
            }
        }
    }

    /** The secret for what the user typed, or null for a code that cannot be right. */
    private fun secret(input: String, serverCertificate: Bytes): Bytes? {
        val normalized = CodeFormat.SIX_HEX.normalized(input) ?: return null
        return try {
            PairingSecret.secret(PairingCode.parse(normalized), identity.certificateDer, serverCertificate)
        } catch (_: PairingCodeException) {
            null
        }
    }

    /** The user's code, or what the TV did first while the user was typing. */
    private suspend fun nextCodeEvent(inbox: MessageInbox<PoloOuterMessage>): CodeEvent = coroutineScope {
        val current = attempt
        val code = async { interaction.requestCode(CodeFormat.SIX_HEX, current) }
        val fromTV = async {
            try {
                CodeEvent.Message(inbox.next(timeout = null))
            } catch (error: TVError) {
                CodeEvent.Failure(error)
            }
        }
        try {
            select {
                code.onAwait { CodeEvent.Code(it) }
                fromTV.onAwait { it }
            }
        } finally {
            code.cancel()
            fromTV.cancel()
        }
    }

    private suspend fun send(message: PoloOuterMessage, connection: StreamConnection) {
        mapTVErrors { connection.send(Framing.frame(message.serialized())) }
    }

    /** Reads pairing messages until the connection ends. A malformed message ends the session. */
    private suspend fun read(connection: StreamConnection, inbox: MessageInbox<PoloOuterMessage>) {
        val decoder = FrameDecoder()
        try {
            connection.incoming.collect { chunk ->
                for (payload in decoder.append(chunk)) {
                    inbox.deliver(PoloOuterMessage.decode(payload))
                }
            }
            inbox.close(TVError.Unreachable)
        } catch (error: CancellationException) {
            inbox.close(TVError.Cancelled)
            throw error
        } catch (error: WireException) {
            inbox.close(error.error.tvError)
        } catch (error: Exception) {
            inbox.close(error.toTVError())
        }
    }

    companion object {
        /** Pairing connections before giving up. */
        const val MAXIMUM_CONNECTIONS: Int = 5

        /** Codes asked from the user before giving up, over all connections. */
        const val MAXIMUM_CODE_REQUESTS: Int = 10

        /** How long the TV may take to answer one pairing message. The user types without a limit. */
        val REPLY_TIMEOUT = 10.seconds
    }
}
