package app.telemote.features.onboarding.discovery

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.OndemandVideo
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.VpnKeyOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.telemote.core.TVDevice
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.PrimaryButton
import app.telemote.designsystem.SecondaryButton
import app.telemote.designsystem.TelemoteCard
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.features.onboarding.AppSettings
import app.telemote.features.onboarding.OnboardingLink
import app.telemote.features.onboarding.OnboardingPoint
import app.telemote.features.onboarding.OnboardingScaffold
import app.telemote.features.onboarding.OnboardingSymbol
import app.telemote.features.onboarding.OnboardingTitle
import app.telemote.features.onboarding.rememberLocalNetworkPermissionRequest
import app.telemote.l10n.R

/**
 * The live discovery list (spec §5, §8.1): TVs appear as they are found; when nothing turns up
 * within a few seconds, manual IP entry and help move up while the search goes on, for up to 5
 * minutes; local network access that is off shows the recovery screen. The scan runs while the
 * screen is shown and the app is in the foreground; a configuration change does not interrupt it.
 *
 * The screen shows its own title. In the add-a-TV flow, put it under a top app bar with a close
 * button and no title.
 *
 * @param openSettings opens the app's page in the Settings app; null opens the system's App info page.
 */
@Composable
fun DiscoveryListScreen(
    viewModel: DiscoveryListViewModel,
    onSelectTV: (TVDevice) -> Unit,
    onNeedHelp: (DiscoveryHelpRequest) -> Unit,
    onTryDemo: () -> Unit,
    modifier: Modifier = Modifier,
    openSettings: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    ScanWhileShown(viewModel)
    Routes(viewModel, onSelectTV, onNeedHelp, onTryDemo)
    val context = LocalContext.current
    val checkAgain = rememberLocalNetworkPermissionRequest(onFinished = viewModel::checkAgainTapped)

    Crossfade(
        targetState = state.phase == DiscoveryPhase.PermissionDenied,
        modifier = modifier,
        label = "local network access",
    ) { isDenied ->
        if (isDenied) {
            LocalNetworkDeniedScreen(
                isRechecking = state.isRecheckingAccess,
                isDemoAvailable = viewModel.isDemoAvailable,
                onOpenSettings = {
                    viewModel.openSettingsTapped()
                    if (openSettings != null) openSettings() else AppSettings.open(context)
                },
                onCheckAgain = checkAgain,
                onHelp = viewModel::needHelpTapped,
                onTryDemo = viewModel::tryDemoTapped,
            )
        } else {
            DiscoveryList(state, viewModel)
        }
    }
    ManualEntrySheetHost(viewModel)
}

/** Starts the scan when the screen appears and stops it when it goes, except across a configuration change. */
@Composable
private fun ScanWhileShown(viewModel: DiscoveryListViewModel) {
    val activity = LocalActivity.current
    DisposableEffect(viewModel) {
        viewModel.screenShown()
        onDispose {
            if (activity?.isChangingConfigurations != true) {
                viewModel.screenHidden()
            }
        }
    }
}

/** Hands the view model's routes to the app while the screen is started. */
@Composable
private fun Routes(
    viewModel: DiscoveryListViewModel,
    onSelectTV: (TVDevice) -> Unit,
    onNeedHelp: (DiscoveryHelpRequest) -> Unit,
    onTryDemo: () -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val select by rememberUpdatedState(onSelectTV)
    val help by rememberUpdatedState(onNeedHelp)
    val demo by rememberUpdatedState(onTryDemo)
    LaunchedEffect(viewModel, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.routes.collect { route ->
                when (route) {
                    is DiscoveryRoute.SelectTV -> select(route.device)
                    is DiscoveryRoute.NeedHelp -> help(route.request)
                    DiscoveryRoute.TryDemo -> demo()
                }
            }
        }
    }
}

