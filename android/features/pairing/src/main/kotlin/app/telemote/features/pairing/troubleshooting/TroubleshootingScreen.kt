package app.telemote.features.pairing.troubleshooting

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.telemote.designsystem.CappedFontScale
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.InlineToast
import app.telemote.designsystem.LabeledAction
import app.telemote.designsystem.LocalHaptics
import app.telemote.designsystem.PrimaryButton
import app.telemote.designsystem.SecondaryButton
import app.telemote.designsystem.TelemoteCard
import app.telemote.designsystem.TelemoteSizes
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.TertiaryButton
import app.telemote.designsystem.ToastStyle
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.features.pairing.LastHandled
import app.telemote.features.pairing.OnReturnToForeground
import app.telemote.features.pairing.SmallSpinner
import app.telemote.features.pairing.localizedNumber
import app.telemote.l10n.R

/**
 * The troubleshooting center (spec §8.3): a brand-aware checklist with the most likely fix first and
 * open. Each check runs again with "Test again"; the item the user works on is tested again when the
 * app returns from the system settings or from the TV.
 *
 * It fills the window with its own top app bar (the title and Done); Back is Done too. Discovery and
 * the remote show it with a [TroubleshootingViewModel] scoped to their destination
 * (`TroubleshootingScreen(viewModel.model, ...)`); the pairing screen shows it from a failure itself.
 *
 * @param openSettings opens this app's page in the system settings (the local network permission).
 * @param onDone the user tapped Done or Back: close the center.
 * @param onPairAgain pairs the TV again (its stored keys stay until that succeeds); null hides "Pair again".
 * @param onEnterIpAddress opens manual IP address entry; null hides "Enter IP address".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TroubleshootingScreen(
    model: TroubleshootingModel,
    openSettings: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    onPairAgain: (() -> Unit)? = null,
    onEnterIpAddress: (() -> Unit)? = null,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val currentOnDone by rememberUpdatedState(onDone)
    val actions = TroubleshootingActions(openSettings, onPairAgain, onEnterIpAddress)
    // Open when the center appears: the suggested item, or the first one (an empty list opens none).
    val initiallyExpanded = rememberSaveable {
        (state.focusedTopic ?: state.items.firstOrNull()?.topic)?.identifier.orEmpty()
    }

    BackHandler { currentOnDone() }
    OnReturnToForeground { model.appDidBecomeActive() }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                // Larger text would break the English title inside its only word.
                title = { CappedFontScale { Text(stringResource(R.string.troubleshooting_title)) } },
                actions = {
                    TertiaryButton(
                        text = stringResource(R.string.troubleshooting_action_done),
                        onClick = { currentOnDone() },
                        modifier = Modifier
                            .padding(end = Tokens.Spacing.xs.dp)
                            .testTag("troubleshooting.done"),
                    )
                },
            )
        },
        containerColor = TelemoteTheme.colors.background,
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = MAX_CONTENT_WIDTH)
                    .fillMaxWidth()
                    .padding(Tokens.Spacing.xl.dp),
                verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.lg.dp),
            ) {
                Text(
                    text = stringResource(model.context.entryPoint.intro),
                    style = Tokens.Typography.body.textStyle,
                    color = TelemoteTheme.colors.textSecondary,
                )
                if (state.isResolved) {
                    // The passed item played its haptic; the toast reads itself to TalkBack.
                    InlineToast(
                        style = ToastStyle.Success,
                        message = stringResource(R.string.troubleshooting_resolved),
                        action = LabeledAction(stringResource(R.string.troubleshooting_action_done)) { currentOnDone() },
                        playsHaptic = false,
                        modifier = Modifier.fillMaxWidth().testTag("troubleshooting.resolved"),
                    )
                }
                state.items.forEach { item ->
                    key(item.topic.identifier) {
                        TroubleshootingItemCard(
                            item = item,
                            model = model,
                            isTesting = state.isTesting,
                            actions = actions,
                            isInitiallyExpanded = item.topic.identifier == initiallyExpanded,
                        )
                    }
                }
            }
        }
    }
}

/** What troubleshooting items can do besides testing again. A null action hides its button. */
private class TroubleshootingActions(
    /** Opens this app's page in the system settings (local network permission). */
    val openSettings: () -> Unit,
    /** Pairs the TV again; its stored keys stay until the new pairing succeeds. */
    val pairAgain: (() -> Unit)?,
    /** Opens manual IP address entry. */
    val enterIpAddress: (() -> Unit)?,
)

