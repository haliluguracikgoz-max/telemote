package app.telemote.features.remote.demo

import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import java.text.NumberFormat
import kotlin.time.ComparableTimeMark
import kotlin.time.TimeSource

/**
 * A hundredth of the TV picture's height: everything on the virtual TV scales with it, like a real
 * TV's interface. Its text keeps that size at any font size the user picked: it is part of the
 * picture, which TalkBack describes as a whole.
 */
@Immutable
internal data class TvUnit(val size: Dp, private val density: Density) {
    operator fun times(factor: Float): Dp = size * factor

    /** A text size of [factor] units. */
    fun text(factor: Float): TextUnit = with(density) { (size * factor).toSp() }
}

/**
 * Text on the virtual TV, [size] units tall. With [minimumScale] below 1 it shrinks to fit its line,
 * down to that fraction of its size, as iOS's `minimumScaleFactor`.
 */
@Composable
internal fun TvText(
    text: String,
    unit: TvUnit,
    size: Float,
    modifier: Modifier = Modifier,
    weight: FontWeight = FontWeight.Normal,
    color: Color = Color.White,
    maxLines: Int = 1,
    minimumScale: Float = 1f,
    textAlign: TextAlign? = null,
    tabularDigits: Boolean = false,
) {
    val fontSize = unit.text(size)
    val style = TextStyle(
        color = color,
        fontSize = fontSize,
        fontWeight = weight,
        textAlign = textAlign ?: TextAlign.Unspecified,
        fontFeatureSettings = if (tabularDigits) "tnum" else null,
    )
    val autoSize = if (minimumScale < 1f && fontSize.value > 0f) {
        TextAutoSize.StepBased(
            minFontSize = (fontSize.value * minimumScale).sp,
            maxFontSize = fontSize.value.sp,
            stepSize = (fontSize.value * AUTO_SIZE_STEP).coerceAtLeast(MINIMUM_AUTO_SIZE_STEP).sp,
        )
    } else {
        null
    }
    BasicText(
        text = text,
        modifier = modifier,
        style = style,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        autoSize = autoSize,
    )
}

private const val AUTO_SIZE_STEP = 0.05f
private const val MINIMUM_AUTO_SIZE_STEP = 0.25f

/** [value] with the digits of the user's language, as the TV's on-screen displays show numbers. */
@Composable
internal fun tvNumber(value: Int): String {
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    return format.format(value)
}

/**
 * The animation clock of the virtual TV in seconds, updated at most every [intervalMillis] while
 * [isRunning]: frozen pictures cost no frames. Compose UI tests stop it (they end infinite
 * animations), so a screen with moving pictures still becomes idle.
 */
@Composable
internal fun tvClockSeconds(isRunning: Boolean, intervalMillis: Long): State<Double> =
    produceState(initialValue = 0.0, isRunning, intervalMillis) {
        if (isRunning) {
            everyFrame(intervalMillis) { frameMillis -> value = frameMillis / MILLIS_PER_SECOND }
        }
    }

/**
 * "Now" on [timeSource] (the Demo TV's clock, which anchors playback positions), read again at most
 * every [intervalMillis] while [isRunning], as [tvClockSeconds].
 */
@Composable
internal fun tvClockMark(
    timeSource: TimeSource.WithComparableMarks,
    isRunning: Boolean,
    intervalMillis: Long,
): State<ComparableTimeMark> {
    val initial = remember(timeSource) { timeSource.markNow() }
    return produceState(initialValue = initial, timeSource, isRunning, intervalMillis) {
        value = timeSource.markNow()
        if (isRunning) {
            everyFrame(intervalMillis) { value = timeSource.markNow() }
        }
    }
}

/** Calls [onTick] with the frame time on the first frame and then at most every [intervalMillis]. */
private suspend fun everyFrame(intervalMillis: Long, onTick: (Long) -> Unit) {
    var last = Long.MIN_VALUE
    while (true) {
        withInfiniteAnimationFrameMillis { frameMillis ->
            if (last == Long.MIN_VALUE || frameMillis - last >= intervalMillis) {
                last = frameMillis
                onTick(frameMillis)
            }
        }
    }
}

private const val MILLIS_PER_SECOND = 1000.0

/** A moving picture's frame interval: 20 frames a second, as the iOS app's timelines. */
internal const val SCENE_FRAME_MILLIS = 50L

/** The music level meter's frame interval. */
internal const val METER_FRAME_MILLIS = 80L

/** The slideshow and the text cursor change twice a second. */
internal const val SLOW_FRAME_MILLIS = 500L
