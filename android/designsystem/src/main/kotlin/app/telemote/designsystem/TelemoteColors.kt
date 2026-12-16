package app.telemote.designsystem

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import app.telemote.designsystem.generated.ColorToken
import app.telemote.designsystem.generated.Tokens

/** The Compose color of this token in the light or the dark theme. */
fun ColorToken.color(isDark: Boolean): Color = Color(if (isDark) dark else light)

/**
 * Every color token for one theme. Material 3's [ColorScheme] gets the ones it has a slot for
 * ([toColorScheme]); the rest (remote keys, the D-pad ring, status colors, the Demo TV's bezel) are
 * only here: read them with `TelemoteTheme.colors`.
 */
@Immutable
data class TelemoteColors(
    val isDark: Boolean,
    val brandTeal: Color,
    val brandCyan: Color,
    val brandIndigo: Color,
    val brandMidnight: Color,
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accent: Color,
    val onAccent: Color,
    val separator: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val pressedOverlay: Color,
    val remoteButton: Color,
    val remoteButtonPressed: Color,
    val dpadRing: Color,
    val shadow: Color,
    val tvBezel: Color,
    val tvScreenOff: Color,
    val tvStandbyLight: Color,
) {
    /**
     * The Material 3 scheme. Screens sit on `background`; cards and lists on `surface`
     * (`surfaceContainerHighest`, the filled card's color); sheets, menus and dialogs on
     * `surfaceElevated` (`surfaceContainerLow` to `surfaceContainerHigh`). App bars use
     * `surface`, which is the screen background, as the iOS navigation bar does.
     */
    fun toColorScheme(): ColorScheme {
        val scheme = if (isDark) darkColorScheme() else lightColorScheme()
        return scheme.copy(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = remoteButtonPressed,
            onPrimaryContainer = textPrimary,
            inversePrimary = brandTeal,
            secondary = accent,
            onSecondary = onAccent,
            secondaryContainer = remoteButtonPressed,
            onSecondaryContainer = textPrimary,
            tertiary = brandIndigo,
            onTertiary = Color.White,
            tertiaryContainer = surfaceElevated,
            onTertiaryContainer = textPrimary,
            background = background,
            onBackground = textPrimary,
            surface = background,
            onSurface = textPrimary,
            surfaceVariant = surface,
            onSurfaceVariant = textSecondary,
            surfaceTint = accent,
            inverseSurface = textPrimary,
            inverseOnSurface = background,
            error = danger,
            onError = onAccent,
            errorContainer = surfaceElevated,
            onErrorContainer = danger,
            outline = textSecondary,
            outlineVariant = separator,
            surfaceBright = surfaceElevated,
            surfaceDim = background,
            surfaceContainerLowest = surface,
            surfaceContainerLow = surfaceElevated,
            surfaceContainer = surfaceElevated,
            surfaceContainerHigh = surfaceElevated,
            surfaceContainerHighest = surface,
        )
    }

    companion object {
        /** The colors of the light ([isDark] false) or the dark theme, from the generated tokens. */
        fun of(isDark: Boolean): TelemoteColors {
            val color = Tokens.Color
            return TelemoteColors(
                isDark = isDark,
                brandTeal = color.brandTeal.color(isDark),
                brandCyan = color.brandCyan.color(isDark),
                brandIndigo = color.brandIndigo.color(isDark),
                brandMidnight = color.brandMidnight.color(isDark),
                background = color.background.color(isDark),
                surface = color.surface.color(isDark),
                surfaceElevated = color.surfaceElevated.color(isDark),
                textPrimary = color.textPrimary.color(isDark),
                textSecondary = color.textSecondary.color(isDark),
                accent = color.accent.color(isDark),
                onAccent = color.onAccent.color(isDark),
                separator = color.separator.color(isDark),
                success = color.success.color(isDark),
                warning = color.warning.color(isDark),
                danger = color.danger.color(isDark),
                pressedOverlay = color.pressedOverlay.color(isDark),
                remoteButton = color.remoteButton.color(isDark),
                remoteButtonPressed = color.remoteButtonPressed.color(isDark),
                dpadRing = color.dpadRing.color(isDark),
                shadow = color.shadow.color(isDark),
                tvBezel = color.tvBezel.color(isDark),
                tvScreenOff = color.tvScreenOff.color(isDark),
                tvStandbyLight = color.tvStandbyLight.color(isDark),
            )
        }
    }
}
