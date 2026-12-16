package app.telemote.features.pairing

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import app.telemote.designsystem.PhysicalDirection
import app.telemote.designsystem.TelemoteColors
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.isAccessibilityFontScale

/** What the drawn TV's screen shows at each pairing step. */
internal sealed interface PairingScene {
    /** Waves while the phone reaches the TV. */
    data object Connecting : PairingScene

    /** A dialog with its accept button highlighted, and the TV remote. */
    data object Prompt : PairingScene

    /** A code of [length] characters on the screen. */
    data class Code(val length: Int) : PairingScene

    data object Success : PairingScene

    data object Problem : PairingScene

    /** A settings gear and the TV remote: the fix is a setting on the TV (Roku Limited mode). */
    data object Settings : PairingScene

    /** A screen that is off. */
    data object Stopped : PairingScene

    /** The TV remote beside the stand: the user answers on the TV with it. */
    val showsRemote: Boolean get() = this == Prompt || this == Settings

    companion object {
        fun of(state: PairingState): PairingScene =
            when (val phase = state.phase) {
                PairingPhase.Idle, PairingPhase.Connecting -> Connecting
                is PairingPhase.AwaitingAcceptance -> Prompt
                is PairingPhase.EnteringCode -> Code(phase.request.format.length)
                PairingPhase.CheckingCode -> Code(state.codeEntry?.format?.length ?: 0)
                PairingPhase.Paired -> Success
                is PairingPhase.Failed ->
                    if (phase.failure.reason == PairingFailure.Reason.LimitedMode) Settings else Problem
                PairingPhase.Cancelled -> Stopped
            }
    }
}

/**
 * A drawn TV whose screen shows what happens at each pairing step, from shapes and Material icons
 * only, with no brand marks. Decorative: TalkBack skips it, the step's text says the same.
 */
@Composable
internal fun PairingIllustration(scene: PairingScene, modifier: Modifier = Modifier) {
    val width = if (isAccessibilityFontScale) ACCESSIBILITY_WIDTH else WIDTH
    val reduceMotion = rememberReduceMotion()
    Box(modifier = modifier.padding(top = Tokens.Spacing.sm.dp).clearAndSetSemantics {}) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            TvScreen(scene, width, reduceMotion)
            TvStand(width)
        }
        if (scene.showsRemote) {
            Icon(
                imageVector = Icons.Rounded.SettingsRemote,
                contentDescription = null,
                tint = TelemoteTheme.colors.accent,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(30.dp)
                    .rotate(-14f)
                    .alpha(pulse(reduceMotion)),
            )
        }
    }
}

/**
 * The bezel and the screen. A TV screen is dark in any appearance, so the screen uses the bright
 * dark-theme colors.
 */
@Composable
private fun TvScreen(scene: PairingScene, width: Dp, reduceMotion: Boolean) {
    val colors = TelemoteTheme.colors
    val screen = remember { TelemoteColors.of(isDark = true) }
    val bezel = RoundedCornerShape(12.dp)
    val panel = RoundedCornerShape(7.dp)
    val fill = if (scene == PairingScene.Stopped) {
        Brush.linearGradient(listOf(screen.tvScreenOff, screen.tvScreenOff))
    } else {
        Brush.linearGradient(listOf(screen.brandIndigo, screen.brandMidnight))
    }
    Box(
        modifier = Modifier
            .size(width, width * 9f / 16f)
            .shadow(16.dp, bezel, clip = false, ambientColor = colors.shadow, spotColor = colors.shadow)
            .background(colors.tvBezel, bezel)
            .padding(6.dp)
            .clip(panel)
            .background(fill)
            .padding(Tokens.Spacing.md.dp),
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(
            targetState = scene,
            animationSpec = tween(if (reduceMotion) 0 else (Tokens.Motion.normal * 1000).toInt()),
            label = "screen",
        ) { shown ->
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ScreenContent(shown, screen, reduceMotion)
            }
        }
    }
}

@Composable
private fun TvStand(width: Dp) {
    val bezel = TelemoteTheme.colors.tvBezel
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(modifier = Modifier.size(width * 0.06f, width * 0.07f).background(bezel))
        Box(modifier = Modifier.size(width * 0.36f, max(4.dp, width * 0.025f)).background(bezel, CircleShape))
    }
}

@Composable
private fun ScreenContent(scene: PairingScene, screen: TelemoteColors, reduceMotion: Boolean) {
    when (scene) {
        PairingScene.Connecting -> ScreenSymbol(
            Icons.Rounded.Wifi,
            screen.brandTeal,
            size = 34.dp,
            modifier = Modifier.alpha(pulse(reduceMotion)),
        )
        PairingScene.Prompt -> PromptDialog(screen)
        is PairingScene.Code -> CodeOnScreen(scene.length, screen)
        PairingScene.Success -> ScreenSymbol(Icons.Rounded.CheckCircle, screen.success)
        PairingScene.Problem -> ScreenSymbol(Icons.Rounded.Warning, screen.warning)
        PairingScene.Settings -> ScreenSymbol(Icons.Rounded.Settings, screen.textPrimary)
        PairingScene.Stopped -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Box(modifier = Modifier.size(5.dp).background(screen.tvStandbyLight, CircleShape))
        }
    }
}

@Composable
private fun ScreenSymbol(icon: ImageVector, tint: Color, modifier: Modifier = Modifier, size: Dp = 36.dp) {
    Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = modifier.size(size))
}

/** A TV dialog: a title, a line of text, the highlighted button to accept and another button. */
@Composable
private fun PromptDialog(screen: TelemoteColors) {
    val text = screen.textPrimary
    Column(
        modifier = Modifier
            .background(text.copy(alpha = 0.1f), RoundedCornerShape(8.dp))
            .padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(modifier = Modifier.size(64.dp, 6.dp).background(text.copy(alpha = 0.9f), CircleShape))
        Box(modifier = Modifier.size(92.dp, 4.dp).background(text.copy(alpha = 0.4f), CircleShape))
        Row(modifier = Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .border(1.5.dp, text, CircleShape)
                    .padding(3.dp)
                    .size(40.dp, 14.dp)
                    .background(screen.brandTeal, CircleShape),
            )
            Box(
                modifier = Modifier
                    .padding(3.dp)
                    .size(40.dp, 14.dp)
                    .background(text.copy(alpha = 0.25f), CircleShape),
            )
        }
    }
}

/** The code's boxes, left to right as the TV shows them. */
@Composable
private fun CodeOnScreen(length: Int, screen: TelemoteColors) {
    PhysicalDirection {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(length) {
                Box(
                    modifier = Modifier
                        .size(13.dp, 18.dp)
                        .background(screen.textPrimary.copy(alpha = 0.92f), RoundedCornerShape(3.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(modifier = Modifier.size(4.dp).background(screen.brandIndigo, CircleShape))
                }
            }
        }
    }
}

/** A slow fade in and out for the symbols that wait on the TV, still when animations are off. */
@Composable
private fun pulse(reduceMotion: Boolean): Float {
    if (reduceMotion) return 1f
    val transition = rememberInfiniteTransition(label = "pulse")
    val alpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(PULSE_MILLIS), RepeatMode.Reverse),
        label = "pulseAlpha",
    )
    return alpha
}

private val WIDTH = 232.dp
private val ACCESSIBILITY_WIDTH = 168.dp
private const val PULSE_MILLIS = 900
