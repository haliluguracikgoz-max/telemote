package app.telemote.features.paywall

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.telemote.designsystem.CardStyle
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.InlineToast
import app.telemote.designsystem.LabeledAction
import app.telemote.designsystem.TelemoteCard
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.TertiaryButton
import app.telemote.designsystem.ToastStyle
import app.telemote.designsystem.alignedWithText
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.entitlements.LockReason
import app.telemote.l10n.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Test tags of the plan section, as the iOS accessibility identifiers. */
object PlanTags {
    const val SECTION = "settings.plan"
    const val STATUS = "settings.plan.status"
    const val SUBSCRIBE = "settings.plan.subscribe"
    const val MANAGE = "settings.plan.manage"
    const val RESTORE = "settings.plan.restore"
    const val MESSAGE = "settings.plan.message"
}

/**
 * The subscription section of Settings (ADR 0002), fed by [viewModel]. Nothing shows when the app passed no
 * access service. [enabled] is false while Settings runs an account action (account deletion): Restore
 * Purchases waits for it.
 */
@Composable
fun PlanSection(viewModel: PlanViewModel, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    PlanSectionContent(
        state = state,
        onSubscribe = viewModel::subscribe,
        onManage = viewModel::manageSubscription,
        onRestore = viewModel::restorePurchases,
        onDismissMessage = viewModel::dismissMessage,
        modifier = modifier,
        enabled = enabled,
    )
}

/** The plan section for [state]; [PlanSection] feeds it from its view model. */
@Composable
fun PlanSectionContent(
    state: PlanSectionState,
    onSubscribe: () -> Unit,
    onManage: () -> Unit,
    onRestore: () -> Unit,
    onDismissMessage: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val plan = state.plan ?: return
    val colors = TelemoteTheme.colors
    MessageFeedback(state.message)
    Column(
        modifier = modifier.fillMaxWidth().testTag(PlanTags.SECTION),
        verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_plan_header),
            style = Tokens.Typography.footnote.textStyle,
            color = colors.textSecondary,
            modifier = Modifier.padding(horizontal = Tokens.Spacing.lg.dp).semantics { heading() },
        )
        TelemoteCard(style = CardStyle.Solid) {
            Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp)) {
                Status(plan)
                if (state.canSubscribe) {
                    TertiaryButton(
                        text = stringResource(R.string.settings_plan_subscribe),
                        onClick = onSubscribe,
                        textAlign = TextAlign.Start,
                        modifier = Modifier.alignedWithText().testTag(PlanTags.SUBSCRIBE),
                    )
                }
                if (state.canManageSubscription) {
                    TertiaryButton(
                        text = stringResource(R.string.settings_plan_manage),
                        onClick = onManage,
                        textAlign = TextAlign.Start,
                        modifier = Modifier.alignedWithText().testTag(PlanTags.MANAGE),
                    )
                }
                if (state.showsRestore) {
                    RestoreButton(state, enabled, onRestore)
                }
            }
        }
        state.message?.let { message ->
            InlineToast(
                style = message.toastStyle,
                message = stringResource(message.textRes),
                dismiss = LabeledAction(stringResource(R.string.settings_dismiss), onDismissMessage),
                playsHaptic = false,
                modifier = Modifier.fillMaxWidth().testTag(PlanTags.MESSAGE),
            )
        }
    }
}

@Composable
private fun Status(plan: PlanStatus) {
    val colors = TelemoteTheme.colors
    val modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag(PlanTags.STATUS)
    val bodyStyle = Tokens.Typography.body.textStyle
    when (plan) {
        PlanStatus.Checking -> Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(SPINNER_SIZE), strokeWidth = 2.dp, color = colors.accent)
            Text(stringResource(R.string.settings_plan_checking), style = bodyStyle, color = colors.textSecondary)
        }
        is PlanStatus.FreeWindow -> Text(
            text = plan.timeLeft?.bannerText() ?: stringResource(R.string.settings_plan_free_access),
            style = bodyStyle,
            color = colors.textPrimary,
            modifier = modifier,
        )
        is PlanStatus.Subscribed -> Subscription(plan.details, modifier)
        is PlanStatus.Locked -> Text(
            text = stringResource(
                when (plan.reason) {
                    LockReason.FreeWindowEnded -> R.string.settings_plan_locked_free_window_ended
                    LockReason.SubscriptionEnded -> R.string.settings_plan_locked_subscription_ended
                },
            ),
            style = bodyStyle,
            color = colors.textPrimary,
            modifier = modifier,
        )
    }
}

