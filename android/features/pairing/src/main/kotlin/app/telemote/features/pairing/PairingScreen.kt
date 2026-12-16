package app.telemote.features.pairing

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.InlineToast
import app.telemote.designsystem.LocalHaptics
import app.telemote.designsystem.PrimaryButton
import app.telemote.designsystem.SecondaryButton
import app.telemote.designsystem.TelemoteCard
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.ToastStyle
import app.telemote.designsystem.generated.Tokens
import app.telemote.features.pairing.troubleshooting.RokuSettingsGuide
import app.telemote.features.pairing.troubleshooting.TroubleshootingScreen
import app.telemote.features.pairing.troubleshooting.TroubleshootingTestResult
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic
import app.telemote.l10n.R
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay

/**
 * The pairing screen for one TV: it connects, shows the brand's instructions while the TV asks
 * (accept the prompt with the TV remote, or type the code the TV shows), then success, or a failure
 * with its next steps and the troubleshooting center.
 *
 * It fills the window (edge to edge) with its own top app bar: the title and a close button that
 * reads Cancel while an attempt runs and Close otherwise. Back does the same. It starts pairing
 * when it first appears and keeps running through rotation; a paired TV stays connected for the
 * remote. Scope [model] to the pairing destination, so leaving it clears the model, which stops a
 * running attempt (a paired TV stays connected):
 *
 * ```kotlin
 * val model: PairingViewModel = viewModel(factory = PairingViewModel.factory(controller, credentialStore))
 * PairingScreen(
 *     model = model,
 *     troubleshootingTest = { topic -> checks.run(topic, device) },
 *     openSettings = { systemPages.openAppSettings() },
 *     onPaired = { flow.handle(AppEvent.Paired(device)) },
 *     onClose = { flow.handle(AppEvent.PairingCancelled) },
 * )
 * ```
 *
 * @param troubleshootingTest runs "Test again" in the troubleshooting center, for example a fresh
 *   probe of this TV. It outlives a rotation: it must not hold the activity.
 * @param openSettings opens this app's page in the system settings (the local network permission).
 * @param onPaired the TV is connected; called once, shortly after the success state appears.
 * @param onClose the user left with Close, Cancel or Back.
 */