private val TroubleshootingContext.EntryPoint.intro: Int
    get() = when (this) {
        TroubleshootingContext.EntryPoint.Discovery -> R.string.troubleshooting_intro_discovery
        TroubleshootingContext.EntryPoint.Pairing -> R.string.troubleshooting_intro_pairing
        TroubleshootingContext.EntryPoint.Remote -> R.string.troubleshooting_intro_remote
    }

/**
 * One troubleshooting item: a header that expands to the instructions, the item's own action, "Test
 * again" and the last result. Opening an item makes it the one tested again when the app returns to
 * the foreground.
 */
@Composable
private fun TroubleshootingItemCard(
    item: TroubleshootingItem,
    model: TroubleshootingModel,
    isTesting: Boolean,
    actions: TroubleshootingActions,
    isInitiallyExpanded: Boolean,
) {
    val topic = item.topic
    val haptics = LocalHaptics.current
    var isExpanded by rememberSaveable { mutableStateOf(isInitiallyExpanded) }
    val toggle = {
        haptics.play(HapticPattern.Selection)
        isExpanded = !isExpanded
        if (isExpanded) model.focus(topic)
    }
    StatusFeedback(item.status)
    TelemoteCard {
        ItemHeader(item, isExpanded, toggle)
        ItemStatus(item.status)
        AnimatedVisibility(visible = isExpanded) {
            ItemDetails(item, model, isTesting, actions)
        }
    }
}

@Composable
private fun ItemHeader(item: TroubleshootingItem, isExpanded: Boolean, toggle: () -> Unit) {
    val colors = TelemoteTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = TelemoteSizes.minTouchTarget)
            .clip(RoundedCornerShape(Tokens.Radius.md.dp))
            .clickable(role = Role.Button, onClick = toggle)
            .semantics {
                // TalkBack says whether the item is open and offers the other state.
                if (isExpanded) {
                    collapse {
                        toggle()
                        true
                    }
                } else {
                    expand {
                        toggle()
                        true
                    }
                }
            }
            .testTag("troubleshooting.item.${item.topic.identifier}"),
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.width(Tokens.Size.iconLarge.dp), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = item.topic.icon,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(ICON_SIZE),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xs.dp),
        ) {
            if (item.isSuggested) SuggestedBadge()
            Text(
                text = stringResource(item.topic.title),
                style = Tokens.Typography.headline.textStyle,
                color = colors.textPrimary,
            )
        }
        Icon(
            imageVector = Icons.Rounded.ExpandMore,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.rotate(if (isExpanded) 180f else 0f),
        )
    }
}

@Composable
private fun SuggestedBadge() {
    val accent = TelemoteTheme.colors.accent
    Text(
        text = stringResource(R.string.troubleshooting_suggested),
        style = Tokens.Typography.caption.textStyle,
        color = accent,
        modifier = Modifier
            .background(accent.copy(alpha = BADGE_ALPHA), CircleShape)
            .padding(horizontal = Tokens.Spacing.sm.dp, vertical = Tokens.Spacing.xxs.dp),
    )
}

/**
 * The last check's result under the header, one node whose text changes in place: TalkBack reads a
 * failed check (a passed one shows the "responds now" message, which reads itself).
 */
