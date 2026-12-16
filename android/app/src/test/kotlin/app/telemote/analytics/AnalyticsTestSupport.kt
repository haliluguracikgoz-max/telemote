@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.analytics

import app.telemote.backend.AnalyticsEvent
import app.telemote.backend.BackendError
import app.telemote.backend.BackendException
import app.telemote.backend.EventBatchResult
import app.telemote.backend.TelemetryClient
import java.io.File
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

/** The server clock's time of every event the tests record: whole seconds, as the wire keeps them. */
internal val SERVER_TIME: Instant = Instant.ofEpochSecond(1_797_242_400)

/**
 * Stands in for the backend behind [UsageAnalytics]: answers as a test says and keeps what it was sent,
 * in order. Runs on the test's scheduler, so it needs no locking.
 */
internal class FakeTelemetrySender : TelemetrySending {
    val batches = mutableListOf<List<AnalyticsEvent>>()
    val clients = mutableListOf<TelemetryClient>()

    /** The answers to the next calls, in order: an error is thrown, null succeeds. Empty: success. */
    private val answers = ArrayDeque<BackendError?>()
    private var duringNextCall: (() -> Unit)? = null

    fun answer(vararg errors: BackendError?) {
        answers.clear()
        answers.addAll(errors)
    }

    /** Runs [action] while the next call is under way, before it answers. */
    fun whileSending(action: () -> Unit) {
        duringNextCall = action
    }

    override suspend fun sendEvents(client: TelemetryClient, events: List<AnalyticsEvent>): EventBatchResult {
        batches += events
        clients += client
        duringNextCall?.let { action ->
            duringNextCall = null
            action()
        }
        val error = answers.removeFirstOrNull()
        if (error != null) throw BackendException(error)
        return EventBatchResult(accepted = events.size, rejected = 0)
    }
}

/** Usage analytics on the test's scheduler, answering [answer] at launch. */
internal fun TestScope.makeAnalytics(
    answer: UsageSharingConsent.Answer?,
    sender: FakeTelemetrySender = FakeTelemetrySender(),
    queueFile: File? = null,
): UsageAnalytics = UsageAnalytics(
    consent = UsageSharingConsent(InMemoryUsageSharingChoiceStore(answer)),
    sender = sender,
    client = TelemetryClient(platform = "android", appVersion = "1.0.0"),
    queueFile = queueFile,
    serverNow = { SERVER_TIME },
    scope = backgroundScope,
    dispatcher = StandardTestDispatcher(testScheduler),
    timeSource = testScheduler.timeSource,
)