@Composable
private fun DiscoveryList(state: DiscoveryListState, viewModel: DiscoveryListViewModel) {
    val phase = state.phase
    OnboardingScaffold {
        DiscoveryHeader(phase)
        when (phase) {
            DiscoveryPhase.Found -> FoundTVs(state.tvs, state.isScanning, onSelect = viewModel::select)
            DiscoveryPhase.Empty -> EmptyTips()
            DiscoveryPhase.Idle,
            DiscoveryPhase.Searching,
            DiscoveryPhase.Slow,
            DiscoveryPhase.NoNetwork,
            DiscoveryPhase.PermissionDenied,
            -> Unit
        }
        PhaseActions(phase, viewModel)
        if (state.unsupportedCount > 0) {
            Text(
                text = pluralStringResource(
                    R.plurals.discovery_unsupported_footnote,
                    state.unsupportedCount,
                    state.unsupportedCount,
                ),
                style = Tokens.Typography.footnote.textStyle,
                color = TelemoteTheme.colors.textSecondary,
                modifier = Modifier.testTag("discovery.list.unsupported"),
            )
        }
        MoreOptions(phase, state.isScanning, viewModel)
    }
}

/**
 * The title of the screen for each phase, with a symbol while there is no list. TalkBack announces
 * a new phase: a TV found, the search slowing down, nothing found, no Wi-Fi.
 */
@Composable
private fun DiscoveryHeader(phase: DiscoveryPhase) {
    val colors = TelemoteTheme.colors
    val symbol: Pair<ImageVector, Color>? = when (phase) {
        DiscoveryPhase.Idle, DiscoveryPhase.Searching, DiscoveryPhase.Slow -> Icons.Rounded.Sensors to colors.accent
        DiscoveryPhase.Empty -> Icons.Rounded.Search to colors.accent
        DiscoveryPhase.NoNetwork -> Icons.Rounded.WifiOff to colors.warning
        DiscoveryPhase.Found, DiscoveryPhase.PermissionDenied -> null
    }
    val (title, message) = when (phase) {
        DiscoveryPhase.Idle, DiscoveryPhase.Searching -> R.string.discovery_searching_title to R.string.discovery_searching_body
        DiscoveryPhase.Slow -> R.string.discovery_slow_title to R.string.discovery_slow_body
        DiscoveryPhase.Empty -> R.string.discovery_empty_title to R.string.discovery_empty_body
        DiscoveryPhase.Found -> R.string.discovery_found_title to R.string.discovery_found_body
        DiscoveryPhase.NoNetwork -> R.string.discovery_no_network_title to R.string.discovery_no_network_body
        DiscoveryPhase.PermissionDenied -> R.string.discovery_denied_title to R.string.discovery_denied_body
    }
    Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp)) {
        if (symbol != null) {
            OnboardingSymbol(
                icon = symbol.first,
                tint = symbol.second,
                isAnimating = phase == DiscoveryPhase.Idle || phase == DiscoveryPhase.Searching || phase == DiscoveryPhase.Slow,
            )
        }
        Column(
            modifier = Modifier
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                .testTag("discovery.list.header"),
            verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
        ) {
            OnboardingTitle(text = stringResource(title), modifier = Modifier.testTag("discovery.list.title"))
            Text(
                text = stringResource(message),
                style = Tokens.Typography.body.textStyle,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun FoundTVs(tvs: List<DiscoveredTV>, isScanning: Boolean, onSelect: (DiscoveredTV) -> Unit) {
    val colors = TelemoteTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp)) {
        for (tv in tvs) {
            key(tv.id) {
                Appearing {
                    DiscoveredTVRow(tv = tv, onClick = { onSelect(tv) }, modifier = Modifier.testTag("discovery.list.tv"))
                }
            }
        }
        if (isScanning) {
            Row(
                modifier = Modifier
                    .padding(top = Tokens.Spacing.xs.dp)
                    .semantics(mergeDescendants = true) {}
                    .testTag("discovery.list.searching"),
                horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(SEARCHING_PROGRESS_SIZE),
                    color = colors.accent,
                    strokeWidth = SEARCHING_PROGRESS_STROKE,
                )
                Text(
                    text = stringResource(R.string.discovery_found_searching),
                    style = Tokens.Typography.footnote.textStyle,
                    color = colors.textSecondary,
                )
            }
        }
    }
}