@Composable
private fun Subscription(details: SubscriptionDetails, modifier: Modifier) {
    val colors = TelemoteTheme.colors
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xxs.dp)) {
        Text(
            text = stringResource(R.string.settings_plan_annual),
            style = Tokens.Typography.body.textStyle,
            color = colors.textPrimary,
        )
        details.periodEndsAt?.let { endsAt ->
            val date = longDate(endsAt)
            Text(
                text = stringResource(
                    if (details.willRenew) R.string.settings_plan_renews_on else R.string.settings_plan_ends_on,
                    date,
                ),
                style = Tokens.Typography.footnote.textStyle,
                color = colors.textSecondary,
            )
        }
        if (details.hasBillingIssue) {
            Row(
                modifier = Modifier.padding(top = Tokens.Spacing.xxs.dp),
                horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = colors.warning,
                    modifier = Modifier.size(Tokens.Size.iconSmall.dp),
                )
                Text(
                    text = stringResource(R.string.settings_plan_billing_issue),
                    style = Tokens.Typography.footnote.textStyle,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun RestoreButton(state: PlanSectionState, enabled: Boolean, onRestore: () -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.xs.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.isRestoring) {
            CircularProgressIndicator(
                modifier = Modifier.size(SPINNER_SIZE),
                strokeWidth = 2.dp,
                color = TelemoteTheme.colors.accent,
            )
        }
        TertiaryButton(
            text = stringResource(
                if (state.isRestoring) R.string.settings_plan_restoring else R.string.settings_plan_restore,
            ),
            onClick = onRestore,
            enabled = state.canRestore && enabled,
            textAlign = TextAlign.Start,
            modifier = Modifier.alignedWithText().testTag(PlanTags.RESTORE),
        )
    }
}

/** The date in the app's language, long style ("December 16, 2027"), in the device's time zone. */
@Composable
private fun longDate(instant: Instant): String {
    val locale = LocalLocale.current.platformLocale
    return DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
        .withLocale(locale)
        .format(instant.atZone(ZoneId.systemDefault()))
}

/**
 * Plays the haptic of each new message once, when it appears (not when the section comes back into view, and
 * not again after a rotation).
 */
@Composable
private fun MessageFeedback(message: PlanMessage?) {
    val haptics = TelemoteTheme.haptics
    var shown by remember { mutableStateOf(message) }
    LaunchedEffect(message) {
        if (message != shown) {
            shown = message
            message?.haptic?.let(haptics::play)
        }
    }
}

private val PlanMessage.textRes: Int
    get() = when (this) {
        PlanMessage.Restored -> R.string.settings_plan_restored
        PlanMessage.NothingToRestore -> R.string.paywall_android_restore_nothing_found
        is PlanMessage.Failed -> error.messageRes
    }

private val PlanMessage.toastStyle: ToastStyle
    get() = when (this) {
        PlanMessage.Restored -> ToastStyle.Success
        PlanMessage.NothingToRestore -> ToastStyle.Info
        is PlanMessage.Failed -> ToastStyle.Error
    }

/** The haptic that goes with the message. */
internal val PlanMessage.haptic: HapticPattern
    get() = when (this) {
        PlanMessage.Restored -> HapticPattern.Success
        PlanMessage.NothingToRestore -> HapticPattern.Warning
        is PlanMessage.Failed -> HapticPattern.Error
    }

private val SPINNER_SIZE = 16.dp
