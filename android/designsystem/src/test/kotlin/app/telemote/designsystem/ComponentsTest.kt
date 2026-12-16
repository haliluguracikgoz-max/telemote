package app.telemote.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class InlineToastTest {
    @get:Rule
    val compose = createComposeRule()

    private val haptics = RecordingHaptics()

    @Test
    fun anErrorPlaysTheErrorHapticOnceAndIsAnnounced() {
        var message by mutableStateOf("The TV did not answer.")
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                InlineToast(style = ToastStyle.Error, message = message)
            }
        }
        compose.onNodeWithText("The TV did not answer.").assertExists()
        message = "Still no answer."
        compose.waitForIdle()
        compose.onNodeWithText("Still no answer.").assertExists()
        assertEquals(listOf(HapticPattern.Error), haptics.played)
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
            .assertExists()
    }

    @Test
    fun aScreenThatPlaysItsOwnHapticsCanSilenceTheToast() {
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                InlineToast(style = ToastStyle.Error, message = "Failed.", playsHaptic = false)
            }
        }
        compose.waitForIdle()
        assertTrue(haptics.played.isEmpty())
    }

    @Test
    fun informationIsPoliteAndSilent() {
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                InlineToast(style = ToastStyle.Info, message = "Connecting.")
            }
        }
        compose.waitForIdle()
        assertTrue(haptics.played.isEmpty())
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertExists()
    }

    @Test
    fun actionAndDismissAreButtons() {
        var acted = 0
        var dismissed = 0
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                InlineToast(
                    style = ToastStyle.Error,
                    message = "Failed.",
                    action = LabeledAction("Get Help") { acted += 1 },
                    dismiss = LabeledAction("Dismiss") { dismissed += 1 },
                )
            }
        }
        compose.onNodeWithText("Get Help").assertHasClickAction().performClick()
        compose.onNodeWithContentDescription("Dismiss").assert(isButton).performClick()
        assertEquals(1, acted)
        assertEquals(1, dismissed)
    }

    @Test
    @Config(qualifiers = "tr")
    fun turkishTextIsShownAsIs() {
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                InlineToast(
                    style = ToastStyle.Warning,
                    message = "Komut gönderilemedi. İnternet bağlantınızı kontrol edin.",
                    dismiss = LabeledAction("Kapat") {},
                )
            }
        }
        compose.onNodeWithText("Komut gönderilemedi. İnternet bağlantınızı kontrol edin.").assertExists()
        compose.onNodeWithContentDescription("Kapat").assertHasClickAction()
        assertEquals(listOf(HapticPattern.Warning), haptics.played)
    }

    @Test
    @Config(qualifiers = "ar")
    fun arabicMirrorsTheToast() {
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                InlineToast(style = ToastStyle.Error, message = "تعذّر إرسال الأمر.", dismiss = LabeledAction("إغلاق") {})
            }
        }
        val message = compose.onNodeWithText("تعذّر إرسال الأمر.").fetchSemanticsNode().boundsInRoot
        val close = compose.onNodeWithContentDescription("إغلاق").fetchSemanticsNode().boundsInRoot
        assertTrue("the close button sits on the left in Arabic", close.left < message.left)
    }
}

@RunWith(RobolectricTestRunner::class)
class StatusChipAndButtonsTest {
    @get:Rule
    val compose = createComposeRule()

    private val haptics = RecordingHaptics()

    @Test
    fun aChipWithoutActionIsOneElement() {
        compose.setContent {
            TelemoteTheme(haptics = haptics) { StatusChip(title = "Connected", tone = StatusTone.Positive) }
        }
        compose.onNodeWithText("Connected").assertHasNoClickAction()
    }

