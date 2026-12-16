package app.telemote.analytics

import app.telemote.analytics.UsageSharingConsent.Answer
import app.telemote.backend.AnalyticsEvent
import app.telemote.backend.BackendError
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Consent first (ADR 0004): nothing is recorded before a yes, and taking the yes back deletes what
 * waits before it returns. A port of the iOS `UsageAnalyticsTests`.
 */
class UsageAnalyticsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun nothingIsRecordedWithoutAYes() = runTest {
        for (answer in listOf(null, Answer.Declined)) {
            val sender = FakeTelemetrySender()
            val analytics = makeAnalytics(answer, sender)
            analytics.record(UsageEvent.DemoStarted)
            analytics.send()

            assertTrue("$answer", analytics.queuedEvents.isEmpty())
            assertTrue("$answer", sender.batches.isEmpty())
        }
    }

    @Test
    fun aYesQueuesEventsAtTheServerClocksTime() = runTest {
        val analytics = makeAnalytics(Answer.Shared)
        analytics.record(UsageEvent.PaywallShown(PaywallShowReason.Banner))

        val reason = mapOf("reason" to AnalyticsEvent.Value.StringValue("banner"))
        assertEquals(listOf(AnalyticsEvent("paywall_shown", SERVER_TIME, reason)), analytics.queuedEvents)
    }

    @Test
    fun onboardingsQuestionShowsUntilItIsAnswered() = runTest {
        val analytics = makeAnalytics(null)
        val prompt = analytics.consentPrompt
        assertTrue(prompt.isNeeded())

        prompt.record(true)
        assertFalse(prompt.isNeeded())
        assertEquals(Answer.Shared, analytics.consent.answer.value)
        assertTrue(analytics.consent.isSharing)
    }

    @Test
    fun aNoIsAnAnswerToo() = runTest {
        val analytics = makeAnalytics(null)
        analytics.consentPrompt.record(false)

        assertFalse(analytics.consentPrompt.isNeeded())
        assertEquals(Answer.Declined, analytics.consent.answer.value)
        analytics.record(UsageEvent.DemoStarted)
        assertTrue(analytics.queuedEvents.isEmpty())
    }

    @Test
    fun turningSharingOffDeletesWhatWaits() = runTest {
        val sender = FakeTelemetrySender()
        // Nothing gets through, so the event waits.
        sender.answer(BackendError.Offline)
        val analytics = makeAnalytics(Answer.Shared, sender)
        analytics.record(UsageEvent.DemoStarted)
        analytics.send()
        assertEquals(1, analytics.queuedEvents.size)

        analytics.setSharing(false)
        assertEquals(Answer.Declined, analytics.consent.answer.value)
        assertTrue(analytics.queuedEvents.isEmpty())

        analytics.record(UsageEvent.PurchaseCompleted)
        assertTrue(analytics.queuedEvents.isEmpty())
    }

    @Test
    fun waitingEventsSurviveARelaunchOnlyWithTheYes() = runTest {
        val file = File(folder.root, "analytics/events.json")
        val first = makeAnalytics(Answer.Shared, queueFile = file)
        first.record(UsageEvent.DemoStarted)
        first.record(UsageEvent.OnboardingCompleted)

        val relaunched = makeAnalytics(Answer.Shared, queueFile = file)
        assertEquals(listOf("demo_started", "onboarding_completed"), relaunched.queuedEvents.map { it.name })

        // A launch without the yes (an off that a crash cut short) deletes the leftovers.
        val declined = makeAnalytics(Answer.Declined, queueFile = file)
        assertTrue(declined.queuedEvents.isEmpty())
        assertFalse(file.exists())
        assertTrue(makeAnalytics(Answer.Shared, queueFile = file).queuedEvents.isEmpty())
    }

    @Test
    fun discardingKeepsTheAnswer() = runTest {
        val analytics = makeAnalytics(Answer.Shared)
        analytics.record(UsageEvent.DemoStarted)
        analytics.discardQueued()

        assertTrue(analytics.queuedEvents.isEmpty())
        assertTrue(analytics.consent.isSharing)
    }

    @Test
    fun theAnswerStartsUnansweredAndOff() {
        val consent = UsageSharingConsent(InMemoryUsageSharingChoiceStore())
        assertNull(consent.answer.value)
        assertFalse(consent.isSharing)
    }
}
