package app.telemote.designsystem

import android.annotation.SuppressLint
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.staticCompositionLocalOf

/** The feel of a press or of an outcome (the same patterns as on iOS). [Haptics] plays them. */
enum class HapticPattern {
    /** An ordinary remote key or button: a crisp, light tap. */
    KeyPress,

    /** A prominent key (power, OK) or a primary button, and a held key turning into a long press. */
    FirmPress,

    /** A choice changed (a toggle, the number pad switch, a row in a list). */
    Selection,

    /** Something the user waited for worked (paired, the TV woke up). */
    Success,

    /** Attention without a failure (a wrong code to type again). */
    Warning,

    /** A command failed. Always paired with an inline message that says what happened. */
    Error,
    ;

    /**
     * The [HapticFeedbackConstants] value for [View.performHapticFeedback] on API level [sdkInt].
     * Confirm and reject exist from Android 11 and the tick and threshold effects from Android 14;
     * older versions get the closest effect they have.
     */
    @SuppressLint("InlinedApi") // Each newer constant is behind its own API level check.
    fun feedbackConstant(sdkInt: Int = Build.VERSION.SDK_INT): Int =
        when (this) {
            KeyPress -> HapticFeedbackConstants.VIRTUAL_KEY
            FirmPress -> HapticFeedbackConstants.LONG_PRESS
            Selection ->
                if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    HapticFeedbackConstants.SEGMENT_TICK
                } else {
                    HapticFeedbackConstants.CLOCK_TICK
                }
            Success ->
                if (sdkInt >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
            Warning ->
                if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
                } else {
                    HapticFeedbackConstants.CONTEXT_CLICK
                }
            Error ->
                if (sdkInt >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
        }
}

/**
 * Plays [HapticPattern]s. Call [play] synchronously in the touch handler, before any suspension,
 * so the haptic lands with the finger. Controls get the player from [LocalHaptics]
 * (`TelemoteTheme` provides [ViewHaptics]).
 */
fun interface Haptics {
    fun play(pattern: HapticPattern)
}

/**
 * Plays patterns through [View.performHapticFeedback], which follows the system's touch feedback
 * setting. [isEnabled] turns every haptic off (a later user setting).
 */
class ViewHaptics(private val view: View) : Haptics {
    var isEnabled: Boolean = true

    override fun play(pattern: HapticPattern) {
        if (!isEnabled) return
        view.performHapticFeedback(pattern.feedbackConstant())
    }
}

/** Plays nothing: previews, and screens drawn outside `TelemoteTheme`. */
object NoHaptics : Haptics {
    override fun play(pattern: HapticPattern) = Unit
}

/** Remembers what was played, in order: for tests (provide it through [LocalHaptics]). */
class RecordingHaptics : Haptics {
    private val patterns = mutableListOf<HapticPattern>()

    /** Everything played so far, oldest first. */
    val played: List<HapticPattern> get() = patterns.toList()

    override fun play(pattern: HapticPattern) {
        patterns += pattern
    }

    fun clear() = patterns.clear()
}

/** The haptics player of the current screen. */
val LocalHaptics = staticCompositionLocalOf<Haptics> { NoHaptics }
