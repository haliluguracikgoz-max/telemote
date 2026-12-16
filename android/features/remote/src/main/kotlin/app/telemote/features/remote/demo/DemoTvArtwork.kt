// Ported from ios/App/Features/DemoTV/DemoTVArtwork.swift: the drawn pictures of the virtual TV.
package app.telemote.features.remote.demo

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.telemote.protocols.demotv.DemoPlayback
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.ComparableTimeMark

/**
 * A moving picture for programs and channels: drifting light over the program's colors and its icon.
 * [phase] (seconds) drives the motion; it is read while drawing, so a moving picture redraws without
 * recomposing.
 */
@Composable
internal fun DemoScene(palette: DemoPalette, icon: ImageVector, phase: () -> Double, unit: TvUnit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxSize()
            .background(palette.gradient)
            .drawBehind {
                val now = phase()
                // The main light circles slowly around the middle of the picture...
                val glow = Offset(
                    size.width * (0.5f + 0.38f * cos(now / 6).toFloat()),
                    size.height * (0.45f + 0.3f * sin(now / 9).toFloat()),
                )
                drawRect(Brush.radialGradient(listOf(palette.light.copy(alpha = 0.65f), Color.Transparent), glow, (unit * 75f).toPx()))
                // ...and a smaller highlight drifts on a different path.
                val shine = Offset(
                    size.width * (0.5f + 0.4f * sin(now / 11).toFloat()),
                    size.height * (0.6f + 0.25f * cos(now / 5).toFloat()),
                )
                drawRect(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.2f), Color.Transparent), shine, (unit * 45f).toPx()))
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.16f),
            modifier = Modifier
                .offset {
                    val now = phase()
                    IntOffset((unit * (sin(now / 8) * 6).toFloat()).roundToPx(), (unit * (cos(now / 10) * 3).toFloat()).roundToPx())
                }
                .size(unit * 32f),
        )
    }
}

/** One photo of the slideshow: a landscape drawn in the photo's colors. */
@Composable
internal fun DemoPhoto(index: Int, unit: TvUnit, modifier: Modifier = Modifier) {
    val palette = DemoPalette(hue = (index % PHOTO_HUES) / PHOTO_HUES.toDouble(), saturation = 0.5)
    Box(
        modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(palette.light, palette.dark))),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .offset(x = unit * ((index % 3 - 1) * 45f), y = unit * -20f)
                .size(unit * 20f)
                .background(Color.White.copy(alpha = 0.4f), CircleShape),
        )
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(unit * 40f)
                .background(palette.dark.copy(alpha = 0.85f), HillsShape(crest = 0.3 + (index % 4) * 0.1)),
        )
        Icon(
            DEMO_PHOTO_ICONS[index % DEMO_PHOTO_ICONS.size],
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.85f),
            modifier = Modifier.offset(y = unit * 6f).size(unit * 16f),
        )
    }
}

private const val PHOTO_HUES = 12

/** Rolling hills along the bottom of a photo. [crest] moves the first hilltop (0 to 1). */
private class HillsShape(private val crest: Double) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = Path().apply {
            moveTo(0f, size.height)
            lineTo(0f, size.height * 0.55f)
            quadraticTo(size.width * crest.toFloat(), 0f, size.width * 0.5f, size.height * 0.4f)
            quadraticTo(size.width * 0.78f, size.height * 0.95f, size.width, size.height * 0.5f)
            lineTo(size.width, size.height)
            close()
        }
        return Outline.Generic(path)
    }

    override fun equals(other: Any?): Boolean = other is HillsShape && other.crest == crest

    override fun hashCode(): Int = crest.hashCode()
}

/**
 * A level meter that dances while music plays and rests while it is paused. [phase] (seconds) is
 * read while drawing.
 */
