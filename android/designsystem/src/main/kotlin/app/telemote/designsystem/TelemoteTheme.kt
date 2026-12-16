package app.telemote.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.generated.Tokens
import kotlin.math.max
import kotlin.math.min

/** The colors of the current theme. Inside `TelemoteTheme` they follow light and dark mode. */
val LocalTelemoteColors = staticCompositionLocalOf { TelemoteColors.of(isDark = false) }

/**
 * Telemote's Material 3 Expressive theme: colors from the design tokens (no dynamic color: the
 * brand stays), Material's type scale with the token weights, corner radii from the tokens and
 * the expressive motion scheme. It also provides the haptics player ([LocalHaptics]).
 *
 * @param haptics the player controls use; null plays through this screen's [android.view.View].
 */
@Composable
fun TelemoteTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    haptics: Haptics? = null,
    content: @Composable () -> Unit,
) {
    val colors = remember(darkTheme) { TelemoteColors.of(darkTheme) }
    val colorScheme = remember(colors) { colors.toColorScheme() }
    val view = LocalView.current
    val player = haptics ?: remember(view) { ViewHaptics(view) }
    CompositionLocalProvider(LocalTelemoteColors provides colors, LocalHaptics provides player) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            motionScheme = MotionScheme.expressive(),
            shapes = TelemoteShapes,
            typography = TelemoteTypography,
            content = content,
        )
    }
}

/** Reads the theme: `TelemoteTheme.colors.dpadRing`, `TelemoteTheme.haptics.play(...)`. */
object TelemoteTheme {
    val colors: TelemoteColors
        @Composable
        @ReadOnlyComposable
        get() = LocalTelemoteColors.current

    val haptics: Haptics
        @Composable
        @ReadOnlyComposable
        get() = LocalHaptics.current
}

/** Sizes the tokens do not settle alone on Android. */
object TelemoteSizes {
    /**
     * The smallest touch target: 48 dp on Android (Material and the Play accessibility checks),
     * where iOS uses the token's 44 points.
     */
    val minTouchTarget: Dp = max(Tokens.Size.minTouchTarget, ANDROID_MIN_TOUCH_TARGET).dp

    /** [minTouchTarget] as a number, for layout math. */
    val minTouchTargetValue: Double get() = max(Tokens.Size.minTouchTarget, ANDROID_MIN_TOUCH_TARGET)

    private const val ANDROID_MIN_TOUCH_TARGET = 48.0
}

/**
 * Keeps a control with a physical or temporal direction left-to-right in every language, including
 * right-to-left Arabic: D-pad arrows, touchpad gestures, media transport, seek and progress bars,
 * the number pad and keyboard arrow keys (spec §10). Everything else mirrors.
 */
@Composable
fun PhysicalDirection(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)
}

/**
 * Caps the user's font size at [maximum] for [content]: words inside fixed-size controls (the OK
 * key, the rocker captions) stop growing where every language still fits, as iOS stops them at
 * xxxLarge. TalkBack still reads them at any size.
 */
@Composable
fun CappedFontScale(maximum: Float = CAPPED_FONT_SCALE, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    if (density.fontScale <= maximum) {
        content()
    } else {
        CompositionLocalProvider(
            LocalDensity provides Density(density.density, fontScale = min(density.fontScale, maximum)),
            content = content,
        )
    }
}

/** The font scale iOS's xxxLarge text size corresponds to: the cap of [CappedFontScale]. */
const val CAPPED_FONT_SCALE: Float = 1.35f

/**
 * Whether the user chose one of the largest font sizes (Android 14's 150 % and up), where iOS
 * would use an accessibility text size: layouts stack and scroll then.
 */
val isAccessibilityFontScale: Boolean
    @Composable
    @ReadOnlyComposable
    get() = LocalDensity.current.fontScale >= ACCESSIBILITY_FONT_SCALE

private const val ACCESSIBILITY_FONT_SCALE = 1.5f
