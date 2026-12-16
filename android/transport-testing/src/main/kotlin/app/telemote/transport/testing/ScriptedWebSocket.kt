// Ported from ios/Packages/Transport/Sources/TransportTesting/ScriptedWebSocket.swift.
// Scripted WebSocket peers: a "TV" that checks what the adapter sends and answers as recorded,
// usually built from a fixture transcript (WebSocketTranscript).
package app.telemote.transport.testing

import app.telemote.core.Bytes
import app.telemote.transport.PeerCertificate
import app.telemote.transport.TransportError
import app.telemote.transport.WebSocketConnection
import app.telemote.transport.WebSocketMessage
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** One step of a scripted WebSocket conversation, seen from the TV. */
sealed interface WebSocketScriptStep {
    /** Wait for the adapter's next message and check it. */
    data class Expect(val matcher: WebSocketMatcher) : WebSocketScriptStep

    /** Send a message to the adapter. */
    data class Reply(val message: WebSocketMessage) : WebSocketScriptStep

    /** Do nothing for this long (the connection's `pause` function does the waiting). */
    data class Pause(val duration: Duration) : WebSocketScriptStep

    /** Close the connection cleanly: the adapter's messages complete. */
    data object Close : WebSocketScriptStep

    /** Drop the connection: the adapter's messages throw [error]. */
    data class Fail(val error: TransportError) : WebSocketScriptStep
}

/** A check on one message the adapter sent. */
class WebSocketMatcher(
    val description: String,
    private val predicate: (WebSocketMessage) -> Boolean,
) {
    fun matches(message: WebSocketMessage): Boolean = predicate(message)

    override fun toString(): String = description

    companion object {
        /** Any message. */
        val anything: WebSocketMatcher = WebSocketMatcher("any message") { true }

        /** A text message with exactly this text. */
        fun text(expected: String): WebSocketMatcher =
            WebSocketMatcher("text ${ScriptDescription.clipped(expected)}") { it == WebSocketMessage.Text(expected) }

        /** A binary message with exactly these bytes. */
        fun binary(expected: Bytes): WebSocketMatcher =
            WebSocketMatcher("binary ${ScriptDescription.hex(expected)}") { it == WebSocketMessage.Binary(expected) }

        /**
         * A text message holding JSON equal to [expected]; key order, whitespace and number spelling
         * do not matter.
         */
        fun json(expected: FixtureJson): WebSocketMatcher =
            WebSocketMatcher("JSON ${ScriptDescription.clipped(expected.jsonText)}") {
                ScriptDescription.json(it) == expected
            }

        /** A text message holding JSON that contains [expected] (see [FixtureJson.contains]). */
        fun jsonContaining(expected: FixtureJson): WebSocketMatcher =
            WebSocketMatcher("JSON containing ${ScriptDescription.clipped(expected.jsonText)}") {
                ScriptDescription.json(it)?.contains(expected) ?: false
            }
    }
}

/**
 * A WebSocket peer that follows a script. Mismatches are collected in [violations] instead of
 * stopping the test, so check them at the end:
 *
 *     assertEquals(emptyList(), connection.end())
 *
 * The script runs in [scope]: in `runTest`, pass `backgroundScope`, so `Pause` steps run on virtual
 * time and the script never outlives the test. A script that waits for a message the adapter never
 * sends waits until the adapter closes the connection (or the scope ends).
 *
 * @param strict count messages the adapter sends after the last step as violations.
 * @param pause how `Pause` steps wait.
 */
class ScriptedWebSocketConnection(
    steps: List<WebSocketScriptStep>,
    scope: CoroutineScope,
    override val peerCertificate: PeerCertificate? = null,
    strict: Boolean = true,
    pause: suspend (Duration) -> Unit = { delay(it) },
) : WebSocketConnection {
    private val progress = ScriptProgress<WebSocketMessage>()
    private val inbox = Channel<WebSocketMessage>(Channel.UNLIMITED)
    private val outbox = Channel<WebSocketMessage>(Channel.UNLIMITED)

    override val messages: Flow<WebSocketMessage> = inbox.receiveAsFlow()

    private val runner: Job = scope.launch {
        WebSocketScriptRunner(inbox, progress, pause).run(steps, outbox, strict)
    }

    /** Everything the adapter sent, in order. */
    val sent: List<WebSocketMessage> get() = progress.sent

    /** What went wrong, in order; empty when the adapter followed the script. */
    val violations: List<String> get() = progress.violations

    /** True once every step ran, or the script ended early (`Close`, `Fail`, or the adapter closed). */
    val isFinished: Boolean get() = progress.isFinished

    /** True once the adapter called [close] or a `Close` or `Fail` step ran. */
    val closed: Boolean get() = progress.isClosed

    /** Returns once the script has finished. */
    suspend fun waitUntilFinished() {
        progress.waitUntilFinished()
    }

    /**
     * Closes the connection as the adapter would, waits until the script has handled everything the
     * adapter sent (and any pause in progress), and returns the violations. A step still waiting for
     * the adapter counts as a violation.
     */
    suspend fun end(): List<String> {
        close()
        runner.join()
        return violations
    }

    override suspend fun send(message: WebSocketMessage) {
        if (!progress.record(message)) throw TransportError.Closed
        outbox.trySend(message)
    }

    override suspend fun close() {
        progress.markClosed()
        outbox.close()
        inbox.close()
    }
}

/** Plays the steps of a WebSocket script. */
internal class WebSocketScriptRunner(
    private val inbox: SendChannel<WebSocketMessage>,
    private val progress: ScriptProgress<WebSocketMessage>,
    private val pause: suspend (Duration) -> Unit,
) {
    suspend fun run(steps: List<WebSocketScriptStep>, adapterMessages: ReceiveChannel<WebSocketMessage>, strict: Boolean) {
        for ((index, step) in steps.withIndex()) {
            when (step) {
                is WebSocketScriptStep.Expect -> {
                    val message = adapterMessages.receiveCatching().getOrNull()
                    if (message == null) {
                        progress.violate("step ${index + 1}: expected ${step.matcher}, but the adapter closed the connection")
                        progress.finish()
                        return
                    }
                    if (!step.matcher.matches(message)) {
                        progress.violate("step ${index + 1}: expected ${step.matcher}, got ${ScriptDescription.message(message)}")
                    }
                }
                is WebSocketScriptStep.Reply -> inbox.trySend(step.message)
                is WebSocketScriptStep.Pause -> {
                    try {
                        pause(step.duration)
                    } catch (error: CancellationException) {
                        progress.finish()
                        throw error
                    } catch (_: Exception) {
                        progress.finish()
                        return
                    }
                }
                WebSocketScriptStep.Close -> {
                    end(null)
                    return
                }
                is WebSocketScriptStep.Fail -> {
                    end(step.error)
                    return
                }
            }
        }
        progress.finish()
        for (message in adapterMessages) {
            if (strict) {
                progress.violate("after the script: unexpected ${ScriptDescription.message(message)}")
            }
        }
    }

    private fun end(error: TransportError?) {
        progress.markClosed()
        inbox.close(error)
        progress.finish()
    }
}
