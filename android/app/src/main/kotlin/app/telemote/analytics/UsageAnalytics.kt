package app.telemote.analytics

import app.telemote.backend.AnalyticsEvent
import app.telemote.backend.BackendClient
import app.telemote.backend.BackendError
import app.telemote.backend.BackendException
import app.telemote.backend.EventBatchResult
import app.telemote.backend.TelemetryClient
import app.telemote.features.onboarding.AnalyticsConsentPrompt
import java.io.File
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sends what [UsageAnalytics] records: the backend in the app, a fake in tests. */
interface TelemetrySending {
    suspend fun sendEvents(client: TelemetryClient, events: List<AnalyticsEvent>): EventBatchResult
}

/** This backend client as the sender of usage events. */
fun BackendClient.asTelemetrySender(): TelemetrySending {
    val backend = this
    return object : TelemetrySending {
        override suspend fun sendEvents(client: TelemetryClient, events: List<AnalyticsEvent>): EventBatchResult =
            backend.sendEvents(client, events)
    }
}

/**
 * Consented usage events (ADR 0004, #25), as on iOS. While the user shares usage and diagnostics it
 * queues events at the server clock's time and sends them in batches of up to 100, by the rules of
 * docs/API.md: an answer ends a batch and a 413 drops it; a 429 (after its Retry-After), a 5xx (after
 * five minutes), a network failure or a missing session (after a minute) keeps it for a later try.
 * Turning sharing off deletes everything waiting before [setSharing] returns.
 *
 * MetricKit diagnostics have no Android counterpart: the server takes MetricKit kinds only.
 *
 * Safe to call from any thread. The app keeps one per process.
 *
 * @param queueFile where the waiting events live; null keeps them in memory (tests).
 * @param serverNow the server clock's time, for the events' `at`.
 * @param scope where a full queue starts sending by itself (the app's process scope).
 * @param dispatcher where sending runs (the app passes `Dispatchers.IO`).
 * @param timeSource measures the waits after a failure.
 */
class UsageAnalytics(
    val consent: UsageSharingConsent,
    private val sender: TelemetrySending,
    client: TelemetryClient,
    queueFile: File?,
    private val serverNow: () -> Instant,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) {
    private val lock = Any()
    private val queue = EventQueue(queueFile)

    @Volatile private var client: TelemetryClient = client

    /** No sending before this mark, after a failure the server or the network asked to wait out. */
    private var notBefore: ComparableTimeMark? = null
    private var isSending = false

    /**
     * Changes whenever everything waiting is deleted, so that the answer to a batch sent before
     * removes nothing newer.
     */
    private var generation = 0

    init {
        if (!consent.isSharing) {
            // Left over from a crash between an off and the deletion: never sent.
            synchronized(lock) { queue.removeAll() }
        }
    }

    /** The events waiting, oldest first. */
    val queuedEvents: List<AnalyticsEvent> get() = synchronized(lock) { queue.events }

    /** Onboarding's "Share usage and diagnostics" step over this consent: shown until the user answers. */
    val consentPrompt: AnalyticsConsentPrompt
        get() = AnalyticsConsentPrompt(isNeeded = { consent.answer.value == null }, record = ::setSharing)

    /** Records the answer. Off deletes what waits to be sent before it returns. */
    fun setSharing(isOn: Boolean) {
        synchronized(lock) {
            consent.record(isOn)
            if (!isOn) discardLocked()
        }
    }

    /** Queues [event] while the user shares; otherwise it is not recorded at all. */
    fun record(event: UsageEvent) {
        if (!consent.isSharing) return
        val wire = event.event(serverNow())
        val waiting = synchronized(lock) {
            if (!consent.isSharing) return
            queue.append(wire)
            queue.events.size
        }
        if (waiting >= SEND_THRESHOLD) {
            scope.launch { send() }
        }
    }

    /** Deletes what waits to be sent (the account was deleted, or sharing turned off). */
    fun discardQueued() {
        synchronized(lock) { discardLocked() }
    }

    /** Fills in where the build comes from once it is known. */
    fun setEnvironment(environment: TelemetryClient.Environment?) {
        client = client.copy(environment = environment)
    }

    /**
     * Sends the waiting events until nothing waits, the user stops sharing, or a failure says to
     * wait. Returns at once while another send runs.
     */
    suspend fun send() {
        withContext(dispatcher) {
            if (!begin()) return@withContext
            try {
                while (true) {
                    val (batch, started) = synchronized(lock) {
                        if (!consent.isSharing || queue.events.isEmpty()) return@withContext
                        queue.events.take(BackendClient.MAXIMUM_EVENTS_PER_BATCH) to generation
                    }
                    val outcome = outcome { sender.sendEvents(client, batch) }
                    if (!finish(outcome, started, batch.size)) return@withContext
                }
            } finally {
                synchronized(lock) { isSending = false }
            }
        }
    }

    private fun begin(): Boolean = synchronized(lock) {
        if (!consent.isSharing || isSending) return false
        val waitUntil = notBefore
        if (waitUntil != null && waitUntil.hasNotPassedNow()) return false
        isSending = true
        notBefore = null
        true
    }

    /** True when the batch is done (answered or too large) and the next can go. */
    private fun finish(outcome: SendOutcome, started: Int, count: Int): Boolean = synchronized(lock) {
        if (generation != started) return false
        when (outcome) {
            SendOutcome.Done -> {
                queue.removeFirst(count)
                true
            }
            is SendOutcome.Wait -> {
                notBefore = timeSource.markNow() + outcome.duration
                false
            }
        }
    }

    private fun discardLocked() {
        queue.removeAll()
        generation += 1
        notBefore = null
    }

    /** What became of a request: done (delete it) or wait (keep it, and send nothing for [Wait.duration]). */
    sealed interface SendOutcome {
        data object Done : SendOutcome

        data class Wait(val duration: Duration) : SendOutcome
    }

    companion object {
        /** A queue this long is sent at once rather than at the next launch or return to the app. */
        const val SEND_THRESHOLD: Int = 20

        /** The wait after a server failure that gave no Retry-After. */
        val SERVER_FAILURE_WAIT: Duration = 5.minutes

        /** The wait after a network failure, or without a session to send with. */
        val RETRY_WAIT: Duration = 1.minutes

        suspend fun outcome(send: suspend () -> Unit): SendOutcome = try {
            send()
            SendOutcome.Done
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: BackendException) {
            outcome(failure.error)
        } catch (failure: Exception) {
            SendOutcome.Wait(RETRY_WAIT)
        }

        fun outcome(error: BackendError): SendOutcome = when (error) {
            BackendError.PayloadTooLarge, BackendError.InvalidResponse -> SendOutcome.Done
            is BackendError.RateLimited -> SendOutcome.Wait(maxOf(error.retryAfterSeconds, 1).seconds)
            is BackendError.Server -> SendOutcome.Wait(SERVER_FAILURE_WAIT)
            // Offline, cancelled, no session, or nothing these endpoints answer: try again later.
            else -> SendOutcome.Wait(RETRY_WAIT)
        }
    }
}