@Composable
internal fun DemoLevelMeter(phase: () -> Double, isPlaying: Boolean, unit: TvUnit) {
    val barWidth = unit * 2.2f
    val gap = unit * 1.2f
    Canvas(Modifier.width(barWidth * LEVEL_BARS.toFloat() + gap * (LEVEL_BARS - 1).toFloat()).height(unit * 16f)) {
        val now = phase()
        val width = barWidth.toPx()
        for (bar in 0 until LEVEL_BARS) {
            val height = if (isPlaying) {
                val wave = (sin(now * (2.2 + bar * 0.7) + bar) + 1) / 2
                (unit * (3f + 13f * wave.toFloat())).toPx()
            } else {
                (unit * 2f).toPx()
            }
            drawRoundRect(
                color = Color.White.copy(alpha = 0.85f),
                topLeft = Offset(bar * (width + gap.toPx()), size.height - height),
                size = Size(width, height),
                cornerRadius = CornerRadius(width / 2),
            )
        }
    }
}

private const val LEVEL_BARS = 7

/** How far the program has played. */
@Composable
internal fun DemoProgressBar(fraction: Double, unit: TvUnit, modifier: Modifier = Modifier) {
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(unit * 1f)
            .background(Color.White.copy(alpha = 0.25f), CircleShape),
    ) {
        val filled = maxWidth * fraction.coerceIn(0.0, 1.0).toFloat()
        Box(
            Modifier
                .fillMaxHeight()
                .width(if (filled > unit * 1f) filled else unit * 1f)
                .background(Color.White, CircleShape),
        )
    }
}

/**
 * The playback controls a TV shows at the bottom of the picture: the state, the progress, and the
 * elapsed and total time.
 */
@Composable
internal fun DemoPlaybackBar(
    playback: DemoPlayback,
    now: ComparableTimeMark,
    unit: TvUnit,
    modifier: Modifier = Modifier,
    showsBackdrop: Boolean = true,
) {
    val locale = LocalConfiguration.current.locales[0]
    val position = playback.position(now)
    val status = playback.status(now)
    val backdrop = if (showsBackdrop) {
        Modifier
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f))))
            .padding(horizontal = unit * 6f, vertical = unit * 4f)
    } else {
        Modifier
    }
    Column(modifier.fillMaxWidth().then(backdrop), verticalArrangement = Arrangement.spacedBy(unit * 1.8f)) {
        Row(horizontalArrangement = Arrangement.spacedBy(unit * 1.5f), verticalAlignment = Alignment.CenterVertically) {
            Icon(status.icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(unit * 4f))
            TvText(status.text, unit, size = 3.6f, weight = FontWeight.SemiBold)
        }
        DemoProgressBar(if (playback.duration > 0) position / playback.duration else 0.0, unit)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TvText(playback.formatTime(position, locale), unit, size = 3f, weight = FontWeight.Medium, color = TEXT_DIMMED, tabularDigits = true)
            Spacer(Modifier.weight(1f).widthIn(min = unit * 1f))
            TvText(
                playback.formatTime(playback.duration, locale),
                unit,
                size = 3f,
                weight = FontWeight.Medium,
                color = TEXT_DIMMED,
                tabularDigits = true,
            )
        }
    }
}

/**
 * A dark backdrop with a glow in the palette's color, behind the home, search and music screens. The
 * glow follows the palette smoothly, as the home screen's focus moves.
 */
@Composable
internal fun DemoBackdrop(palette: DemoPalette, modifier: Modifier = Modifier) {
    val glow by animateColorAsState(palette.dark.copy(alpha = 0.9f), tween(BACKDROP_MILLIS), label = "backdrop")
    Box(
        modifier
            .fillMaxSize()
            .background(BACKDROP)
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        listOf(glow, Color.Transparent),
                        center = Offset(size.width, 0f),
                        radius = BACKDROP_GLOW_RADIUS.toPx(),
                    ),
                )
            },
    )
}

/** Rounded corners of [factor] units. */
internal fun TvUnit.corners(factor: Float) = RoundedCornerShape(this * factor)

private val BACKDROP = Color(0xFF121212)
private val BACKDROP_GLOW_RADIUS = 600.dp
private const val BACKDROP_MILLIS = 300

/** Secondary text on the TV: times and values. */
internal val TEXT_DIMMED = Color.White.copy(alpha = 0.8f)
