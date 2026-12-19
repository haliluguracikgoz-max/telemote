// Ported from ios/App/Features/Remote/RemoteScreen.swift.
package app.telemote.features.remote

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.telemote.designsystem.DPadGeometry
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.InlineToast
import app.telemote.designsystem.LabeledAction
import app.telemote.designsystem.LocalHaptics
import app.telemote.designsystem.LocalRemotePressDelay
import app.telemote.designsystem.SCROLLING_PRESS_DELAY_MILLIS
import app.telemote.designsystem.TelemoteSizes
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.ToastStyle
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.isAccessibilityFontScale
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import app.telemote.l10n.R as L10n

/**
 * The remote for one TV: the connection chip, the Source key and the power key, then the controls the
 * TV supports (D-pad, Back, Home and Menu, volume and channel rockers, number pad, media transport),
 * arranged for portrait and landscape phones and for tablets. While the controls cannot be used, a
 * panel says why and offers the next step. A failed press shows an inline toast with the error haptic.
 * On a TV that lists its inputs, the Source key opens them in a bottom sheet (#27).
 *
 * Create the view model once per TV, not in a composition, and keep it current from the session:
 *
 * ```kotlin
 * LaunchedEffect(remote) { remote.followSession(sessions.state) }
 * RemoteScreen(remote, Modifier.padding(innerPadding))
 * ```
 *
 * Pass a [companion] (the Demo TV screen) to show it above the remote in portrait and beside it in
 * landscape. The layout fits whatever space it gets; the caller keeps it clear of the system bars and
 * the app bar (the app's Scaffold padding), which only make the keys smaller.
 */
@Composable
fun RemoteScreen(
    viewModel: RemoteViewModel,
    modifier: Modifier = Modifier,
    companion: (@Composable () -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    RemoteEffects(viewModel)
    Box(modifier.fillMaxSize().background(TelemoteTheme.colors.background)) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .padding(horizontal = Tokens.Spacing.lg.dp, vertical = Tokens.Spacing.md.dp),
        ) {
            val width = maxWidth
            val height = maxHeight
            val layout = rememberRemoteLayout(width, height, state.controls, hasCompanion = companion != null)
            val spacing = layout.spacing.dp
            when (layout.companion) {
                RemoteLayout.CompanionPlacement.Hidden -> RemoteBody(viewModel, state, layout)
                RemoteLayout.CompanionPlacement.Above -> Column(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(spacing),
                ) {
                    Box(Modifier.fillMaxWidth().height(max(0.dp, height * layout.companionFraction.toFloat() - spacing))) {
                        companion?.invoke()
                    }
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        RemoteBody(viewModel, state, layout)
                    }
                }
                RemoteLayout.CompanionPlacement.Leading -> Row(
                    Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(spacing),
                ) {
                    Box(Modifier.fillMaxHeight().width(max(0.dp, width * layout.companionFraction.toFloat() - spacing))) {
                        companion?.invoke()
                    }
                    Box(Modifier.fillMaxHeight().weight(1f)) {
                        RemoteBody(viewModel, state, layout)
                    }
                }
            }
        }
        RemoteToastOverlay(viewModel, state.visibleToast, Modifier.align(Alignment.BottomCenter))
    }
    RemoteSourceSheet(viewModel, state)
}

/** The design tokens the layout scales from, with Android's 48 dp touch target. */
internal val REMOTE_METRICS = RemoteMetrics(
    keySize = Tokens.Size.remoteButton,
    dpadDiameter = Tokens.Size.dpadDiameter,
    spacing = Tokens.Spacing.xl,
    minimumKeySize = TelemoteSizes.minTouchTargetValue,
    minimumDPadDiameter = DPadGeometry.MINIMUM_DIAMETER,
)

/** A tablet-sized window, as iOS's regular size classes: 600 dp wide and 480 dp tall. */
private const val REGULAR_WIDTH_DP = 600f
private const val REGULAR_HEIGHT_DP = 480f

@Composable
private fun rememberRemoteLayout(width: Dp, height: Dp, controls: RemoteControls, hasCompanion: Boolean): RemoteLayout {
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val isAccessibilityTextSize = isAccessibilityFontScale
    val input = with(density) {
        RemoteLayoutInput(
            width = width.value.toDouble(),
            height = height.value.toDouble(),
            isRegularWidth = window.width.toDp().value >= REGULAR_WIDTH_DP,
            isRegularHeight = window.height.toDp().value >= REGULAR_HEIGHT_DP,
            isAccessibilityTextSize = isAccessibilityTextSize,
            hasCompanion = hasCompanion,
        )
    }
    return remember(input, controls) { RemoteLayout(input, controls, REMOTE_METRICS) }
}

/**
 * The header and the controls (or the panel in their place). Only the largest font sizes and very
 * small windows scroll: keys in a scroll container wait a moment before they show a press, so a
 * scroll that starts on a key does not press it. Elsewhere a panel taller than its room scrolls by
 * itself, under the header.
 */
@Composable
private fun RemoteBody(viewModel: RemoteViewModel, state: RemoteScreenState, layout: RemoteLayout) {
    val spacing = layout.spacing.dp
    val padRequester = remember { BringIntoViewRequester() }
    if (layout.scrolls) {
        BringPadIntoView(state.isNumberPadShown, padRequester)
        CompositionLocalProvider(LocalRemotePressDelay provides SCROLLING_PRESS_DELAY_MILLIS) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = Tokens.Spacing.xxxl.dp),
                verticalArrangement = Arrangement.spacedBy(spacing),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                RemoteHeader(viewModel, state, layout.keySize.dp)
                RemoteContent(viewModel, state, layout, padRequester, Modifier.fillMaxWidth())
            }
        }
    } else {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(spacing)) {
            RemoteHeader(viewModel, state, layout.keySize.dp)
            RemoteContent(viewModel, state, layout, padRequester, Modifier.fillMaxWidth().weight(1f))
        }
    }
}

