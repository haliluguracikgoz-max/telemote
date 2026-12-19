package app.telemote.features.onboarding

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Looper
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityRecord
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeTestRule
import java.util.concurrent.TimeUnit
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Stands in for TalkBack on the accessibility events the app really sends. [announcements] is what it
 * says by itself: the text of every live region that an event comes from. An event from an element inside
 * a live region, or around it, is not enough (`EventTypeWindowContentChangedFeedbackRule` in
 * https://github.com/google/talkback).
 *
 * Create it before the screen shows: Compose sends nothing while no accessibility service runs.
 */
class TalkBack(private val compose: ComposeTestRule) {
    private val manager =
        shadowOf(RuntimeEnvironment.getApplication().getSystemService(AccessibilityManager::class.java))
    private var heardEvents = 0

    init {
        manager.setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        manager.setEnabled(true)
        manager.setTouchExplorationEnabled(true)
    }

    /** What it said since the last call, each announcement once. */
    fun announcements(): List<String> {
        waitForEvents()
        val events = manager.sentAccessibilityEvents.drop(heardEvents)
        heardEvents += events.size
        return events
            .filter { it.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED }
            .mapNotNull { event ->
                val source = shadowOf(event as AccessibilityRecord)
                liveRegionText(source.sourceRoot, source.virtualDescendantId)
            }
            .distinct()
    }

    /** Compose gathers changes for 100 ms before it reports them, and a card takes a moment to appear. */
    private fun waitForEvents() {
        repeat(REPORTS) {
            compose.mainClock.advanceTimeBy(REPORT_MILLIS)
            shadowOf(Looper.getMainLooper()).idleFor(REPORT_MILLIS, TimeUnit.MILLISECONDS)
            compose.waitForIdle()
        }
    }

    /** Null when the element is gone, hidden or no live region. */
    private fun liveRegionText(root: View?, id: Int): String? {
        val element = root?.accessibilityNodeProvider?.createAccessibilityNodeInfo(id) ?: return null
        if (element.liveRegion == View.ACCESSIBILITY_LIVE_REGION_NONE || !element.isVisibleToUser) return null
        val hasId = SemanticsMatcher("has the id $id") { it.id == id }
        return texts(compose.onNode(hasId).fetchSemanticsNode()).joinToString()
    }

    /** The texts of an element that is read as one, else those of the elements inside it. */
    private fun texts(node: SemanticsNode): List<String> =
        node.config.getOrNull(SemanticsProperties.Text)?.map { it.text } ?: node.children.flatMap(::texts)

    private companion object {
        const val REPORTS = 10
        const val REPORT_MILLIS = 100L
    }
}