@Composable
private fun ItemStatus(status: TroubleshootingTestStatus) {
    if (status == TroubleshootingTestStatus.NotTested) return
    val colors = TelemoteTheme.colors
    val isFailed = status is TroubleshootingTestStatus.Failed
    val (text, tint) = when (status) {
        TroubleshootingTestStatus.Passed -> stringResource(R.string.troubleshooting_status_passed) to colors.success
        is TroubleshootingTestStatus.Failed -> stringResource(R.string.troubleshooting_status_failed) to colors.danger
        else -> stringResource(R.string.troubleshooting_status_testing) to colors.textSecondary
    }
    Row(
        modifier = Modifier
            .padding(start = Tokens.Size.iconLarge.dp + Tokens.Spacing.md.dp, top = Tokens.Spacing.xs.dp)
            .semantics(mergeDescendants = true) {
                if (isFailed) liveRegion = LiveRegionMode.Polite
            }
            .testTag("troubleshooting.status"),
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.xs.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (status) {
            TroubleshootingTestStatus.Passed -> StatusIcon(Icons.Rounded.CheckCircle, tint)
            is TroubleshootingTestStatus.Failed -> StatusIcon(Icons.Rounded.Cancel, tint)
            else -> SmallSpinner()
        }
        Text(
            text = text,
            style = Tokens.Typography.footnote.textStyle.let {
                if (status == TroubleshootingTestStatus.Testing) it else it.copy(fontWeight = FontWeight.SemiBold)
            },
            color = tint,
        )
    }
}

@Composable
private fun StatusIcon(icon: ImageVector, tint: Color) {
    Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(Tokens.Size.iconSmall.dp))
}

/** The haptic of a finished check, once (not again after a rotation). */
@Composable
private fun StatusFeedback(status: TroubleshootingTestStatus) {
    val haptics = LocalHaptics.current
    val handled = remember { LastHandled(status) }
    LaunchedEffect(status) {
        if (handled.value == status) return@LaunchedEffect
        handled.value = status
        when (status) {
            TroubleshootingTestStatus.Passed -> haptics.play(HapticPattern.Success)
            is TroubleshootingTestStatus.Failed -> haptics.play(HapticPattern.Warning)
            TroubleshootingTestStatus.NotTested, TroubleshootingTestStatus.Testing -> Unit
        }
    }
}

@Composable
private fun ItemDetails(
    item: TroubleshootingItem,
    model: TroubleshootingModel,
    isTesting: Boolean,
    actions: TroubleshootingActions,
) {
    val topic = item.topic
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = Tokens.Spacing.md.dp),
        verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
    ) {
        Text(
            text = stringResource(topic.summary),
            style = Tokens.Typography.callout.textStyle,
            color = TelemoteTheme.colors.textSecondary,
        )
        topic.sections.forEach { TroubleshootingSectionView(it) }
        val ownAction = ownAction(topic, actions)
        if (ownAction != null) {
            PrimaryButton(
                text = stringResource(ownAction.first),
                onClick = {
                    model.focus(topic)
                    ownAction.second()
                },
                modifier = Modifier.testTag("troubleshooting.action.${topic.identifier}"),
            )
        }
        if (topic.isTestable) {
            SecondaryButton(
                text = stringResource(R.string.troubleshooting_action_test_again),
                onClick = { model.testAgain(topic) },
                enabled = !isTesting,
                isLoading = item.status == TroubleshootingTestStatus.Testing,
                modifier = Modifier.testTag("troubleshooting.testAgain.${topic.identifier}"),
            )
        }
    }
}

/** The item's own action and its title: Open Settings, Pair again or Enter IP address. */
private fun ownAction(topic: TroubleshootingTopic, actions: TroubleshootingActions): Pair<Int, () -> Unit>? =
    when (topic) {
        TroubleshootingTopic.LocalNetworkPermission ->
            R.string.troubleshooting_android_action_open_settings to actions.openSettings
        TroubleshootingTopic.PairAgain -> actions.pairAgain?.let { R.string.troubleshooting_action_pair_again to it }
        is TroubleshootingTopic.FindIpAddress -> actions.enterIpAddress?.let { R.string.troubleshooting_action_enter_ip to it }
        TroubleshootingTopic.SameNetwork, is TroubleshootingTopic.TvPower, is TroubleshootingTopic.RestartTv,
        is TroubleshootingTopic.TvSettings, TroubleshootingTopic.ClientIsolation, TroubleshootingTopic.Vpn,
        -> null
    }

