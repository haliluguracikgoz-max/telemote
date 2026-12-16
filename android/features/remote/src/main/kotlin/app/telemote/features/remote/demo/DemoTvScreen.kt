// Ported from ios/App/Features/DemoTV/DemoTVScreen.swift.
package app.telemote.features.remote.demo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.telemote.designsystem.PhysicalDirection
import app.telemote.designsystem.TelemoteTheme
import app.telemote.protocols.demotv.DemoApp
import app.telemote.protocols.demotv.DemoInput
import app.telemote.protocols.demotv.DemoScreen
import app.telemote.protocols.demotv.DemoTvController
import app.telemote.protocols.demotv.DemoTvState
import kotlinx.coroutines.delay
import app.telemote.l10n.R as L10n

/**
 * The Demo TV in its bezel: it shows, live, what the virtual TV shows as the remote drives it (home
 * screen, channels, apps, playback, quick settings and on-screen displays). Pass the same controller
 * the session uses (`DemoTvStation.shared.controller(device)`).
 *
 * The picture keeps its physical layout in every language, so the remote's left and right arrows move
 * the focus left and right on the screen. TalkBack reads it as one element that says what is on
 * screen, then the volume (its state). Tests find it by the tag `demo.screen`; they read the TV's
 * state from the controller itself (`DemoTvController.screen`), so the screen needs no hidden texts
 * for them.
 */
@Composable
internal fun DemoTvScreen(controller: DemoTvController, modifier: Modifier = Modifier) {
    val tv by controller.screen.collectAsStateWithLifecycle()
    var isLightDimmed by remember { mutableStateOf(false) }
    // The red light of a TV in standby flickers when a command arrives, as on a real TV.
    LaunchedEffect(tv.receivedCommands) {
        if (!tv.isOn) {
            isLightDimmed = true
            try {
                delay(STANDBY_FLICKER_MILLIS)
            } finally {
                isLightDimmed = false
            }
        }
    }
    val description = screenDescription(tv)
    val volume = volumeDescription(tv)
    val colors = TelemoteTheme.colors
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        PhysicalDirection {
            BoxWithConstraints(
                Modifier
                    .aspectRatio(TV_ASPECT_RATIO)
                    .testTag("demo.screen")
                    .clearAndSetSemantics {
                        contentDescription = description
                        if (volume != null) stateDescription = volume
                    },
            ) {
                val bezel = max(MINIMUM_BEZEL, maxWidth * BEZEL_FRACTION)
                val unit = TvUnit(max(1.dp, maxHeight - bezel * 2) / UNITS_PER_HEIGHT, LocalDensity.current)
                val outline = RoundedCornerShape(bezel * 1.6f)
                Box(
                    Modifier
                        .fillMaxSize()
                        .shadow(SHADOW_ELEVATION, outline, ambientColor = colors.shadow, spotColor = colors.shadow)
                        .background(colors.tvBezel, outline),
                )
                DemoTvPicture(
                    tv,
                    unit,
                    controller.timeSource,
                    Modifier
                        .padding(bezel)
                        .clip(RoundedCornerShape(bezel * 0.5f)),
                )
                val lightAlpha = when {
                    tv.isOn -> 0f
                    isLightDimmed -> DIMMED_LIGHT_ALPHA
                    else -> 1f
                }
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = bezel * 0.28f)
                        .size(bezel * 0.45f)
                        .graphicsLayer { alpha = lightAlpha }
                        .background(colors.tvStandbyLight, CircleShape),
                )
            }
        }
    }
}

/** What TalkBack says about the screen. */
@Composable
private fun screenDescription(tv: DemoTvState): String {
    if (!tv.isOn) return stringResource(L10n.string.demo_screen_off)
    if (tv.isPictureOff) return stringResource(L10n.string.demo_screen_picture_off)
    return when (val screen = tv.screen) {
        DemoScreen.Home -> stringResource(L10n.string.demo_screen_home)
        is DemoScreen.Input -> if (screen.input == DemoInput.Tv) {
            channelDescription(tv)
        } else {
            stringResource(L10n.string.demo_screen_no_signal, tv.names.name(screen.input))
        }
        is DemoScreen.App -> if (screen.app == DemoApp.LiveTv) channelDescription(tv) else tv.names.name(screen.app)
    }
}

@Composable
private fun channelDescription(tv: DemoTvState): String =
    stringResource(L10n.string.demo_screen_channel, tv.channel.number, tv.names.name(tv.channel.genre))

/** The volume, read after what is on screen; nothing while the TV is off. */
@Composable
private fun volumeDescription(tv: DemoTvState): String? = when {
    !tv.isOn -> null
    tv.isMuted -> stringResource(L10n.string.demo_hud_muted)
    else -> stringResource(L10n.string.demo_hud_volume, tv.volume)
}

private const val TV_ASPECT_RATIO = 16f / 9f
private val MINIMUM_BEZEL = 4.dp
private const val BEZEL_FRACTION = 0.022f
private const val UNITS_PER_HEIGHT = 100f
private val SHADOW_ELEVATION = 12.dp
private const val STANDBY_FLICKER_MILLIS = 140L
private const val DIMMED_LIGHT_ALPHA = 0.2f
