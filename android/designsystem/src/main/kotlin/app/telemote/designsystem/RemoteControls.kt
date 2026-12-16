package app.telemote.designsystem

import android.icu.text.NumberFormat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.generated.Tokens
import kotlin.math.min

/** How a remote key is filled. */
enum class RemoteKeyProminence {
    /** The standard key fill with a primary-text symbol. */
    Standard,

    /** The accent fill (OK). */
    Accent,

    /** The standard fill with a danger-colored symbol (power). */
    Destructive,
}

/** A closed polygon with points from 0 to 1, scaled to the rectangle it is drawn in (D-pad segments). */
@Immutable
class PolygonShape(private val points: List<PadPoint>) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = Path()
        val first = points.firstOrNull() ?: return Outline.Generic(path)
        path.moveTo((first.x * size.width).toFloat(), (first.y * size.height).toFloat())
        for (point in points.drop(1)) {
            path.lineTo((point.x * size.width).toFloat(), (point.y * size.height).toFloat())
        }
        path.close()
        return Outline.Generic(path)
    }

    override fun equals(other: Any?): Boolean = other is PolygonShape && other.points == points

    override fun hashCode(): Int = points.hashCode()
}

/** The halves of a rocker: rounded on one end, square on the other. */
fun rockerHalfShape(isTop: Boolean, radius: Dp): Shape =
    if (isTop) {
        RoundedCornerShape(topStart = radius, topEnd = radius)
    } else {
        RoundedCornerShape(bottomStart = radius, bottomEnd = radius)
    }

// MARK: - Key

/**
 * A remote key: a symbol or a short text on a key with an immediate press state and haptic. The
 * caller sets its size (at least [TelemoteSizes.minTouchTarget]).
 */
@Composable
fun RemoteButton(
    action: RemoteControlAction,
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    prominence: RemoteKeyProminence = RemoteKeyProminence.Standard,
    content: @Composable () -> Unit,
) {
    val haptics = LocalHaptics.current
    val current = rememberUpdatedState(action)
    val delay = LocalRemotePressDelay.current
    var isPressed by remember { mutableStateOf(false) }
    var isFocused by remember { mutableStateOf(false) }
    val reporter = remember(haptics) { PressReporter(haptics) { isPressed = it } }
    val look = rememberKeyLook(prominence, isPressed = isPressed, isFocused = isFocused)
    Box(
        modifier = modifier
            .remotePressable(current, delay, reporter, onFocusChange = { isFocused = it })
            .keyBody(shape, look),
        contentAlignment = Alignment.Center,
    ) {
        RemoteKeyContent(prominence, content)
    }
}

/** A key that shows [icon]. `action.label` must name it for TalkBack. */
@Composable
fun RemoteButton(
    icon: ImageVector,
    action: RemoteControlAction,
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    prominence: RemoteKeyProminence = RemoteKeyProminence.Standard,
) {
    RemoteButton(action = action, modifier = modifier, shape = shape, prominence = prominence) {
        RemoteSymbol(icon)
    }
}

/** An icon sized for remote keys. It grows with the font size, up to a limit. */
@Composable
fun RemoteSymbol(icon: ImageVector, modifier: Modifier = Modifier) {
    val fontScale = LocalDensity.current.fontScale
    val size = min(SYMBOL_SIZE * fontScale, SYMBOL_MAXIMUM_SIZE).dp
    Icon(imageVector = icon, contentDescription = null, modifier = modifier.size(size))
}

private const val SYMBOL_SIZE = 24f
private const val SYMBOL_MAXIMUM_SIZE = 36f

/** How a key looks right now: its press scale (animated), fills and outline. */
@Stable
internal class KeyLook(
    val scale: State<Float>,
    val fill: Color,
    val overlay: Color,
    val borderWidth: Dp,
    val borderColor: Color,
)

/** The look of a key in its current press and focus state. */
@Composable
internal fun rememberKeyLook(prominence: RemoteKeyProminence, isPressed: Boolean, isFocused: Boolean): KeyLook {
    val colors = TelemoteTheme.colors
    val scale = animateFloatAsState(
        targetValue = if (isPressed) PRESSED_SCALE else 1f,
        animationSpec = if (isPressed) snap() else tween((Tokens.Motion.normal * MILLIS_PER_SECOND).toInt()),
        label = "remoteKeyScale",
    )
    val isAccent = prominence == RemoteKeyProminence.Accent
    val pressedFill = if (isAccent) colors.pressedOverlay else colors.remoteButtonPressed
    val highlighted = isPressed || isFocused
    return KeyLook(
        scale = scale,
        fill = if (isAccent) colors.accent else colors.remoteButton,
        overlay = if (isPressed) pressedFill else Color.Transparent,
        borderWidth = if (highlighted) 1.5.dp else 0.75.dp,
        borderColor = if (highlighted) colors.dpadRing else colors.separator.copy(alpha = 0.6f),
    )
}

/** Draws a key: press scale, fill, pressed glow and outline. The scale is read while drawing only. */
internal fun Modifier.keyBody(shape: Shape, look: KeyLook): Modifier =
    graphicsLayer {
        scaleX = look.scale.value
        scaleY = look.scale.value
    }
        .background(look.fill, shape)
        .background(look.overlay, shape)
        .border(width = look.borderWidth, color = look.borderColor, shape = shape)

private const val MILLIS_PER_SECOND = 1000

@Composable
internal fun RemoteKeyContent(prominence: RemoteKeyProminence, content: @Composable () -> Unit) {
    val colors = TelemoteTheme.colors
    val foreground = when (prominence) {
        RemoteKeyProminence.Standard -> colors.textPrimary
        RemoteKeyProminence.Accent -> colors.onAccent
        RemoteKeyProminence.Destructive -> colors.danger
    }
    CompositionLocalProvider(LocalContentColor provides foreground, content = content)
}