/** A row fades in and grows slightly as it appears; "Remove animations" shows it at once. */
@Composable
private fun Appearing(content: @Composable () -> Unit) {
    val visibility = remember { MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(visibleState = visibility, enter = fadeIn() + scaleIn(initialScale = APPEARING_SCALE)) {
        content()
    }
}

@Composable
private fun EmptyTips() {
    TelemoteCard(modifier = Modifier.testTag("discovery.list.tips")) {
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.lg.dp)) {
            OnboardingPoint(Icons.Rounded.PowerSettingsNew, stringResource(R.string.discovery_empty_tip_power))
            OnboardingPoint(Icons.Rounded.Wifi, stringResource(R.string.discovery_empty_tip_network))
            OnboardingPoint(Icons.Rounded.VpnKeyOff, stringResource(R.string.discovery_empty_tip_vpn))
        }
    }
}

/**
 * The buttons that move up when the scan needs the user: manual entry once it is slow, a new search
 * once nothing was found or the network is back.
 */
@Composable
private fun PhaseActions(phase: DiscoveryPhase, viewModel: DiscoveryListViewModel) {
    val enterIP = stringResource(R.string.discovery_action_enter_ip)
    val searchAgain = stringResource(R.string.discovery_action_search_again)
    when (phase) {
        DiscoveryPhase.Slow -> PrimaryButton(
            text = enterIP,
            onClick = viewModel::showManualEntry,
            haptic = HapticPattern.KeyPress,
            modifier = Modifier.testTag("discovery.list.manualIP"),
        )
        DiscoveryPhase.Empty -> Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp)) {
            PrimaryButton(
                text = searchAgain,
                onClick = viewModel::searchAgain,
                haptic = HapticPattern.KeyPress,
                modifier = Modifier.testTag("discovery.list.searchAgain"),
            )
            SecondaryButton(
                text = enterIP,
                onClick = viewModel::showManualEntry,
                modifier = Modifier.testTag("discovery.list.manualIP"),
            )
        }
        DiscoveryPhase.NoNetwork -> PrimaryButton(
            text = searchAgain,
            onClick = viewModel::searchAgain,
            haptic = HapticPattern.KeyPress,
            modifier = Modifier.testTag("discovery.list.searchAgain"),
        )
        DiscoveryPhase.Idle, DiscoveryPhase.Searching, DiscoveryPhase.Found, DiscoveryPhase.PermissionDenied -> Unit
    }
}

/** "Don't see your TV?": the actions that did not move up, as text links, and the Demo TV. */
@Composable
private fun MoreOptions(phase: DiscoveryPhase, isScanning: Boolean, viewModel: DiscoveryListViewModel) {
    val colors = TelemoteTheme.colors
    val isEnterIPPromoted = phase == DiscoveryPhase.Slow || phase == DiscoveryPhase.Empty
    Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp)) {
        Text(
            text = stringResource(R.string.discovery_footer_missing_tv),
            style = Tokens.Typography.headline.textStyle,
            color = colors.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        Column {
            if (!isEnterIPPromoted) {
                OnboardingLink(
                    text = stringResource(R.string.discovery_action_enter_ip),
                    onClick = viewModel::showManualEntry,
                    modifier = Modifier.testTag("discovery.list.manualIP"),
                )
            }
            OnboardingLink(
                text = stringResource(R.string.discovery_action_help),
                onClick = viewModel::needHelpTapped,
                modifier = Modifier.testTag("discovery.list.help"),
            )
            if (phase == DiscoveryPhase.Found && !isScanning) {
                OnboardingLink(
                    text = stringResource(R.string.discovery_action_search_again),
                    onClick = viewModel::searchAgain,
                    modifier = Modifier.testTag("discovery.list.searchAgain"),
                )
            }
        }
        if (viewModel.isDemoAvailable) {
            DiscoveryCard(
                icon = Icons.Rounded.OndemandVideo,
                onClick = viewModel::tryDemoTapped,
                modifier = Modifier
                    .padding(top = Tokens.Spacing.sm.dp)
                    .testTag("discovery.list.demo"),
            ) {
                Text(
                    text = stringResource(R.string.discovery_action_demo),
                    style = Tokens.Typography.headline.textStyle,
                    color = colors.textPrimary,
                )
                Text(
                    text = stringResource(R.string.discovery_action_demo_caption),
                    style = Tokens.Typography.subheadline.textStyle,
                    color = colors.textSecondary,
                )
            }
        }
    }
}

private val SEARCHING_PROGRESS_SIZE = 16.dp
private val SEARCHING_PROGRESS_STROKE = 2.dp
private const val APPEARING_SCALE = 0.96f