/**
 * The number pad key sits below the D-pad, so the pad that takes the D-pad's place (or the D-pad
 * again) would open out of view in a scrolling remote: bring it into view.
 */
@Composable
private fun BringPadIntoView(isNumberPadShown: Boolean, requester: BringIntoViewRequester) {
    val shown = remember { booleanArrayOf(isNumberPadShown) }
    LaunchedEffect(isNumberPadShown) {
        if (shown[0] != isNumberPadShown) {
            shown[0] = isNumberPadShown
            requester.bringIntoView()
        }
    }
}

/** The controls, or the panel that says why they cannot be used, crossfading. */
@Composable
private fun RemoteContent(
    viewModel: RemoteViewModel,
    state: RemoteScreenState,
    layout: RemoteLayout,
    padRequester: BringIntoViewRequester,
    modifier: Modifier,
) {
    LayerlessCrossfade(
        targetState = state.panel,
        modifier = modifier,
        durationMillis = motionMillis(Tokens.Motion.normal),
        label = "remote.panel",
    ) { panel ->
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (panel != null) {
                RemotePanelView(viewModel, state, panel, scrolls = !layout.scrolls)
            } else {
                RemoteControlsView(viewModel, state, layout, padRequester)
            }
        }
    }
}

/**
 * A crossfade that fades each state draw by draw ([CompositingStrategy.ModulateAlpha]) instead of in a
 * layer of the state's own size, as Compose's `Crossfade` does: a layer cuts whatever reaches beyond
 * it while it fades, such as the number pad in the D-pad's place, which reaches above and below the
 * controls on small phones.
 */
@Composable
private fun <T> LayerlessCrossfade(
    targetState: T,
    modifier: Modifier,
    durationMillis: Int,
    label: String,
    content: @Composable (T) -> Unit,
) {
    val transition = updateTransition(targetState, label = label)
    val shown = remember { mutableStateListOf(transition.currentState) }
    if (transition.currentState == transition.targetState) {
        if (shown.size != 1 || shown[0] != transition.targetState) {
            shown.clear()
            shown.add(transition.targetState)
        }
    } else if (transition.targetState !in shown) {
        shown.add(transition.targetState)
    }
    Box(modifier) {
        for (item in shown) {
            key(item) {
                val alpha by transition.animateFloat(
                    transitionSpec = { tween(durationMillis) },
                    label = "$label.alpha",
                ) { target -> if (target == item) 1f else 0f }
                Box(
                    Modifier.graphicsLayer {
                        this.alpha = alpha
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                    },
                ) {
                    content(item)
                }
            }
        }
    }
}

/** The error toast at the bottom: an error haptic already played through the failure count. */
@Composable
private fun RemoteToastOverlay(viewModel: RemoteViewModel, toast: RemoteToast?, modifier: Modifier) {
    val duration = motionMillis(Tokens.Motion.normal)
    AnimatedContent(
        targetState = toast,
        modifier = modifier,
        transitionSpec = {
            (slideInVertically(tween(duration)) { it } + fadeIn(tween(duration))) togetherWith
                (slideOutVertically(tween(duration)) { it } + fadeOut(tween(duration)))
        },
        contentAlignment = Alignment.BottomCenter,
        contentKey = { it?.id },
        label = "remote.toast",
    ) { shown ->
        if (shown != null) {
            InlineToast(
                style = ToastStyle.Error,
                message = stringResource(shown.message.text),
                modifier = Modifier
                    .widthIn(max = TOAST_MAX_WIDTH)
                    .padding(horizontal = Tokens.Spacing.lg.dp)
                    .padding(bottom = Tokens.Spacing.lg.dp),
                action = shown.action?.let { action ->
                    LabeledAction(stringResource(action.title)) { viewModel.performToastAction() }
                },
                dismiss = LabeledAction(stringResource(L10n.string.remote_toast_dismiss)) { viewModel.dismissToast() },
                playsHaptic = false,
            )
        }
    }
}

private val TOAST_MAX_WIDTH = 560.dp

/** A motion token (seconds) in milliseconds. */
internal fun motionMillis(seconds: Double): Int = (seconds * 1000).toInt()

/**
 * The haptics of failures and long presses, the release of held keys when the screen goes away or
 * the app leaves the foreground, and toasts that stay while TalkBack runs.
 */
@Composable
private fun RemoteEffects(viewModel: RemoteViewModel) {
    val haptics = LocalHaptics.current
    LaunchedEffect(viewModel, haptics) {
        viewModel.state.map { it.failureCount }.distinctUntilChanged().drop(1).collect {
            haptics.play(HapticPattern.Error)
        }
    }
    LaunchedEffect(viewModel, haptics) {
        viewModel.state.map { it.longPressCount }.distinctUntilChanged().drop(1).collect {
            haptics.play(HapticPattern.FirmPress)
        }
    }
    DisposableEffect(viewModel) {
        onDispose { viewModel.releaseAll() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        viewModel.releaseAll()
    }
    val context = LocalContext.current
    DisposableEffect(context, viewModel) {
        val manager = context.getSystemService(AccessibilityManager::class.java)
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled ->
            viewModel.setKeepsToastsVisible(enabled)
        }
        viewModel.setKeepsToastsVisible(manager?.isTouchExplorationEnabled == true)
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
}
