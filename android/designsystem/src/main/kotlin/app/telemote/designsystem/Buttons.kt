package app.telemote.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import app.telemote.designsystem.generated.Tokens
import kotlin.math.max

/**
 * The main call to action of a screen: a full-width accent button (danger when [isDestructive])
 * with Material 3 Expressive's press shape. With [isLoading] it shows a spinner in place of its
 * text and cannot be pressed. A press plays [haptic].
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    isDestructive: Boolean = false,
    haptic: HapticPattern? = HapticPattern.FirmPress,
) {
    val colors = TelemoteTheme.colors
    val haptics = LocalHaptics.current
    val container = if (isDestructive) colors.danger else colors.accent
    Button(
        onClick = {
            haptic?.let(haptics::play)
            onClick()
        },
        shapes = ButtonDefaults.shapes(),
        modifier = modifier.fillMaxWidth().heightIn(min = ACTION_BUTTON_HEIGHT.dp),
        enabled = enabled && !isLoading,
        colors = ButtonDefaults.buttonColors(
            containerColor = container,
            contentColor = colors.onAccent,
            disabledContainerColor = container.copy(alpha = DISABLED_ALPHA),
            disabledContentColor = colors.onAccent.copy(alpha = if (isLoading) 1f else DISABLED_ALPHA),
        ),
        contentPadding = ACTION_PADDING,
    ) {
        ActionLabel(text, isLoading, spinner = colors.onAccent)
    }
}

/**
 * A secondary action beside a primary one: a full-width tonal button with accent text (danger when
 * [isDestructive]).
 */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    isDestructive: Boolean = false,
    haptic: HapticPattern? = HapticPattern.KeyPress,
) {
    val colors = TelemoteTheme.colors
    val haptics = LocalHaptics.current
    val foreground = if (isDestructive) colors.danger else colors.accent
    FilledTonalButton(
        onClick = {
            haptic?.let(haptics::play)
            onClick()
        },
        shapes = ButtonDefaults.shapes(),
        modifier = modifier.fillMaxWidth().heightIn(min = ACTION_BUTTON_HEIGHT.dp),
        enabled = enabled && !isLoading,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = colors.surfaceElevated,
            contentColor = foreground,
            disabledContainerColor = colors.surfaceElevated.copy(alpha = DISABLED_ALPHA),
            disabledContentColor = foreground.copy(alpha = if (isLoading) 1f else DISABLED_ALPHA),
        ),
        border = BorderStroke(0.5.dp, colors.separator),
        contentPadding = ACTION_PADDING,
    ) {
        ActionLabel(text, isLoading, spinner = foreground)
    }
}

/**
 * A low-emphasis text action ("Resend code"): accent text (danger when [isDestructive]) without a
 * background, at least [TelemoteSizes.minTouchTarget] tall, with Material's ripple. Its text is
 * inset by `Spacing.sm`: [alignedWithText] lines it up with text above it instead.
 */
@Composable
fun TertiaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isDestructive: Boolean = false,
    textAlign: TextAlign = TextAlign.Center,
    haptic: HapticPattern? = HapticPattern.KeyPress,
) {
    val colors = TelemoteTheme.colors
    val haptics = LocalHaptics.current
    val foreground = if (isDestructive) colors.danger else colors.accent
    Box(
        modifier = modifier
            .heightIn(min = TelemoteSizes.minTouchTarget)
            .clip(RoundedCornerShape(Tokens.Radius.md.dp))
            .clickable(enabled = enabled, role = Role.Button) {
                haptic?.let(haptics::play)
                onClick()
            }
            .padding(horizontal = Tokens.Spacing.sm.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = Tokens.Typography.headline.textStyle,
            color = if (enabled) foreground else foreground.copy(alpha = DISABLED_ALPHA),
            textAlign = textAlign,
        )
    }
}

/**
 * Lets a [TertiaryButton] reach `Spacing.sm` beyond its slot on both sides, so its text lines up
 * with the text above it (the right edge in Arabic) while its touch area and ripple stay whole.
 */
fun Modifier.alignedWithText(): Modifier = horizontalOutset(Tokens.Spacing.sm.dp)

/** Grows the content by [amount] on each side without taking more room: a negative padding. */
fun Modifier.horizontalOutset(amount: Dp): Modifier =
    layout { measurable, constraints ->
        val extra = amount.roundToPx()
        val placeable = measurable.measure(constraints.offset(horizontal = 2 * extra))
        val width = max(placeable.width - 2 * extra, constraints.minWidth)
        layout(width, placeable.height) {
            placeable.placeRelative(-extra, 0)
        }
    }

@Composable
private fun ActionLabel(text: String, isLoading: Boolean, spinner: Color) {
    Box(contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = Tokens.Typography.headline.textStyle,
            textAlign = TextAlign.Center,
            modifier = Modifier.alpha(if (isLoading) 0f else 1f),
        )
        if (isLoading) {
            CircularProgressIndicator(modifier = Modifier.size(SPINNER_SIZE.dp), color = spinner, strokeWidth = 2.dp)
        }
    }
}

private const val ACTION_BUTTON_HEIGHT = 52.0
private const val SPINNER_SIZE = 22.0
private const val DISABLED_ALPHA = 0.45f
private val ACTION_PADDING = PaddingValues(horizontal = Tokens.Spacing.lg.dp, vertical = Tokens.Spacing.md.dp)