@Composable
fun PairingScreen(
    model: PairingViewModel,
    troubleshootingTest: suspend (TroubleshootingTopic) -> TroubleshootingTestResult,
    openSettings: () -> Unit,
    onPaired: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val center by model.troubleshooting.collectAsStateWithLifecycle()
    val haptics = LocalHaptics.current
    val currentOnPaired by rememberUpdatedState(onPaired)
    val currentOnClose by rememberUpdatedState(onClose)
    val currentCenter by rememberUpdatedState(center)
    val isPaired = state.phase == PairingPhase.Paired

    LaunchedEffect(model) { model.start() }

    // Haptics once per step (never on a countdown tick, never again after a rotation). TalkBack
    // reads each step through the header's live region.
    val stage = PairingStage.of(state)
    var handledStage by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(stage.key) {
        if (stage.key == handledStage) return@LaunchedEffect
        handledStage = stage.key
        stage.haptic?.let(haptics::play)
    }

    // Shows the success state for a moment, then hands over to the remote, once.
    LaunchedEffect(isPaired) {
        if (!isPaired) return@LaunchedEffect
        delay(SUCCESS_PAUSE)
        if (model.takeHandOff()) currentOnPaired()
    }

    // While the troubleshooting center is open it runs its own check on return.
    OnReturnToForeground {
        if (currentCenter == null) model.appDidBecomeActive()
    }

    val close: () -> Unit = {
        if (model.phase == PairingPhase.Paired) {
            // The remote is about to open: open it now.
            if (model.takeHandOff()) currentOnPaired()
        } else {
            model.cancel()
            currentOnClose()
        }
    }
    BackHandler(enabled = center == null, onBack = close)

    AnimatedContent(
        targetState = center,
        transitionSpec = { fadeIn(tween(MOTION_MILLIS)) togetherWith fadeOut(tween(MOTION_MILLIS)) },
        modifier = modifier,
        label = "troubleshooting",
    ) { shown ->
        if (shown != null) {
            TroubleshootingScreen(
                model = shown,
                openSettings = openSettings,
                onDone = { model.closeTroubleshooting() },
                onPairAgain = { model.closeTroubleshooting(pairAgain = true) },
            )
        } else {
            PairingContent(
                model = model,
                state = state,
                onClose = close,
                onAction = { action ->
                    when (action) {
                        PairingAction.TryAgain -> model.retry()
                        PairingAction.PairAgain -> model.pairAgain()
                        PairingAction.Troubleshoot -> model.openTroubleshooting(troubleshootingTest)
                        PairingAction.Close -> close()
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PairingContent(
    model: PairingViewModel,
    state: PairingState,
    onClose: () -> Unit,
    onAction: (PairingAction) -> Unit,
) {
    val colors = TelemoteTheme.colors
    val haptics = LocalHaptics.current
    val phase = state.phase
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.pairing_navigation_title)) },
                navigationIcon = {
                    // Hidden while the remote opens.
                    if (phase != PairingPhase.Paired) {
                        IconButton(
                            onClick = {
                                haptics.play(HapticPattern.KeyPress)
                                onClose()
                            },
                            modifier = Modifier.testTag("pairing.close"),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(
                                    if (phase.isInProgress) R.string.pairing_action_cancel else R.string.pairing_action_close,
                                ),
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            val failure = (phase as? PairingPhase.Failed)?.failure
            val actions = when {
                failure != null -> failure.actions
                phase == PairingPhase.Cancelled -> listOf(PairingAction.TryAgain, PairingAction.Close)
                else -> emptyList()
            }
            PairingActionBar(actions, retestsOnForeground = failure?.retestsOnForeground == true, onAction = onAction)
        },
        containerColor = colors.background,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(Tokens.Spacing.xl.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier.widthIn(max = MAX_CONTENT_WIDTH).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xl.dp),
            ) {
                PairingIllustration(PairingScene.of(state))
                PhaseContent(model, state)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PhaseContent(model: PairingViewModel, state: PairingState) {
    val phase = state.phase
    val brand = model.brand
    val name = model.device.displayName
    val title = when (phase) {
        PairingPhase.Idle, PairingPhase.Connecting -> stringResource(R.string.pairing_connecting_title, name)
        is PairingPhase.AwaitingAcceptance -> stringResource(brand.acceptTitle)
        is PairingPhase.EnteringCode, PairingPhase.CheckingCode -> stringResource(R.string.pairing_code_title)
        PairingPhase.Paired -> stringResource(R.string.pairing_success_title)
        is PairingPhase.Failed -> stringResource(phase.failure.title(brand))
        PairingPhase.Cancelled -> stringResource(R.string.pairing_cancelled_title)
    }
    val message = when (phase) {
        PairingPhase.Idle, PairingPhase.Connecting -> stringResource(R.string.pairing_connecting_body)
        is PairingPhase.AwaitingAcceptance -> stringResource(brand.acceptBody)
        is PairingPhase.EnteringCode, PairingPhase.CheckingCode -> stringResource(R.string.pairing_code_body)
        PairingPhase.Paired -> stringResource(R.string.pairing_success_body, name)
        is PairingPhase.Failed -> stringResource(phase.failure.message(brand))
        PairingPhase.Cancelled -> stringResource(R.string.pairing_cancelled_body)
    }
    PairingHeader(title, message)
    when (phase) {
        PairingPhase.Idle, PairingPhase.Connecting -> LoadingIndicator(color = TelemoteTheme.colors.accent)
        is PairingPhase.AwaitingAcceptance -> PairingCountdown(phase.countdown)
        is PairingPhase.EnteringCode, PairingPhase.CheckingCode -> {
            if (phase is PairingPhase.EnteringCode && phase.request.followsWrongCode) {
                // The step's haptic plays once (PairingStage); the toast reads itself to TalkBack.
                InlineToast(
                    style = ToastStyle.Warning,
                    message = stringResource(R.string.pairing_code_wrong),
                    playsHaptic = false,
                    modifier = Modifier.fillMaxWidth().testTag("pairing.code.wrong"),
                )
            }
            PairingCodeArea(model, state.codeEntry, isChecking = phase == PairingPhase.CheckingCode)
        }
        is PairingPhase.Failed -> if (phase.failure.reason == PairingFailure.Reason.LimitedMode) {
            TelemoteCard { RokuSettingsGuide() }
        }
        PairingPhase.Paired, PairingPhase.Cancelled -> Unit
    }
}

/** The next steps after a failure or a cancellation, pinned above the navigation bar. */
@Composable
private fun PairingActionBar(actions: List<PairingAction>, retestsOnForeground: Boolean, onAction: (PairingAction) -> Unit) {
    if (actions.isEmpty()) return
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(TelemoteTheme.colors.background)
            .navigationBarsPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = MAX_CONTENT_WIDTH)
                .fillMaxWidth()
                .padding(
                    start = Tokens.Spacing.xl.dp,
                    end = Tokens.Spacing.xl.dp,
                    top = Tokens.Spacing.md.dp,
                    bottom = Tokens.Spacing.sm.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
        ) {
            actions.forEachIndexed { index, action ->
                val title = stringResource(action.title(retestsOnForeground))
                val tag = Modifier.testTag("pairing.action.${action.identifier}")
                if (index == 0) {
                    PrimaryButton(text = title, onClick = { onAction(action) }, modifier = tag)
                } else {
                    SecondaryButton(text = title, onClick = { onAction(action) }, modifier = tag)
                }
            }
        }
    }
}

/**
 * The step the screen shows, without the countdown, so a tick is not a new step. [key] changes with
 * every attempt, so the same failure twice plays its haptic twice.
 */
private class PairingStage(val key: String, val haptic: HapticPattern?) {
    companion object {
        fun of(state: PairingState): PairingStage {
            val attempt = state.attemptCount
            return when (val phase = state.phase) {
                PairingPhase.Idle -> PairingStage("idle", null)
                PairingPhase.Connecting -> PairingStage("connecting:$attempt", null)
                is PairingPhase.AwaitingAcceptance -> PairingStage("accepting:$attempt", null)
                is PairingPhase.EnteringCode -> PairingStage(
                    "code:$attempt:${phase.request.attempt}",
                    // The wrong-code toast tells what happened.
                    if (phase.request.followsWrongCode) HapticPattern.Warning else null,
                )
                PairingPhase.CheckingCode -> PairingStage("checking:$attempt", null)
                PairingPhase.Paired -> PairingStage("paired:$attempt", HapticPattern.Success)
                is PairingPhase.Failed -> PairingStage(
                    "failed:$attempt:${phase.failure.reason}",
                    if (phase.failure.reason == PairingFailure.Reason.LimitedMode) HapticPattern.Warning else HapticPattern.Error,
                )
                PairingPhase.Cancelled -> PairingStage("cancelled:$attempt", null)
            }
        }
    }
}

/** How long the success state stays before the remote opens. */
private val SUCCESS_PAUSE = 900.milliseconds

/** The content column's width on tablets and in landscape. */
private val MAX_CONTENT_WIDTH = 560.dp

private val MOTION_MILLIS = (Tokens.Motion.normal * 1000).toInt()
