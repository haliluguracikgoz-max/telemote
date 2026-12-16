package app.telemote.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.generated.ColorToken
import app.telemote.designsystem.generated.Tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class TokensTest {
    @Test
    fun decodesArgbComponents() {
        val token = ColorToken(light = 0xCC336699, dark = 0xFF000000)
        val light = token.color(isDark = false)
        assertEquals(0x33 / 255f, light.red, 0.001f)
        assertEquals(0x66 / 255f, light.green, 0.001f)
        assertEquals(0x99 / 255f, light.blue, 0.001f)
        assertEquals(0xCC / 255f, light.alpha, 0.001f)
        val dark = token.color(isDark = true)
        assertEquals(0f, dark.red, 0.001f)
        assertEquals(1f, dark.alpha, 0.001f)
    }

    @Test
    fun contrastRatioMatchesWcagReferenceValues() {
        assertEquals(21.0, contrastRatio(0xFFFFFFFF, 0xFF000000), 0.01)
        assertEquals(1.0, contrastRatio(0xFFFFFFFF, 0xFFFFFFFF), 0.0001)
    }

    @Test
    fun textColorsMeetWcagAA() {
        val pairs = listOf(
            "textPrimary on background" to (Tokens.Color.textPrimary to Tokens.Color.background),
            "textSecondary on background" to (Tokens.Color.textSecondary to Tokens.Color.background),
            "textPrimary on surface" to (Tokens.Color.textPrimary to Tokens.Color.surface),
            "textSecondary on surface" to (Tokens.Color.textSecondary to Tokens.Color.surface),
            "onAccent on accent" to (Tokens.Color.onAccent to Tokens.Color.accent),
            "onAccent on danger" to (Tokens.Color.onAccent to Tokens.Color.danger),
            "accent on background" to (Tokens.Color.accent to Tokens.Color.background),
            "accent on surfaceElevated" to (Tokens.Color.accent to Tokens.Color.surfaceElevated),
            "textPrimary on remoteButton" to (Tokens.Color.textPrimary to Tokens.Color.remoteButton),
            "textPrimary on remoteButtonPressed" to (Tokens.Color.textPrimary to Tokens.Color.remoteButtonPressed),
            "textSecondary on remoteButton" to (Tokens.Color.textSecondary to Tokens.Color.remoteButton),
            // Android: the toast's and the status chip's text.
            "textPrimary on surfaceElevated" to (Tokens.Color.textPrimary to Tokens.Color.surfaceElevated),
        )
        for ((name, pair) in pairs) {
            assertContrast(name, pair.first, pair.second, minimum = 4.5)
        }
    }

    /** Icons, status dots and rings are non-text UI: WCAG 2.1 asks for 3:1 (1.4.11). */
    @Test
    fun controlColorsMeetNonTextContrast() {
        val pairs = listOf(
            "danger on remoteButton" to (Tokens.Color.danger to Tokens.Color.remoteButton),
            "dpadRing on remoteButton" to (Tokens.Color.dpadRing to Tokens.Color.remoteButton),
            "dpadRing on background" to (Tokens.Color.dpadRing to Tokens.Color.background),
            "success on surfaceElevated" to (Tokens.Color.success to Tokens.Color.surfaceElevated),
            "warning on surfaceElevated" to (Tokens.Color.warning to Tokens.Color.surfaceElevated),
            "danger on surfaceElevated" to (Tokens.Color.danger to Tokens.Color.surfaceElevated),
            "tvStandbyLight on tvBezel" to (Tokens.Color.tvStandbyLight to Tokens.Color.tvBezel),
        )
        for ((name, pair) in pairs) {
            assertContrast(name, pair.first, pair.second, minimum = 3.0)
        }
    }

    @Test
    fun remoteKeysAreLargerThanTheMinimumTouchTarget() {
        assertTrue(Tokens.Size.remoteButton >= TelemoteSizes.minTouchTargetValue)
        assertTrue(Tokens.Size.dpadDiameter >= DPadGeometry.MINIMUM_DIAMETER)
    }

    @Test
    fun touchTargetsAreAtLeast48Dp() {
        assertTrue(TelemoteSizes.minTouchTarget >= 48.dp)
        assertTrue(Tokens.Size.minTouchTarget >= 44)
    }

    // Theme mapping.

    @Test
    fun colorSchemesTakeTheTokenColors() {
        for (isDark in listOf(false, true)) {
            val colors = TelemoteColors.of(isDark)
            val scheme = colors.toColorScheme()
            assertEquals(Tokens.Color.accent.color(isDark), scheme.primary)
            assertEquals(Tokens.Color.onAccent.color(isDark), scheme.onPrimary)
            assertEquals(Tokens.Color.background.color(isDark), scheme.background)
            assertEquals(Tokens.Color.background.color(isDark), scheme.surface)
            assertEquals(Tokens.Color.textPrimary.color(isDark), scheme.onSurface)
            assertEquals(Tokens.Color.textSecondary.color(isDark), scheme.onSurfaceVariant)
            assertEquals(Tokens.Color.danger.color(isDark), scheme.error)
            assertEquals(Tokens.Color.separator.color(isDark), scheme.outlineVariant)
            assertEquals(Tokens.Color.surfaceElevated.color(isDark), scheme.surfaceContainerHigh)
            assertEquals(Tokens.Color.dpadRing.color(isDark), colors.dpadRing)
            assertEquals(isDark, colors.isDark)
        }
    }

    @Test
    fun lightAndDarkDiffer() {
        assertTrue(TelemoteColors.of(isDark = false).background != TelemoteColors.of(isDark = true).background)
    }

    @Test
    fun typeScaleUsesTheTokenWeights() {
        assertEquals(FontWeight.Bold, TelemoteTypography.headlineLarge.fontWeight)
        assertEquals(FontWeight.Bold, TelemoteTypography.headlineMedium.fontWeight)
        assertEquals(FontWeight.SemiBold, TelemoteTypography.titleLarge.fontWeight)
        assertEquals(FontWeight.SemiBold, TelemoteTypography.titleMedium.fontWeight)
        assertEquals(FontWeight.Normal, TelemoteTypography.bodyLarge.fontWeight)
        assertEquals(FontWeight.Medium, TelemoteTypography.labelMedium.fontWeight)
    }

    @Test
    fun shapesUseTheRadiusTokens() {
        assertEquals(RoundedCornerShape(Tokens.Radius.sm.dp), TelemoteShapes.extraSmall)
        assertEquals(RoundedCornerShape(Tokens.Radius.md.dp), TelemoteShapes.small)
        assertEquals(RoundedCornerShape(Tokens.Radius.lg.dp), TelemoteShapes.medium)
        assertEquals(RoundedCornerShape(Tokens.Radius.xl.dp), TelemoteShapes.large)
    }

    private fun assertContrast(name: String, foreground: ColorToken, background: ColorToken, minimum: Double) {
        val light = contrastRatio(foreground.light, background.light)
        val dark = contrastRatio(foreground.dark, background.dark)
        assertTrue("$name (light) is $light", light >= minimum)
        assertTrue("$name (dark) is $dark", dark >= minimum)
    }

    /** WCAG 2.1 contrast of two opaque 0xAARRGGBB colors. */
    private fun contrastRatio(first: Long, second: Long): Double {
        val a = luminance(first)
        val b = luminance(second)
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }

    private fun luminance(argb: Long): Double {
        fun channel(shift: Int): Double {
            val value = ((argb shr shift) and 0xFF) / 255.0
            return if (value <= 0.03928) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}