/** One brand's instructions, or the only ones. */
@Composable
private fun TroubleshootingSectionView(section: TroubleshootingSection) {
    val colors = TelemoteTheme.colors
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
    ) {
        if (section.heading != null) {
            Text(
                text = stringResource(section.heading),
                style = Tokens.Typography.subheadline.textStyle.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
                modifier = Modifier.semantics { heading() },
            )
        }
        section.instructions.forEach { instruction ->
            when (instruction) {
                is TroubleshootingInstruction.Paragraph -> Text(
                    text = stringResource(instruction.text),
                    style = Tokens.Typography.callout.textStyle,
                    color = colors.textPrimary,
                )
                is TroubleshootingInstruction.Steps -> TroubleshootingStepList(instruction.steps.map { stringResource(it) })
                TroubleshootingInstruction.RokuGuide -> RokuSettingsGuide()
            }
        }
    }
}

/**
 * Roku's "Control by mobile apps" setting, step by step. Shown when the setting blocks the remote
 * (Limited or Disabled: the pairing failure) and in the troubleshooting center. The app tests the TV
 * again when the user comes back, as the last step says. The notes cover older software (the
 * External Control menu), a TV that still refuses when already Enabled (restart it), and Permissive,
 * which is only a last resort (docs/protocols/roku.md section 4.2).
 */
@Composable
internal fun RokuSettingsGuide(modifier: Modifier = Modifier) {
    val colors = TelemoteTheme.colors
    Column(
        modifier = modifier.fillMaxWidth().testTag("troubleshooting.rokuGuide"),
        verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
    ) {
        TroubleshootingStepList(
            listOf(
                stringResource(R.string.troubleshooting_roku_step_home),
                stringResource(R.string.troubleshooting_roku_step_path),
                stringResource(R.string.troubleshooting_roku_step_enable),
                stringResource(R.string.troubleshooting_roku_step_return),
            ),
        )
        // Smaller lines under the steps, for the cases most TVs do not need.
        for (note in listOf(R.string.troubleshooting_roku_older, R.string.troubleshooting_roku_restart)) {
            Text(
                text = stringResource(note),
                style = Tokens.Typography.footnote.textStyle,
                color = colors.textSecondary,
            )
        }
        Row(
            modifier = Modifier.semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.GppMaybe,
                contentDescription = null,
                tint = colors.warning,
                modifier = Modifier.size(Tokens.Size.iconSmall.dp),
            )
            Text(
                text = stringResource(R.string.troubleshooting_roku_permissive),
                style = Tokens.Typography.footnote.textStyle,
                color = colors.warning,
            )
        }
    }
}

/** Numbered steps. TalkBack reads each number with its step. */
@Composable
internal fun TroubleshootingStepList(steps: List<String>) {
    val colors = TelemoteTheme.colors
    val badge = with(LocalDensity.current) { BADGE_SIZE.sp.toDp() }
    Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp)) {
        steps.forEachIndexed { index, step ->
            Row(
                modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
            ) {
                Box(
                    modifier = Modifier
                        .alignByBaseline()
                        .defaultMinSize(minWidth = badge, minHeight = badge)
                        .background(colors.accent.copy(alpha = BADGE_ALPHA), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = localizedNumber(index + 1),
                        style = Tokens.Typography.caption.textStyle.copy(fontWeight = FontWeight.Bold),
                        color = colors.accent,
                    )
                }
                Text(
                    text = step,
                    style = Tokens.Typography.callout.textStyle,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f).alignByBaseline(),
                )
            }
        }
    }
}

/** The content column's width on tablets and in landscape. */
private val MAX_CONTENT_WIDTH = 680.dp
private val ICON_SIZE = 24.dp
private const val BADGE_SIZE = 22
private const val BADGE_ALPHA = 0.14f
