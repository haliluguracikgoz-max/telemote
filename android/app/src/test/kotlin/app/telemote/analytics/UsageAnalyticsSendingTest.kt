package app.telemote.analytics

import app.telemote.analytics.UsageAnalytics.SendOutcome
import app.telemote.analytics.UsageSharingConsent.Answer
import app.telemote.backend.BackendClient
import app.telemote.backend.BackendError
import app.telemote.backend.TelemetryClient
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How waiting usage events leave (docs/API.md "Analytics and diagnostics"): batches of up to 100,
 * deleted once answered, kept and retried later after a refusal to take them now. A port of the iOS
 * `UsageAnalyticsSendingTests`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UsageAnalyticsSendingTest {
    @Test
    fun theQueueLeavesInBatchesOfAHundred() = runTest {
        val sender = FakeTelemetrySender()
        val analytics = makeAnalytics(Answer.Shared, sender)
        repeat(150) { analytics.record(UsageEvent.DemoStarted) }
        analytics.send()
        // Recording the 20th event already started a send in the background: let it run too.
        runCurrent()

        assertTrue(analytics.queuedEvents.isEmpty())
        val sizes = sender.batches.map { it.size }
        assertEquals(150, sizes.sum())
        assertTrue(sizes.all { it <= BackendClient.MAXIMUM_EVENTS_PER_BATCH })
    }

    @Test
    fun aFewEventsWaitForTheNextReturnToTheApp() = runTest {
        val sender = FakeTelemetrySender()
        val analytics = makeAnalytics(Answer.Shared, sender)
        repeat(UsageAnalytics.SEND_THRESHOLD - 1) { analytics.record(UsageEvent.DemoStarted) }
        runCurrent()
        assertTrue(sender.batches.isEmpty())

        analytics.record(UsageEvent.DemoStarted)
        runCurrent()
        assertTrue(analytics.queuedEvents.isEmpty())
        assertEquals(listOf(UsageAnalytics.SEND_THRESHOLD), sender.batches.map { it.size })
    }

    /** Retry-After for a 429, five minutes after a 5xx, a minute without a network or a session. */
    @Test
    fun aRefusalKeepsTheBatchForItsWait() = runTest {
        val cases = listOf(
            BackendError.RateLimited(retryAfterSeconds = 30) to 30.seconds,
            BackendError.Server(status = 503) to 300.seconds,
            BackendError.Offline to 60.seconds,
            BackendError.NotSignedIn to 60.seconds,
            BackendError.SessionExpired to 60.seconds,
        )
        for ((error, wait) in cases) {
            val sender = FakeTelemetrySender()
            sender.answer(error)
            val analytics = makeAnalytics(Answer.Shared, sender)
            analytics.record(UsageEvent.OnboardingCompleted)

            analytics.send()
            assertEquals("$error", 1, analytics.queuedEvents.size)
            advanceTimeBy(wait - 1.seconds)
            analytics.send()
            assertEquals("$error", 1, sender.batches.size)

            advanceTimeBy(2.seconds)
            analytics.send()
            assertEquals("$error", 2, sender.batches.size)
            assertTrue("$error", analytics.queuedEvents.isEmpty())
        }
    }

    @Test
    fun aBatchTheServerCannotTakeIsDropped() = runTest {
        val sender = FakeTelemetrySender()
        sender.answer(BackendError.PayloadTooLarge)
        val analytics = makeAnalytics(Answer.Shared, sender)
        analytics.record(UsageEvent.DemoStarted)
        analytics.record(UsageEvent.UpdateRequiredShown)

        analytics.send()
        assertTrue(analytics.queuedEvents.isEmpty())
        assertEquals(1, sender.batches.size)
    }

    @Test
    fun turningSharingOffDuringASendKeepsLaterEvents() = runTest {
        val sender = FakeTelemetrySender()
        val analytics = makeAnalytics(Answer.Shared, sender)
        analytics.record(UsageEvent.DemoStarted)
        sender.whileSending {
            analytics.setSharing(false)
            analytics.setSharing(true)
            analytics.record(UsageEvent.PurchaseCompleted)
        }

        analytics.send()
        // The answer to the batch sent before the off removes nothing recorded after it.
        assertEquals(listOf("purchase_completed"), analytics.queuedEvents.map { it.name })
    }

    @Test
    fun theBuildsEnvironmentGoesWithTheNextSend() = runTest {
        val sender = FakeTelemetrySender()
        val analytics = makeAnalytics(Answer.Shared, sender)
        analytics.setEnvironment(TelemetryClient.Environment.Beta)
        analytics.record(UsageEvent.DemoStarted)
        analytics.send()

        assertEquals(listOf(TelemetryClient.Environment.Beta), sender.clients.map { it.environment })
    }

    @Test
    fun theErrorsMapToTheDocumentedOutcomes() {
        assertEquals(SendOutcome.Done, UsageAnalytics.outcome(BackendError.PayloadTooLarge))
        assertEquals(SendOutcome.Done, UsageAnalytics.outcome(BackendError.InvalidResponse))
        assertEquals(SendOutcome.Wait(1.seconds), UsageAnalytics.outcome(BackendError.RateLimited(retryAfterSeconds = 0)))
        assertEquals(SendOutcome.Wait(300.seconds), UsageAnalytics.outcome(BackendError.Server(status = 500)))
        assertEquals(SendOutcome.Wait(UsageAnalytics.RETRY_WAIT), UsageAnalytics.outcome(BackendError.Cancelled))
    }

    @Test
    fun anUnexpectedFailureWaitsAMinute() = runTest {
        val outcome = UsageAnalytics.outcome { throw IllegalStateException("not a backend error") }
        assertEquals(SendOutcome.Wait(60.seconds), outcome)
        assertEquals(SendOutcome.Done, UsageAnalytics.outcome {})
    }
}
