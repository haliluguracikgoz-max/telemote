package app.telemote.features.pairing.troubleshooting

import app.telemote.core.TVError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The outcome of a "Test again" check, reported by the app's injected function. */
sealed interface TroubleshootingTestResult {
    /** The check passed (for example the TV answers now). */
    data object Passed : TroubleshootingTestResult

    /** Still failing; the error, when the check produced one. */
    data class Failed(val error: TVError? = null) : TroubleshootingTestResult
}

/** Where an item's check stands. */
sealed interface TroubleshootingTestStatus {
    data object NotTested : TroubleshootingTestStatus

    data object Testing : TroubleshootingTestStatus

    data object Passed : TroubleshootingTestStatus

    data class Failed(val error: TVError?) : TroubleshootingTestStatus
}

/** One row of the troubleshooting center. */
data class TroubleshootingItem(
    val topic: TroubleshootingTopic,
    /** Listed first and highlighted: the most likely fix for the problem that opened the center. */
    val isSuggested: Boolean = false,
    val status: TroubleshootingTestStatus = TroubleshootingTestStatus.NotTested,
)

/**
 * Drives the troubleshooting center: a brand-aware checklist (spec §8.3) where each testable item runs
 * the app's check again. Reachable from discovery, from pairing failures and from the remote's error
 * states; the context says which, and what went wrong.
 *
 * When the user leaves the app to fix something (the TV menu, the phone's settings), the focused item
 * is tested again when the app returns to the foreground ([appDidBecomeActive]).
 *
 * Call it from the main thread; checks run in [scope] (the owning ViewModel's scope).
 *
 * @param test runs the check behind "Test again" for a topic, for example a fresh probe of the TV, a
 *   local network permission check or a VPN check. [TroubleshootingTopic.RestartTv] must ask the TV the
 *   center is about: another TV that answers says nothing about the restart. An exception counts as a
 *   failed check.
 * @param hasLocalNetworkPermission the platform has a local network permission (Android 17 and
 *   later); without it the center never lists that topic.
 */
class TroubleshootingModel(
    val context: TroubleshootingContext,
    private val test: suspend (TroubleshootingTopic) -> TroubleshootingTestResult,
    private val scope: CoroutineScope,
    hasLocalNetworkPermission: Boolean = true,
) {
    /** Everything the center shows. */
    data class State(
        val items: List<TroubleshootingItem>,
        /**
         * The item the user works on; it is tested again on return to the foreground. Starts on the
         * suggested item when an error opened the center.
         */
        val focusedTopic: TroubleshootingTopic?,
        /** A check is running (one at a time). */
        val isTesting: Boolean = false,
        /** A check passed: the problem looks fixed. */
        val isResolved: Boolean = false,
    )

    private val mutableState: MutableStateFlow<State>
    val state: StateFlow<State>

    init {
        val topics = TroubleshootingTopic.topics(context, hasLocalNetworkPermission)
        val suggests = context.issue != null
        mutableState = MutableStateFlow(
            State(
                items = topics.mapIndexed { index, topic -> TroubleshootingItem(topic, isSuggested = suggests && index == 0) },
                focusedTopic = if (suggests) topics.firstOrNull() else null,
            ),
        )
        state = mutableState.asStateFlow()
    }

    val items: List<TroubleshootingItem> get() = mutableState.value.items
    val focusedTopic: TroubleshootingTopic? get() = mutableState.value.focusedTopic
    val isTesting: Boolean get() = mutableState.value.isTesting
    val isResolved: Boolean get() = mutableState.value.isResolved

    private var testJob: Job? = null
    private var testRunId = 0

    /** The row for a topic, if the center lists it. */
    fun item(topic: TroubleshootingTopic): TroubleshootingItem? = items.firstOrNull { it.topic == topic }

    /** The user opened or acted on an item (expanded it, tapped "Open Settings"). */
    fun focus(topic: TroubleshootingTopic) {
        if (item(topic) == null) return
        mutableState.update { it.copy(focusedTopic = topic) }
    }

    /** Runs the check for a testable item. Ignored while another check runs. */
    fun testAgain(topic: TroubleshootingTopic) {
        if (!topic.isTestable || isTesting || item(topic) == null) return
        testRunId += 1
        val runId = testRunId
        mutableState.update { state ->
            state.copy(
                focusedTopic = topic,
                isTesting = true,
                items = state.items.withStatus(topic, TroubleshootingTestStatus.Testing),
            )
        }
        testJob = scope.launch {
            val result = try {
                test(topic)
            } catch (error: CancellationException) {
                currentCoroutineContext().ensureActive()
                // The check's own timeout escaped it: not a cancellation of this check.
                TroubleshootingTestResult.Failed(if (error is TimeoutCancellationException) TVError.TimedOut else null)
            } catch (_: Exception) {
                TroubleshootingTestResult.Failed()
            }
            finishTest(topic, runId, result)
        }
    }

    /** The app returned to the foreground: test the focused item again unless it already passed. */
    fun appDidBecomeActive() {
        val topic = focusedTopic ?: return
        val item = item(topic) ?: return
        if (!topic.isTestable) return
        when (item.status) {
            TroubleshootingTestStatus.NotTested, is TroubleshootingTestStatus.Failed -> testAgain(topic)
            TroubleshootingTestStatus.Testing, TroubleshootingTestStatus.Passed -> Unit
        }
    }

    /** Stops a running check (the screen closed). */
    fun cancel() {
        if (!isTesting) return
        testRunId += 1
        testJob?.cancel()
        testJob = null
        mutableState.update { state ->
            state.copy(
                isTesting = false,
                items = state.items.map { item ->
                    if (item.status == TroubleshootingTestStatus.Testing) item.copy(status = TroubleshootingTestStatus.NotTested) else item
                },
            )
        }
    }

    private fun finishTest(topic: TroubleshootingTopic, runId: Int, result: TroubleshootingTestResult) {
        if (runId != testRunId) return
        testJob = null
        val status = when (result) {
            TroubleshootingTestResult.Passed -> TroubleshootingTestStatus.Passed
            is TroubleshootingTestResult.Failed -> TroubleshootingTestStatus.Failed(result.error)
        }
        mutableState.update { state ->
            state.copy(
                isTesting = false,
                isResolved = state.isResolved || result == TroubleshootingTestResult.Passed,
                items = state.items.withStatus(topic, status),
            )
        }
    }

    private fun List<TroubleshootingItem>.withStatus(
        topic: TroubleshootingTopic,
        status: TroubleshootingTestStatus,
    ): List<TroubleshootingItem> = map { item -> if (item.topic == topic) item.copy(status = status) else item }
}
