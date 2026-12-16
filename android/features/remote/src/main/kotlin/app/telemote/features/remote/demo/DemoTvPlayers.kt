// Ported from ios/App/Features/DemoTV/DemoTVPlayers.swift.
package app.telemote.features.remote.demo

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import app.telemote.protocols.demotv.DemoApp
import app.telemote.protocols.demotv.DemoChannel
import app.telemote.protocols.demotv.DemoPlayback
import kotlin.time.TimeSource
import app.telemote.l10n.R as L10n

/** A live channel: its moving picture and the broadcaster's corner mark. */
@Composable
internal fun DemoLiveChannel(channel: DemoChannel, unit: TvUnit) {
    val clock = tvClockSeconds(isRunning = true, intervalMillis = SCENE_FRAME_MILLIS)
    Crossfade(channel, Modifier.fillMaxSize(), animationSpec = tween(CHANGE_MILLIS), label = "channel") { shown ->
        Box(Modifier.fillMaxSize()) {
            DemoScene(shown.genre.palette, shown.genre.icon, phase = { clock.value }, unit = unit)
            Icon(
                shown.genre.icon,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.75f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(unit * 5f)
                    .size(unit * 4.5f),
            )
        }
    }
}

/** An input with nothing connected to it. */
@Composable
internal fun DemoNoSignal(inputName: String, unit: TvUnit) {
    Box(Modifier.fillMaxSize().background(NO_SIGNAL_BACKGROUND), contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .background(Color.White.copy(alpha = 0.07f), unit.corners(2.5f))
                .padding(horizontal = unit * 7f, vertical = unit * 5f),
            verticalArrangement = Arrangement.spacedBy(unit * 2f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Rounded.Cable, contentDescription = null, tint = Color.White, modifier = Modifier.size(unit * 9f))
            TvText(stringResource(L10n.string.demo_no_signal), unit, size = 6f, weight = FontWeight.SemiBold)
            TvText(
                stringResource(L10n.string.demo_no_signal_detail, inputName),
                unit,
                size = 3.4f,
                color = Color.White.copy(alpha = 0.7f),
                maxLines = 2,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * A movie, series, sports or kids program. The picture moves with the playback position: it freezes
 * while paused and runs faster or backwards while seeking.
 */
@Composable
internal fun DemoVideoPlayer(
    app: DemoApp,
    playback: DemoPlayback?,
    showsControls: Boolean,
    unit: TvUnit,
    timeSource: TimeSource.WithComparableMarks,
) {
    val now = tvClockMark(timeSource, isRunning = playback?.isPaused == false, intervalMillis = SCENE_FRAME_MILLIS)
    Box(Modifier.fillMaxSize()) {
        DemoScene(app.palette, app.icon, phase = { playback?.position(now.value) ?: 0.0 }, unit = unit)
        AnimatedVisibility(
            visible = showsControls && playback != null,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(CONTROLS_MILLIS)) { it } + fadeIn(tween(CONTROLS_MILLIS)),
            exit = slideOutVertically(tween(CONTROLS_MILLIS)) { it } + fadeOut(tween(CONTROLS_MILLIS)),
        ) {
            if (playback != null) {
                DemoPlaybackBar(playback, now.value, unit)
            }
        }
    }
}

/** A song: the cover, a level meter that moves while it plays, and its progress. */
@Composable
internal fun DemoMusicPlayer(app: DemoApp, playback: DemoPlayback?, unit: TvUnit, timeSource: TimeSource.WithComparableMarks) {
    val isPlaying = playback?.isPaused == false
    val now = tvClockMark(timeSource, isRunning = isPlaying, intervalMillis = METER_FRAME_MILLIS)
    val meter = tvClockSeconds(isRunning = isPlaying, intervalMillis = METER_FRAME_MILLIS)
    Box(Modifier.fillMaxSize()) {
        DemoBackdrop(app.palette)
        Row(
            Modifier
                .fillMaxSize()
                .padding(horizontal = unit * 9f),
            horizontalArrangement = Arrangement.spacedBy(unit * 7f, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(unit * 52f)
                    .shadow(unit * 3f, unit.corners(3f), ambientColor = Color.Black, spotColor = Color.Black)
                    .background(app.palette.gradient, unit.corners(3f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(app.icon, contentDescription = null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(unit * 20f))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(unit * 5f)) {
                DemoLevelMeter(phase = { meter.value }, isPlaying = isPlaying, unit = unit)
                if (playback != null) {
                    DemoPlaybackBar(playback, now.value, unit, showsBackdrop = false)
                }
            }
        }
    }
}

/** The photo slideshow: one picture every few seconds, with its number while the controls show. */
@Composable
internal fun DemoSlideshow(
    playback: DemoPlayback?,
    showsControls: Boolean,
    unit: TvUnit,
    timeSource: TimeSource.WithComparableMarks,
) {
    val slideCount = if (playback == null) 1 else maxOf(1, (playback.duration / DemoPlayback.SLIDE_LENGTH).toInt())
    val now by tvClockMark(timeSource, isRunning = playback?.isPaused == false, intervalMillis = SLOW_FRAME_MILLIS)
    val slide = minOf(playback?.slide(now) ?: 0, slideCount - 1)
    Box(Modifier.fillMaxSize()) {
        Crossfade(slide, Modifier.fillMaxSize(), animationSpec = tween(SLIDE_MILLIS, easing = FastOutSlowInEasing), label = "slide") {
            DemoPhoto(it, unit)
        }
        AnimatedVisibility(
            visible = showsControls && playback != null,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(CONTROLS_MILLIS)) { it } + fadeIn(tween(CONTROLS_MILLIS)),
            exit = slideOutVertically(tween(CONTROLS_MILLIS)) { it } + fadeOut(tween(CONTROLS_MILLIS)),
        ) {
            if (playback != null) {
                SlideCaption(playback.status(now), slide, slideCount, unit)
            }
        }
    }
}

@Composable
private fun SlideCaption(status: PlaybackStatus, slide: Int, slideCount: Int, unit: TvUnit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))))
            .padding(horizontal = unit * 6f, vertical = unit * 4f),
        horizontalArrangement = Arrangement.spacedBy(unit * 2f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(status.icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(unit * 4f))
        TvText(status.text, unit, size = 3.6f, weight = FontWeight.SemiBold)
        Spacer(Modifier.weight(1f).widthIn(min = unit * 2f))
        TvText(
            stringResource(L10n.string.demo_playback_photo, slide + 1, slideCount),
            unit,
            size = 3.6f,
            weight = FontWeight.SemiBold,
        )
    }
}

private val NO_SIGNAL_BACKGROUND = Color(0xFF171717)
private const val CHANGE_MILLIS = 250
private const val CONTROLS_MILLIS = 200
private const val SLIDE_MILLIS = 800
