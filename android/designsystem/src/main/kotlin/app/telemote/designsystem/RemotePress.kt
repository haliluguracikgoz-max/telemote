package app.telemote.designsystem

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics

/**
 * One pressable remote control: what TalkBack calls it, how it feels, and who hears about it.
 *
 * A control plays [haptic] and shows its pressed state the moment a finger lands, then calls
 * `onPressChange(true)`; `onPressChange(false)` follows when the finger lifts or slides away.
 * [onActivate] runs for a completed tap (before the release is reported) and for TalkBack, Switch
 * Access and hardware-key activation, which arrive without press changes when they come through
 * accessibility. Both run synchronously on the main thread, so the haptic and the press state
 * never wait for a suspension.
 */
@Stable
class RemoteControlAction(
    /** The TalkBack label; null uses the visible text (number pad digits). */
    val label: String? = null,
    /** The test tag UI tests find the control by, such as `remote.key.volumeUp`. */
    val identifier: String? = null,
    val haptic: HapticPattern = HapticPattern.KeyPress,
    val onPressChange: (Boolean) -> Unit = {},
    /**
     * What activating the control does, when its label does not say it: TalkBack reads "Double-tap
     * to" and this ("show your TV's sources"). Null: TalkBack's own "Double-tap to activate".
     */
    val clickLabel: String? = null,
    val onActivate: () -> Unit,
)

/**
 * How long a control inside a scrolling container waits before it shows a press, so a scroll
 * that starts on a key does not press it (iOS scroll views delay touches the same way). A tap that
 * ends sooner still presses and activates the control at once. The remote provides it while it
 * scrolls; zero everywhere else.
 */
val LocalRemotePressDelay = compositionLocalOf { 0L }

/** The usual delay for [LocalRemotePressDelay]: Android's tap timeout. */
const val SCROLLING_PRESS_DELAY_MILLIS: Long = 100L

/**
 * The press state machine of one control, shared by keys and the D-pad: haptic and
 * `onPressChange(true)` at the start, the activation then `onPressChange(false)` at the end.
 */
internal class PressReporter(
    private val haptics: Haptics,
    private val setPressed: (Boolean) -> Unit,
) {
    private var active: RemoteControlAction? = null

    val isPressing: Boolean get() = active != null

    fun start(action: RemoteControlAction) {
        if (active != null) return
        active = action
        setPressed(true)
        haptics.play(action.haptic)
        action.onPressChange(true)
    }

    /** Ends the press; [activated] when the finger lifted on the control (a completed tap). */
    fun end(activated: Boolean) {
        val action = active ?: return
        active = null
        setPressed(false)
        if (activated) action.onActivate()
        action.onPressChange(false)
    }
}

/** What one gesture did before its press could start: ended as a tap, or was taken over. */
private sealed interface EarlyEnd {
    data object Tapped : EarlyEnd

    data object Cancelled : EarlyEnd
}

/**
 * Follows one gesture for a control: waits out [delayMillis] first when it is above zero, then
 * reports the press through [reporter]. [release] waits for the finger to lift on the control
 * (the change) or to leave it (null).
 */
internal suspend fun AwaitPointerEventScope.trackPress(
    down: PointerInputChange,
    delayMillis: Long,
    reporter: PressReporter,
    action: () -> RemoteControlAction,
    release: suspend AwaitPointerEventScope.() -> PointerInputChange?,
) {
    down.consume()
    if (delayMillis > 0) {
        val early = withTimeoutOrNull(delayMillis) {
            val up = release()
            if (up == null) EarlyEnd.Cancelled else EarlyEnd.Tapped.also { up.consume() }
        }
        when (early) {
            EarlyEnd.Cancelled -> return
            EarlyEnd.Tapped -> {
                reporter.start(action())
                reporter.end(activated = true)
                return
            }
            null -> Unit
        }
    }
    reporter.start(action())
    try {
        val up = release()
        up?.consume()
        reporter.end(activated = up != null)
    } finally {
        // The control left the screen or the gesture was taken over mid-press: never leave a key
        // held.
        reporter.end(activated = false)
    }
}

/**
 * Touch, TalkBack and hardware-key handling for one rectangular control. Touches outside the
 * control's bounds cancel the press. [action] is the caller's `rememberUpdatedState`, so a new
 * action never restarts a gesture in progress.
 */
internal fun Modifier.remotePressable(
    action: State<RemoteControlAction>,
    delayMillis: Long,
    reporter: PressReporter,
    onFocusChange: (Boolean) -> Unit,
): Modifier =
    pointerInput(reporter, delayMillis) {
        awaitEachGesture {
            val down = awaitFirstDown()
            trackPress(down, delayMillis, reporter, { action.value }) { waitForUpOrCancellation() }
        }
    }
        .remoteSemantics(action.value, mergesDescendants = true) { action.value.onActivate() }
        .remoteKeys(reporter, onFocusChange) { action.value }

/** TalkBack: a button with the action's label and test tag; double tap activates it. */
internal fun Modifier.remoteSemantics(
    action: RemoteControlAction,
    mergesDescendants: Boolean,
    activate: () -> Unit,
): Modifier {
    val described = semantics(mergeDescendants = mergesDescendants) {
        role = Role.Button
        action.label?.let { contentDescription = it }
        onClick(label = action.clickLabel) {
            activate()
            true
        }
    }
    return action.identifier?.let { described.testTag(it) } ?: described
}

/** Enter, the D-pad center and Space press a focused control like a finger. */
internal fun Modifier.remoteKeys(
    reporter: PressReporter,
    onFocusChange: (Boolean) -> Unit,
    action: () -> RemoteControlAction,
): Modifier =
    onFocusChanged { state ->
        onFocusChange(state.isFocused)
        if (!state.isFocused) reporter.end(activated = false)
    }
        .onKeyEvent { event ->
            if (event.key !in ACTIVATION_KEYS) return@onKeyEvent false
            when (event.type) {
                KeyEventType.KeyDown -> if (!reporter.isPressing) reporter.start(action())
                KeyEventType.KeyUp -> reporter.end(activated = true)
                else -> return@onKeyEvent false
            }
            true
        }
        .focusable()

private val ACTIVATION_KEYS = setOf(Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar)
