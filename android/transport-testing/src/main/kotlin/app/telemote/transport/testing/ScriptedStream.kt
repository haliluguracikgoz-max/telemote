// Ported from ios/Packages/Transport/Sources/TransportTesting/ScriptedStream.swift.
package app.telemote.transport.testing

import app.telemote.core.Bytes
import app.telemote.transport.PeerCertificate
import app.telemote.transport.StreamConnection
import app.telemote.transport.TransportError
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

/** One step of a scripted byte-stream conversation (TCP or TLS), seen from the TV. */
sealed interface StreamScriptStep {
    /**
     * Wait until the adapter has sent exactly these bytes next. They may arrive split over several
     * `send` calls or joined with the bytes of the next step.
     */
    data class Expect(val bytes: Bytes) : StreamScriptStep

    /** Send bytes to the adapter. */
    data class Reply(val bytes: Bytes) : StreamScriptStep

    /** Do nothing for this long (the connection's `pause` function does the waiting). */
    data class Pause(val duration: Duration) : StreamScriptStep

    /** End the connection cleanly: the adapter's bytes complete. */
    data object Close : StreamScriptStep

    /** Drop the connection: the adapter's bytes throw [error]. */
    data class Fail(val error: TransportError) : StreamScriptStep
}

/**
 * A TCP or TLS peer that follows a script, like [ScriptedWebSocketConnection] for raw bytes. Pass the
 * test's `backgroundScope` as [scope].
 *
 * @param strict count bytes the adapter sends after the last step as violations.
 * @param pause how `Pause` steps wait.
 */
class ScriptedStreamConnection(
    steps: List<StreamScriptStep>,
    scope: CoroutineScope,
    override val peerCertificate: PeerCertificate? = null,
    strict: Boolean = true,
    pause: suspend (Duration) -> Unit = { delay(it) },
) : StreamConnection {
    private val progress = ScriptProgress<Bytes>()
    private val inbox = Channel<Bytes>(Channel.UNLIMITED)
    private val outbox = Channel<Bytes>(Channel.UNLIMITED)

    override val incoming: Flow<Bytes> = inbox.receiveAsFlow()

    private val runner: Job = scope.launch {
        StreamScriptRunner(inbox, progress, pause).run(steps, outbox, strict)
    }

    /** Every chunk the adapter sent, in order. */
    val sent: List<Bytes> get() = progress.sent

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

    override suspend fun send(data: Bytes) {
        if (!progress.record(data)) throw TransportError.Closed
        outbox.trySend(data)
    }

    override suspend fun close() {
        progress.markClosed()
        outbox.close()
        inbox.close()
    }
}

/** Plays the steps of a byte-stream script. */
internal class StreamScriptRunner(
    private val inbox: SendChannel<Bytes>,
    private val progress: ScriptProgress<Bytes>,
    private val pause: suspend (Duration) -> Unit,
) {
    suspend fun run(steps: List<StreamScriptStep>, adapterBytes: ReceiveChannel<Bytes>, strict: Boolean) {
        var pending = Bytes.EMPTY
        for ((index, step) in steps.withIndex()) {
            when (step) {
                is StreamScriptStep.Expect -> {
                    val expected = step.bytes
                    while (pending.size < expected.size) {
                        val chunk = adapterBytes.receiveCatching().getOrNull()
                        if (chunk == null) {
                            val wanted = ScriptDescription.hex(expected)
                            val got = ScriptDescription.hex(pending)
                            progress.violate("step ${index + 1}: expected $wanted, but the adapter closed after $got")
                            progress.finish()
                            return
                        }
                        pending += chunk
                    }
                    val actual = pending.copyOfRange(0, expected.size)
                    pending = pending.copyOfRange(expected.size, pending.size)
                    if (actual != expected) {
                        val wanted = ScriptDescription.hex(expected)
                        progress.violate("step ${index + 1}: expected $wanted, got ${ScriptDescription.hex(actual)}")
                    }
                }
                is StreamScriptStep.Reply -> inbox.trySend(step.bytes)
                is StreamScriptStep.Pause -> {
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
                StreamScriptStep.Close -> {
                    end(null)
                    return
                }
                is StreamScriptStep.Fail -> {
                    end(step.error)
                    return
                }
            }
        }
        progress.finish()
        if (strict && !pending.isEmpty()) {
            progress.violate("after the script: unexpected ${ScriptDescription.hex(pending)}")
        }
        for (chunk in adapterBytes) {
            if (strict) {
                progress.violate("after the script: unexpected ${ScriptDescription.hex(chunk)}")
            }
        }
    }

    private fun end(error: TransportError?) {
        progress.markClosed()
        inbox.close(error)
        progress.finish()
    }
}