private const val PRESSED_SCALE = 0.94f

// MARK: - Rocker

/**
 * A vertical rocker for volume or channels: increase on top, decrease at the bottom, and a short
 * caption between them ("VOL", "CH"). TalkBack skips the caption; each half has its own label.
 */
@Composable
fun RemoteRocker(
    caption: String,
    increase: RemoteControlAction,
    decrease: RemoteControlAction,
    increaseIcon: ImageVector,
    decreaseIcon: ImageVector,
    modifier: Modifier = Modifier,
    width: Dp = Tokens.Size.remoteButton.dp,
    segmentHeight: Dp = (Tokens.Size.remoteButton * 1.15).dp,
) {
    val colors = TelemoteTheme.colors
    val capsule = RoundedCornerShape(percent = 50)
    Column(
        modifier = modifier
            .width(width)
            .shadow(elevation = 3.dp, shape = capsule, clip = false, ambientColor = colors.shadow, spotColor = colors.shadow)
            .background(colors.remoteButton, capsule),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RemoteButton(
            icon = increaseIcon,
            action = increase,
            modifier = Modifier.fillMaxWidth().heightIn(min = segmentHeight),
            shape = rockerHalfShape(isTop = true, radius = width / 2),
        )
        CappedFontScale {
            Text(
                text = caption,
                style = Tokens.Typography.caption.textStyle,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = ROCKER_CAPTION_HEIGHT.dp)
                    .wrapContentHeight()
                    .padding(horizontal = Tokens.Spacing.xs.dp)
                    .clearAndSetSemantics {},
            )
        }
        RemoteButton(
            icon = decreaseIcon,
            action = decrease,
            modifier = Modifier.fillMaxWidth().heightIn(min = segmentHeight),
            shape = rockerHalfShape(isTop = false, radius = width / 2),
        )
    }
}

/** The caption between a rocker's halves, in dp (it does not scale with the keys). */
const val ROCKER_CAPTION_HEIGHT: Double = 26.0

// MARK: - Number pad

/** An extra key in the bottom corners of the number pad, such as "previous channel". */
@Immutable
class RemoteNumberPadAccessory(val icon: ImageVector, val action: RemoteControlAction)

/**
 * The 3 x 4 number pad: 1 to 9, then an optional accessory, 0 and another optional accessory.
 * Digits are written in the user's numbering system; the layout stays left-to-right in every
 * language (physical direction).
 */
@Composable
fun RemoteNumberPad(
    digit: (Int) -> RemoteControlAction,
    modifier: Modifier = Modifier,
    keySize: Dp = Tokens.Size.remoteButton.dp,
    spacing: Dp = Tokens.Spacing.lg.dp,
    bottomStart: RemoteNumberPadAccessory? = null,
    bottomEnd: RemoteNumberPadAccessory? = null,
) {
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    PhysicalDirection {
        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(spacing)) {
            for (row in 0 until 3) {
                Row(horizontalArrangement = Arrangement.spacedBy(spacing)) {
                    for (column in 1..3) {
                        DigitKey(row * 3 + column, format, digit, keySize)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(spacing)) {
                AccessoryKey(bottomStart, keySize)
                DigitKey(0, format, digit, keySize)
                AccessoryKey(bottomEnd, keySize)
            }
        }
    }
}

@Composable
private fun DigitKey(value: Int, format: NumberFormat, digit: (Int) -> RemoteControlAction, keySize: Dp) {
    RemoteButton(action = digit(value), modifier = Modifier.size(keySize)) {
        Text(
            text = format.format(value.toLong()),
            style = Tokens.Typography.title2.textStyle.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
        )
    }
}

@Composable
private fun AccessoryKey(accessory: RemoteNumberPadAccessory?, keySize: Dp) {
    if (accessory != null) {
        RemoteButton(icon = accessory.icon, action = accessory.action, modifier = Modifier.size(keySize))
    } else {
        Box(Modifier.size(keySize))
    }
}

// MARK: - Key row

/** A key in a [RemoteKeyRow]. */
@Immutable
class RemoteKeyItem(
    val id: String,
    val icon: ImageVector,
    val action: RemoteControlAction,
    val prominence: RemoteKeyProminence = RemoteKeyProminence.Standard,
)

/**
 * A row of round keys. Media transport rows keep their physical order (rewind on the left) in
 * every language; other rows, such as Back, Home and Menu, mirror in right-to-left languages.
 */
@Composable
fun RemoteKeyRow(
    items: List<RemoteKeyItem>,
    keepsPhysicalDirection: Boolean,
    modifier: Modifier = Modifier,
    keySize: Dp = Tokens.Size.remoteButton.dp,
    spacing: Dp = Tokens.Spacing.lg.dp,
) {
    val row: @Composable () -> Unit = {
        Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(spacing)) {
            for (item in items) {
                RemoteButton(
                    icon = item.icon,
                    action = item.action,
                    modifier = Modifier.size(keySize),
                    prominence = item.prominence,
                )
            }
        }
    }
    if (keepsPhysicalDirection) PhysicalDirection(row) else row()
}

/** The arrow drawn on a D-pad segment. The D-pad is always left-to-right, so nothing mirrors. */
val DPadDirection.icon: ImageVector
    get() = when (this) {
        DPadDirection.Up -> Icons.Rounded.KeyboardArrowUp
        DPadDirection.Down -> Icons.Rounded.KeyboardArrowDown
        DPadDirection.Left -> Icons.AutoMirrored.Rounded.KeyboardArrowLeft
        DPadDirection.Right -> Icons.AutoMirrored.Rounded.KeyboardArrowRight
    }