    @Test
    fun aChipActionIsItsOwnButton() {
        var tapped = 0
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                StatusChip(title = "Asleep", tone = StatusTone.Inactive, action = LabeledAction("Turn On") { tapped += 1 })
            }
        }
        compose.onNodeWithText("Asleep").assertExists()
        compose.onNodeWithTag("statusChip.action").assert(isButton).performClick()
        assertEquals(1, tapped)
    }

    @Test
    fun primaryButtonPlaysAFirmPressAndRuns() {
        var tapped = 0
        compose.setContent {
            TelemoteTheme(haptics = haptics) { PrimaryButton(text = "Continue", onClick = { tapped += 1 }) }
        }
        compose.onNodeWithText("Continue").assertIsEnabled().performClick()
        assertEquals(1, tapped)
        assertEquals(listOf(HapticPattern.FirmPress), haptics.played)
    }

    @Test
    fun aLoadingPrimaryButtonCannotBePressed() {
        compose.setContent {
            TelemoteTheme(haptics = haptics) { PrimaryButton(text = "Continue", onClick = {}, isLoading = true) }
        }
        compose.onNodeWithText("Continue").assertIsNotEnabled()
    }

    @Test
    fun secondaryAndTertiaryButtonsPlayKeyPresses() {
        var tapped = 0
        compose.setContent {
            TelemoteTheme(haptics = haptics) {
                androidx.compose.foundation.layout.Column {
                    SecondaryButton(text = "Later", onClick = { tapped += 1 })
                    TertiaryButton(text = "Resend code", onClick = { tapped += 1 })
                }
            }
        }
        compose.onNodeWithText("Later").performClick()
        compose.onNodeWithText("Resend code").assert(isButton).performClick()
        assertEquals(2, tapped)
        assertEquals(listOf(HapticPattern.KeyPress, HapticPattern.KeyPress), haptics.played)
    }

    @Test
    fun loadingStateShowsItsMessage() {
        compose.setContent {
            TelemoteTheme(haptics = haptics) { LoadingState(message = "Looking for TVs") }
        }
        compose.onNodeWithText("Looking for TVs").assertExists()
    }
}

@RunWith(RobolectricTestRunner::class)
class ThemeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun darkThemeUsesTheDarkTokens() {
        var colors: TelemoteColors? = null
        var primary = Color.Unspecified
        compose.setContent {
            TelemoteTheme(darkTheme = true, haptics = NoHaptics) {
                colors = TelemoteTheme.colors
                primary = MaterialTheme.colorScheme.primary
            }
        }
        compose.waitForIdle()
        assertEquals(TelemoteColors.of(isDark = true), colors)
        assertEquals(TelemoteColors.of(isDark = true).accent, primary)
    }

    @Test
    fun theThemePlaysHapticsThroughTheView() {
        var haptics: Haptics? = null
        compose.setContent {
            TelemoteTheme { haptics = TelemoteTheme.haptics }
        }
        compose.waitForIdle()
        assertTrue(haptics is ViewHaptics)
    }

    @Test
    @Config(qualifiers = "ar")
    fun physicalDirectionIsLeftToRightInsideArabic() {
        var outside: LayoutDirection? = null
        var inside: LayoutDirection? = null
        compose.setContent {
            TelemoteTheme(haptics = NoHaptics) {
                outside = LocalLayoutDirection.current
                PhysicalDirection { inside = LocalLayoutDirection.current }
            }
        }
        compose.waitForIdle()
        assertEquals(LayoutDirection.Rtl, outside)
        assertEquals(LayoutDirection.Ltr, inside)
    }

    @Test
    fun cappedFontScaleStopsGrowingAtItsMaximum() {
        var large = 0f
        var small = 0f
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 2f)) {
                CappedFontScale { large = LocalDensity.current.fontScale }
            }
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 1.2f)) {
                CappedFontScale { small = LocalDensity.current.fontScale }
            }
        }
        compose.waitForIdle()
        assertEquals(CAPPED_FONT_SCALE, large, 0.001f)
        assertEquals(1.2f, small, 0.001f)
    }

    @Test
    fun accessibilityFontScaleStartsAtOneAndAHalf() {
        var atDefault = true
        var atLargest = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 1f)) {
                atDefault = isAccessibilityFontScale
            }
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale = 2f)) {
                atLargest = isAccessibilityFontScale
            }
        }
        compose.waitForIdle()
        assertFalse(atDefault)
        assertTrue(atLargest)
    }
}
