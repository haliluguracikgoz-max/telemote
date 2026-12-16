package app.telemote.analytics

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.telemote.analytics.UsageSharingConsent.Answer
import app.telemote.backend.AnalyticsEvent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** Where the waiting events live between launches (ADR 0004). A port of the iOS `AnalyticsStorageTests`. */
class EventQueueTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file: File get() = File(folder.root, "analytics/events.json")

    @Test
    fun eventsSurviveARelaunch() {
        val queue = EventQueue(file)
        queue.append(AnalyticsEvent("demo_started", SERVER_TIME))
        queue.append(AnalyticsEvent("paywall_shown", SERVER_TIME, mapOf("reason" to AnalyticsEvent.Value.StringValue("banner"))))

        val reloaded = EventQueue(file)
        assertEquals(queue.events, reloaded.events)
        assertEquals(listOf("demo_started", "paywall_shown"), reloaded.events.map { it.name })
    }

    @Test
    fun theQueueKeepsTheNewestEvents() {
        val queue = EventQueue(file = null)
        repeat(EventQueue.CAPACITY + 3) { index -> queue.append(AnalyticsEvent("event_$index", SERVER_TIME)) }

        assertEquals(EventQueue.CAPACITY, queue.events.size)
        assertEquals("event_3", queue.events.first().name)
        assertEquals("event_${EventQueue.CAPACITY + 2}", queue.events.last().name)
    }

    @Test
    fun answeredEventsLeaveFromTheFront() {
        val queue = EventQueue(file = null)
        for (name in listOf("a", "b", "c")) queue.append(AnalyticsEvent(name, SERVER_TIME))

        queue.removeFirst(2)
        assertEquals(listOf("c"), queue.events.map { it.name })
        queue.removeFirst(5)
        assertTrue(queue.events.isEmpty())
    }

    @Test
    fun removingEverythingDeletesTheFile() {
        val queue = EventQueue(file)
        queue.append(AnalyticsEvent("demo_started", SERVER_TIME))
        assertTrue(file.exists())

        queue.removeAll()
        assertFalse(file.exists())
        assertTrue(EventQueue(file).events.isEmpty())
    }

    @Test
    fun anUnreadableQueueIsDeleted() {
        file.parentFile?.mkdirs()
        file.writeText("{not json")

        assertTrue(EventQueue(file).events.isEmpty())
        assertFalse(file.exists())
    }

    @Test
    fun aSaveLeavesNoPartialFile() {
        val queue = EventQueue(file)
        queue.append(AnalyticsEvent("demo_started", SERVER_TIME))

        assertEquals(listOf("events.json"), file.parentFile?.list()?.toList())
    }
}

/** The usage-sharing answer, kept in the app's preferences. */
@RunWith(AndroidJUnit4::class)
class UsageSharingChoiceStoreTest {
    private val preferences = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences(SharedPreferencesUsageSharingChoiceStore.PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Test
    fun theAnswerIsKeptInThePreferences() {
        val store = SharedPreferencesUsageSharingChoiceStore(preferences)
        assertNull(UsageSharingConsent(store).answer.value)

        UsageSharingConsent(store).record(true)
        assertTrue(UsageSharingConsent(store).isSharing)
        UsageSharingConsent(store).record(false)
        val reloaded = UsageSharingConsent(store)
        assertEquals(Answer.Declined, reloaded.answer.value)
        assertFalse(reloaded.isSharing)
    }

    @Test
    fun aValueThisBuildDoesNotKnowIsNoAnswer() {
        preferences.edit().putString(SharedPreferencesUsageSharingChoiceStore.DEFAULT_KEY, "maybe").commit()

        // Nothing is shared.
        val consent = UsageSharingConsent(SharedPreferencesUsageSharingChoiceStore(preferences))
        assertNull(consent.answer.value)
        assertFalse(consent.isSharing)
    }
}
