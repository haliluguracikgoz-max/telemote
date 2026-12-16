package app.telemote.designsystem

import android.view.HapticFeedbackConstants
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class HapticsTest {
    @Test
    fun keyPressesAreCrispTapsAndFirmPressesHeavier() {
        assertEquals(HapticFeedbackConstants.VIRTUAL_KEY, HapticPattern.KeyPress.feedbackConstant(sdkInt = 37))
        assertEquals(HapticFeedbackConstants.LONG_PRESS, HapticPattern.FirmPress.feedbackConstant(sdkInt = 37))
    }

    @Test
    fun outcomesUseTheirOwnEffectsOnCurrentAndroid() {
        assertEquals(HapticFeedbackConstants.REJECT, HapticPattern.Error.feedbackConstant(sdkInt = 37))
        assertEquals(HapticFeedbackConstants.CONFIRM, HapticPattern.Success.feedbackConstant(sdkInt = 37))
        assertEquals(
            HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE,
            HapticPattern.Warning.feedbackConstant(sdkInt = 37),
        )
        assertEquals(HapticFeedbackConstants.SEGMENT_TICK, HapticPattern.Selection.feedbackConstant(sdkInt = 37))
    }

    @Test
    fun everyPatternFeelsDifferentOnCurrentAndroid() {
        val constants = HapticPattern.entries.map { it.feedbackConstant(sdkInt = 37) }
        assertEquals(constants.size, constants.toSet().size)
    }

    @Test
    fun olderAndroidGetsTheClosestEffectItHas() {
        // Android 8 (API 26) has neither confirm/reject (API 30) nor the tick effects (API 34).
        assertEquals(HapticFeedbackConstants.LONG_PRESS, HapticPattern.Error.feedbackConstant(sdkInt = 26))
        assertEquals(HapticFeedbackConstants.VIRTUAL_KEY, HapticPattern.Success.feedbackConstant(sdkInt = 26))
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, HapticPattern.Warning.feedbackConstant(sdkInt = 26))
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, HapticPattern.Selection.feedbackConstant(sdkInt = 26))
        // Android 11 to 13 already confirm and reject.
        assertEquals(HapticFeedbackConstants.REJECT, HapticPattern.Error.feedbackConstant(sdkInt = 30))
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, HapticPattern.Selection.feedbackConstant(sdkInt = 33))
    }

    @Test
    fun viewHapticsPlaysThroughTheView() {
        val view = RecordingView()
        val haptics = ViewHaptics(view)
        haptics.play(HapticPattern.KeyPress)
        haptics.play(HapticPattern.Error)
        assertEquals(
            listOf(HapticPattern.KeyPress.feedbackConstant(), HapticPattern.Error.feedbackConstant()),
            view.played,
        )
    }

    @Test
    fun disabledViewHapticsPlaysNothing() {
        val view = RecordingView()
        val haptics = ViewHaptics(view)
        haptics.isEnabled = false
        haptics.play(HapticPattern.FirmPress)
        assertTrue(view.played.isEmpty())
    }

    @Test
    fun recordingHapticsRemembersWhatItPlays() {
        val haptics = RecordingHaptics()
        haptics.play(HapticPattern.KeyPress)
        haptics.play(HapticPattern.Error)
        assertEquals(listOf(HapticPattern.KeyPress, HapticPattern.Error), haptics.played)
        haptics.clear()
        assertTrue(haptics.played.isEmpty())
    }

    private class RecordingView : View(RuntimeEnvironment.getApplication()) {
        val played = mutableListOf<Int>()

        override fun performHapticFeedback(feedbackConstant: Int): Boolean {
            played += feedbackConstant
            return true
        }
    }
}
