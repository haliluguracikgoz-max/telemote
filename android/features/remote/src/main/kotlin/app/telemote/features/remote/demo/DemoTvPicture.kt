// Ported from ios/App/Features/DemoTV/DemoTVPicture.swift.
package app.telemote.features.remote.demo

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import app.telemote.designsystem.TelemoteTheme
import app.telemote.protocols.demotv.DemoApp
import app.telemote.protocols.demotv.DemoHud
import app.telemote.protocols.demotv.DemoInput
import app.telemote.protocols.demotv.DemoPictureMode
import app.telemote.protocols.demotv.DemoScreen
import app.telemote.protocols.demotv.DemoTvState
import kotlin.time.TimeSource

/**
 * What the virtual TV's screen shows for its state: the picture, tinted by the picture mode, and the
 * on-screen displays on top. [unit] is a hundredth of the screen's height: everything on the TV
 * scales with it, like a real TV's interface. [timeSource] is the Demo TV's clock, which anchors
 * playback positions.
 */
@Composable
internal fun DemoTvPicture(tv: DemoTvState, unit: TvUnit, timeSource: TimeSource.WithComparableMarks, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().background(TelemoteTheme.colors.tvScreenOff)) {
        // A picture that goes away keeps what it showed while it fades.
        AnimatedContent(
            targetState = tv,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { fadeIn(tween(POWER_MILLIS)) togetherWith fadeOut(tween(POWER_MILLIS)) },
            contentKey = { it.showsPicture },
            label = "power",
        ) { shown ->
            if (shown.showsPicture) {
                Box(Modifier.fillMaxSize()) {
                    Picture(shown, unit, timeSource, Modifier.pictureMode(shown.pictureMode))
                    Displays(shown, unit)
                }
            }
        }
    }
}

private val DemoTvState.showsPicture: Boolean get() = isOn && !isPictureOff

@Composable
private fun Picture(tv: DemoTvState, unit: TvUnit, timeSource: TimeSource.WithComparableMarks, modifier: Modifier) {
    AnimatedContent(
        targetState = tv,
        modifier = modifier.fillMaxSize(),
        transitionSpec = { fadeIn(tween(SCREEN_MILLIS)) togetherWith fadeOut(tween(SCREEN_MILLIS)) },
        contentKey = { it.screen },
        label = "screen",
    ) { shown ->
        when (val screen = shown.screen) {
            DemoScreen.Home -> DemoTvHome(shown, unit)
            is DemoScreen.Input -> if (screen.input == DemoInput.Tv) {
                DemoLiveChannel(shown.channel, unit)
            } else {
                DemoNoSignal(shown.names.name(screen.input), unit)
            }
            is DemoScreen.App -> AppPicture(screen.app, shown, unit, timeSource)
        }
    }
}

@Composable
private fun AppPicture(app: DemoApp, tv: DemoTvState, unit: TvUnit, timeSource: TimeSource.WithComparableMarks) {
    val showsControls = tv.hud?.kind == DemoHud.Kind.Playback || tv.playback?.isPaused == true
    when (app.content) {
        DemoApp.Content.LiveTv -> DemoLiveChannel(tv.channel, unit)
        DemoApp.Content.Video -> DemoVideoPlayer(app, tv.playback, showsControls, unit, timeSource)
        DemoApp.Content.Music -> DemoMusicPlayer(app, tv.playback, unit, timeSource)
        DemoApp.Content.Slideshow -> DemoSlideshow(tv.playback, showsControls, unit, timeSource)
        DemoApp.Content.Search -> DemoSearchScreen(tv, unit)
    }
}

/** The volume, channel and input displays, the quick settings panel and typed channel digits. */
@Composable
private fun Displays(tv: DemoTvState, unit: TvUnit) {
    AnimatedContent(
        targetState = tv,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = { fadeIn(tween(DISPLAY_MILLIS)) togetherWith fadeOut(tween(DISPLAY_MILLIS)) },
        contentKey = { it.hud?.kind },
        label = "hud",
    ) { shown ->
        val kind = shown.hud?.kind
        if (kind != null) {
            DemoHudView(kind, shown, unit)
        }
    }
    AnimatedContent(
        targetState = tv,
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.CenterEnd,
        transitionSpec = {
            (slideInHorizontally(tween(DISPLAY_MILLIS)) { it } + fadeIn(tween(DISPLAY_MILLIS))) togetherWith
                (slideOutHorizontally(tween(DISPLAY_MILLIS)) { it } + fadeOut(tween(DISPLAY_MILLIS)))
        },
        contentKey = { it.menu != null },
        label = "menu",
    ) { shown ->
        val menu = shown.menu
        if (menu != null) {
            DemoMenuPanel(menu, shown, unit)
        }
    }
    AnimatedContent(
        targetState = tv,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = { fadeIn(tween(DISPLAY_MILLIS)) togetherWith fadeOut(tween(DISPLAY_MILLIS)) },
        contentKey = { it.enteredDigits.isNotEmpty() },
        label = "digits",
    ) { shown ->
        if (shown.enteredDigits.isNotEmpty()) {
            DemoTypedDigits(shown.enteredDigits, unit)
        }
    }
}

/**
 * The picture mode's look: vivid is more saturated, cinema a little less with a warm tint. The
 * colors are filtered through an offscreen layer, which works on every supported Android version.
 */
private fun Modifier.pictureMode(mode: DemoPictureMode): Modifier {
    val look = mode.look ?: return this
    return drawWithCache {
        val paint = Paint().apply { colorFilter = ColorFilter.colorMatrix(look.matrix) }
        val bounds = Rect(0f, 0f, size.width, size.height)
        onDrawWithContent {
            drawIntoCanvas { canvas ->
                canvas.saveLayer(bounds, paint)
                drawContent()
                canvas.restore()
            }
            look.tint?.let { drawRect(it) }
        }
    }
}

private class PictureLook(saturation: Float, contrast: Float, val tint: Color?) {
    /** Saturation (with Rec. 709 luminance weights), then contrast around middle gray. */
    val matrix: ColorMatrix = run {
        val gray = 1f - saturation
        val red = LUMINANCE_RED * gray
        val green = LUMINANCE_GREEN * gray
        val blue = LUMINANCE_BLUE * gray
        val offset = HALF_CHANNEL * (1f - contrast)
        ColorMatrix(
            floatArrayOf(
                contrast * (red + saturation), contrast * green, contrast * blue, 0f, offset,
                contrast * red, contrast * (green + saturation), contrast * blue, 0f, offset,
                contrast * red, contrast * green, contrast * (blue + saturation), 0f, offset,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }
}

private val VIVID = PictureLook(saturation = 1.35f, contrast = 1.12f, tint = null)
private val CINEMA = PictureLook(saturation = 0.85f, contrast = 0.95f, tint = Color(0xFFFF9F0A).copy(alpha = 0.1f))

private val DemoPictureMode.look: PictureLook?
    get() = when (this) {
        DemoPictureMode.Standard -> null
        DemoPictureMode.Vivid -> VIVID
        DemoPictureMode.Cinema -> CINEMA
    }

private const val LUMINANCE_RED = 0.2126f
private const val LUMINANCE_GREEN = 0.7152f
private const val LUMINANCE_BLUE = 0.0722f
private const val HALF_CHANNEL = 127.5f

private const val POWER_MILLIS = 300
private const val SCREEN_MILLIS = 250
private const val DISPLAY_MILLIS = 200
