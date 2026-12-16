package app.telemote.features.paywall

import android.content.ActivityNotFoundException
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.telemote.designsystem.CardStyle
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.InlineToast
import app.telemote.designsystem.LabeledAction
import app.telemote.designsystem.PrimaryButton
import app.telemote.designsystem.TelemoteCard
import app.telemote.designsystem.TelemoteSizes
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.TertiaryButton
import app.telemote.designsystem.ToastStyle
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.isAccessibilityFontScale
import app.telemote.designsystem.textStyle
import app.telemote.entitlements.LockReason
import app.telemote.entitlements.PaywallModel
import app.telemote.entitlements.inlinePrice
import app.telemote.l10n.R

/** How the paywall is shown. */
sealed interface PaywallPresentation {
    /**
     * The hard paywall after the free window or a subscription ended. There is no close button; sign out and
     * account deletion stay reachable. After a purchase or a restore the access service unlocks the app by
     * itself.
     */
    data class Locked(val reason: LockReason, val signOut: () -> Unit, val deleteAccount: () -> Unit) :
        PaywallPresentation

    /**
     * Opened early during the free window (the banner, Settings), with a close button. After a purchase,
     * Continue closes it.
     */
    data class Dismissible(val close: () -> Unit) : PaywallPresentation
}

/**
 * The paywall's web and support links (`https:` or `mailto:`); a missing one is hidden. Release builds must
 * set the Terms of Use and the Privacy Policy (Google Play's subscription policy).
 */
data class PaywallLinks(val terms: String? = null, val privacy: String? = null, val support: String? = null) {
    /** Whether the Terms of Use or the Privacy Policy link is set. */
    val hasLegalLinks: Boolean get() = terms != null || privacy != null
}

/** Test tags of the paywall, as the iOS accessibility identifiers. */
object PaywallTags {
    const val SCREEN = "paywall.screen"
    const val TITLE = "paywall.screen.title"
    const val VALUES = "paywall.screen.values"
    const val PENDING = "paywall.screen.pending"
    const val MESSAGE = "paywall.screen.message"
    const val OFFER_NAME = "paywall.screen.offerName"
    const val PRICE = "paywall.screen.price"
    const val PRICE_LOADING = "paywall.screen.priceLoading"
    const val SUBSCRIBE = "paywall.screen.subscribe"
    const val RESTORE = "paywall.screen.restore"
    const val PROCEED = "paywall.screen.proceed"
    const val RENEWAL_TERMS = "paywall.screen.renewalTerms"
    const val TERMS = "paywall.screen.terms"
    const val PRIVACY = "paywall.screen.privacy"
    const val SUPPORT = "paywall.screen.support"
    const val SIGN_OUT = "paywall.screen.signOut"
    const val DELETE_ACCOUNT = "paywall.screen.deleteAccount"
    const val CLOSE = "paywall.screen.close"
}

/**
 * The paywall (ADR 0002, Google Play's subscription policy): what the subscription includes, its name and
 * yearly price from Google Play, Subscribe with the Terms of Use and Privacy Policy links and the renewal
 * terms right under it, Restore Purchases, and support. It loads the offer when it appears.
 *
 * No dark patterns: no countdown, no pre-selected extras, the close button always visible when closing is
 * allowed. It draws edge to edge: give it the whole window.
 */
@Composable
fun PaywallScreen(
    viewModel: PaywallViewModel,
    presentation: PaywallPresentation,
    links: PaywallLinks,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.load() }
    PaywallContent(
        state = state,
        presentation = presentation,
        links = links,
        onSubscribe = viewModel::subscribe,
        onRestore = viewModel::restore,
        onRetry = viewModel::load,
        modifier = modifier,
    )
}

/** The paywall for [state]; [PaywallScreen] feeds it from its view model. */
@Composable
fun PaywallContent(
    state: PaywallModel.State,
    presentation: PaywallPresentation,
    links: PaywallLinks,
    onSubscribe: () -> Unit,
    onRestore: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = TelemoteTheme.colors
    PhaseFeedback(state.phase)
    // After a purchase on the hard paywall the app unlocks by itself: nothing is left to tap.
    val showsPurchaseSection = presentation is PaywallPresentation.Dismissible || !state.isSucceeded
    val largeText = isAccessibilityFontScale
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            // The bottom inset is left to the pinned bar, whose surface runs under the navigation bar, or to the
            // end of the scrolling content.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .testTag(PaywallTags.SCREEN),
    ) {
        // The purchase section stays pinned at the bottom, except where it would take most of the screen: at
        // the largest font sizes and on a phone in landscape. There it scrolls with the rest, so the price and
        // the renewal terms are never cut off.
        val pinsPurchaseBar = !largeText && maxHeight >= COMPACT_HEIGHT
        Column(Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = Tokens.Spacing.xl.dp,
                        end = Tokens.Spacing.xl.dp,
                        top = Tokens.Spacing.xxxl.dp,
                        bottom = Tokens.Spacing.xl.dp,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    modifier = Modifier.widthIn(max = READABLE_WIDTH).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xl.dp),
                ) {
                    Header(headerKind(state.phase, presentation))
                    if (state.phase == PaywallModel.Phase.Pending) {
                        PendingCard()
                    }
                    if (!state.isSucceeded) {
                        ValuePoints()
                    }
                    if (!pinsPurchaseBar && showsPurchaseSection) {
                        PurchaseSection(state, presentation, links, onSubscribe, onRestore, onRetry)
                    }
                    Footer(state, presentation, links)
                }
                if (!pinsPurchaseBar || !showsPurchaseSection) {
                    Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.safeDrawing))
                }
            }
            if (pinsPurchaseBar && showsPurchaseSection) {
                val shape = RoundedCornerShape(topStart = Tokens.Radius.xl.dp, topEnd = Tokens.Radius.xl.dp)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surfaceElevated, shape)
                        .border(0.5.dp, colors.separator, shape),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .widthIn(max = READABLE_WIDTH)
                            .fillMaxWidth()
                            .padding(
                                start = Tokens.Spacing.xl.dp,
                                end = Tokens.Spacing.xl.dp,
                                top = Tokens.Spacing.lg.dp,
                                bottom = Tokens.Spacing.sm.dp,
                            )
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
                    ) {
                        PurchaseSection(state, presentation, links, onSubscribe, onRestore, onRetry)
                    }
                }
            }
        }
        if (presentation is PaywallPresentation.Dismissible) {
            CloseButton(
                enabled = !state.isTransacting,
                close = presentation.close,
                modifier = Modifier.align(Alignment.TopEnd).padding(Tokens.Spacing.lg.dp),
            )
        }
    }
}

// Header

private enum class HeaderKind(val title: Int, val subtitle: Int, val isSuccess: Boolean = false) {
    FreeWindow(R.string.paywall_header_free_window_title, R.string.paywall_header_free_window_subtitle),
    FreeWindowEnded(
        R.string.paywall_header_free_window_ended_title,
        R.string.paywall_header_free_window_ended_subtitle,
    ),
    SubscriptionEnded(
        R.string.paywall_header_subscription_ended_title,
        R.string.paywall_header_subscription_ended_subtitle,
    ),
    Purchased(R.string.paywall_success_purchased_title, R.string.paywall_success_purchased_body, isSuccess = true),
    Restored(R.string.paywall_success_restored_title, R.string.paywall_success_restored_body, isSuccess = true),
}

private fun headerKind(phase: PaywallModel.Phase, presentation: PaywallPresentation): HeaderKind {
    if (phase is PaywallModel.Phase.Succeeded) {
        return when (phase.success) {
            PaywallModel.Success.Purchased -> HeaderKind.Purchased
            PaywallModel.Success.Restored -> HeaderKind.Restored
        }
    }
    return when (presentation) {
        is PaywallPresentation.Locked -> when (presentation.reason) {
            LockReason.FreeWindowEnded -> HeaderKind.FreeWindowEnded
            LockReason.SubscriptionEnded -> HeaderKind.SubscriptionEnded
        }
        is PaywallPresentation.Dismissible -> HeaderKind.FreeWindow
    }
}

@Composable
private fun Header(kind: HeaderKind) {
    val colors = TelemoteTheme.colors
    val tint = if (kind.isSuccess) colors.success else colors.accent
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
    ) {
        Box(
            modifier = Modifier.size(ICON_DIAMETER).background(tint.copy(alpha = ICON_BACKGROUND_ALPHA), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (kind.isSuccess) Icons.Rounded.Check else Icons.Rounded.Tv,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(ICON_SIZE),
            )
        }
        Text(
            text = stringResource(kind.title),
            style = Tokens.Typography.title.textStyle,
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() }.testTag(PaywallTags.TITLE),
        )
        Text(
            text = stringResource(kind.subtitle),
            style = Tokens.Typography.body.textStyle,
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

// Content

@Composable
private fun ValuePoints() {
    TelemoteCard(style = CardStyle.Elevated, modifier = Modifier.testTag(PaywallTags.VALUES)) {
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.lg.dp)) {
            ValuePointRow(
                icon = Icons.Rounded.SettingsRemote,
                title = stringResource(R.string.paywall_value_remote_title),
                detail = stringResource(R.string.paywall_value_remote_body),
            )
            ValuePointRow(
                icon = Icons.Rounded.Wifi,
                title = stringResource(R.string.paywall_value_connection_title),
                detail = stringResource(R.string.paywall_value_connection_body),
            )
            ValuePointRow(
                icon = Icons.Rounded.Verified,
                title = stringResource(R.string.paywall_value_everything_title),
                detail = stringResource(R.string.paywall_value_everything_body),
            )
            ValuePointRow(
                icon = Icons.Rounded.PanTool,
                title = stringResource(R.string.paywall_value_privacy_title),
                detail = stringResource(R.string.paywall_value_privacy_body),
            )
        }
    }
}

@Composable
private fun PendingCard() {
    val colors = TelemoteTheme.colors
    TelemoteCard(
        style = CardStyle.Elevated,
        modifier = Modifier.semantics(mergeDescendants = true) {}.testTag(PaywallTags.PENDING),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp)) {
            Icon(
                imageVector = Icons.Rounded.HourglassTop,
                contentDescription = null,
                tint = colors.warning,
                modifier = Modifier.size(Tokens.Size.iconSmall.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xxs.dp),
            ) {
                Text(
                    text = stringResource(R.string.paywall_android_pending_title),
                    style = Tokens.Typography.headline.textStyle,
                    color = colors.textPrimary,
                )
                Text(
                    text = stringResource(R.string.paywall_android_pending_body),
                    style = Tokens.Typography.subheadline.textStyle,
                    color = colors.textSecondary,
                )
            }
        }
    }
}

// Purchase

@Composable
private fun PurchaseSection(
    state: PaywallModel.State,
    presentation: PaywallPresentation,
    links: PaywallLinks,
    onSubscribe: () -> Unit,
    onRestore: () -> Unit,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
    ) {
        FailureMessage(state.phase, onRetry)
        if (state.isSucceeded) {
            if (presentation is PaywallPresentation.Dismissible) {
                PrimaryButton(
                    text = stringResource(R.string.paywall_action_proceed),
                    onClick = presentation.close,
                    modifier = Modifier.testTag(PaywallTags.PROCEED),
                )
            }
        } else {
            Price(state)
            // Terms and Privacy right under Subscribe, next to the price and the renewal terms, so the pinned
            // bar shows them without scrolling. The links' 48 dp row already spaces the button from the terms.
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (links.hasLegalLinks) 0.dp else Tokens.Spacing.sm.dp),
            ) {
                val isPurchasing = state.phase == PaywallModel.Phase.Purchasing
                // The button hides its title behind a spinner while purchasing; TalkBack reads the progress.
                PrimaryButton(
                    text = stringResource(
                        if (isPurchasing) R.string.paywall_progress_purchasing else R.string.paywall_action_subscribe,
                    ),
                    onClick = onSubscribe,
                    enabled = state.canSubscribe,
                    isLoading = isPurchasing,
                    modifier = Modifier.testTag(PaywallTags.SUBSCRIBE),
                )
                LegalLinks(links, enabled = !state.isTransacting)
                Text(
                    text = stringResource(R.string.paywall_android_offer_renewal_terms),
                    style = Tokens.Typography.footnote.textStyle,
                    color = TelemoteTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag(PaywallTags.RENEWAL_TERMS),
                )
            }
            RestoreButton(state, onRestore)
        }
    }
}

@Composable
private fun FailureMessage(phase: PaywallModel.Phase, onRetry: () -> Unit) {
    if (phase !is PaywallModel.Phase.Failed) return
    val failure = phase.failure
    val retry = if (failure.canRetryLoading) {
        LabeledAction(stringResource(R.string.paywall_action_try_again), onRetry)
    } else {
        null
    }
    // The paywall plays the haptic of each outcome itself (PhaseFeedback).
    InlineToast(
        style = if (failure == PaywallModel.Failure.NothingToRestore) ToastStyle.Info else ToastStyle.Error,
        message = stringResource(failure.messageRes),
        action = retry,
        playsHaptic = false,
        modifier = Modifier.fillMaxWidth().testTag(PaywallTags.MESSAGE),
    )
}

/** The subscription's name right above its full yearly price, the most prominent price on the screen. */
@Composable
private fun Price(state: PaywallModel.State) {
    val colors = TelemoteTheme.colors
    val offer = state.offer
    if (offer != null) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xxs.dp),
        ) {
            // Store data, already localized by Google Play: shown as it is. Without one, the paywall's own name.
            Text(
                text = offer.title ?: stringResource(R.string.paywall_offer_default_name),
                style = Tokens.Typography.headline.textStyle,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag(PaywallTags.OFFER_NAME),
            )
            Text(
                text = stringResource(R.string.paywall_offer_price_per_year, offer.inlinePrice),
                style = Tokens.Typography.title2.textStyle,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag(PaywallTags.PRICE),
            )
        }
    } else if (state.phase == PaywallModel.Phase.Loading) {
        Row(
            modifier = Modifier.semantics(mergeDescendants = true) {}.testTag(PaywallTags.PRICE_LOADING),
            horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(SPINNER_SIZE), strokeWidth = 2.dp, color = colors.accent)
            Text(
                text = stringResource(R.string.paywall_offer_loading),
                style = Tokens.Typography.subheadline.textStyle,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun RestoreButton(state: PaywallModel.State, onRestore: () -> Unit) {
    val isRestoring = state.phase == PaywallModel.Phase.Restoring
    Row(
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.xs.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isRestoring) {
            CircularProgressIndicator(
                modifier = Modifier.size(SPINNER_SIZE),
                strokeWidth = 2.dp,
                color = TelemoteTheme.colors.accent,
            )
        }
        TertiaryButton(
            text = stringResource(
                if (isRestoring) R.string.paywall_progress_restoring else R.string.paywall_action_restore,
            ),
            onClick = onRestore,
            enabled = state.canRestore,
            modifier = Modifier.testTag(PaywallTags.RESTORE),
        )
    }
}

// Footer, links, close button and feedback

@Composable
private fun Footer(state: PaywallModel.State, presentation: PaywallPresentation, links: PaywallLinks) {
    val enabled = !state.isTransacting
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xs.dp),
    ) {
        // Until a purchase succeeds the purchase section shows Terms and Privacy under Subscribe; after it,
        // that section no longer does, so the links move here.
        if (state.isSucceeded) {
            LegalLinks(links, enabled)
        }
        links.support?.let { support ->
            LinkButton(stringResource(R.string.paywall_link_support), support, PaywallTags.SUPPORT, enabled)
        }
        if (presentation is PaywallPresentation.Locked) {
            HorizontalDivider(
                modifier = Modifier.padding(vertical = Tokens.Spacing.sm.dp),
                color = TelemoteTheme.colors.separator,
            )
            TertiaryButton(
                text = stringResource(R.string.paywall_action_sign_out),
                onClick = presentation.signOut,
                enabled = enabled,
                modifier = Modifier.testTag(PaywallTags.SIGN_OUT),
            )
            TertiaryButton(
                text = stringResource(R.string.paywall_action_delete_account),
                onClick = presentation.deleteAccount,
                enabled = enabled,
                isDestructive = true,
                modifier = Modifier.testTag(PaywallTags.DELETE_ACCOUNT),
            )
        }
    }
}

/**
 * Terms of Use and Privacy Policy side by side, Terms first (on the leading side, so on the right in Arabic),
 * one above the other when larger text or a longer language no longer fits them on one line.
 */
@Composable
internal fun LegalLinks(links: PaywallLinks, enabled: Boolean) {
    val items = buildList {
        links.terms?.let { add(Triple(stringResource(R.string.paywall_link_terms), it, PaywallTags.TERMS)) }
        links.privacy?.let { add(Triple(stringResource(R.string.paywall_link_privacy), it, PaywallTags.PRIVACY)) }
    }
    if (items.isEmpty()) return
    val dotColor = TelemoteTheme.colors.textSecondary
    Layout(
        content = {
            for ((title, url, tag) in items) {
                LinkButton(title, url, tag, enabled)
            }
            if (items.size == 2) {
                Box(Modifier.size(Tokens.Spacing.xs.dp).background(dotColor, CircleShape).clearAndSetSemantics {})
            }
        },
    ) { measurables, constraints ->
        val buttons = measurables.take(items.size)
        val dot = measurables.getOrNull(items.size)
        val gap = Tokens.Spacing.sm.dp.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val dotWidth = dot?.let { it.maxIntrinsicWidth(Constraints.Infinity) + 2 * gap } ?: 0
        val rowWidth = buttons.sumOf { it.maxIntrinsicWidth(Constraints.Infinity) } + dotWidth
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else rowWidth
        if (rowWidth <= width) {
            val placedButtons = buttons.map { it.measure(loose) }
            val placedDot = dot?.measure(loose)
            val height = placedButtons.maxOf { it.height }
            layout(width, height) {
                var x = (width - rowWidth) / 2
                placedButtons.forEachIndexed { index, button ->
                    button.placeRelative(x, (height - button.height) / 2)
                    x += button.width
                    if (index == 0 && placedDot != null) {
                        placedDot.placeRelative(x + gap, (height - placedDot.height) / 2)
                        x += placedDot.width + 2 * gap
                    }
                }
            }
        } else {
            val placedButtons = buttons.map { it.measure(loose) }
            layout(width, placedButtons.sumOf { it.height }) {
                var y = 0
                for (button in placedButtons) {
                    button.placeRelative((width - button.width) / 2, y)
                    y += button.height
                }
            }
        }
    }
}

/** A text link that opens [url] (a web page, or the mail app for support). */
@Composable
private fun LinkButton(title: String, url: String, tag: String, enabled: Boolean) {
    val uriHandler = LocalUriHandler.current
    TertiaryButton(
        text = title,
        onClick = {
            try {
                uriHandler.openUri(url)
            } catch (missing: ActivityNotFoundException) {
                // No app on this device opens the link: nothing to show it with.
            } catch (refused: IllegalArgumentException) {
                // Compose reports a link no app can open this way.
            }
        },
        enabled = enabled,
        modifier = Modifier.testTag(tag),
    )
}

@Composable
private fun CloseButton(enabled: Boolean, close: () -> Unit, modifier: Modifier = Modifier) {
    val colors = TelemoteTheme.colors
    val haptics = TelemoteTheme.haptics
    IconButton(
        onClick = {
            haptics.play(HapticPattern.KeyPress)
            close()
        },
        enabled = enabled,
        modifier = modifier
            .size(TelemoteSizes.minTouchTarget)
            .background(colors.surfaceElevated, CircleShape)
            // Drawn over the content's top end, but TalkBack reaches it first, as a toolbar's close button.
            .semantics { traversalIndex = -1f }
            .testTag(PaywallTags.CLOSE),
    ) {
        Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.paywall_action_close),
            tint = colors.textSecondary,
        )
    }
}

/** Plays the haptic of each outcome once, when the phase changes to it (not again after a rotation). */
@Composable
private fun PhaseFeedback(phase: PaywallModel.Phase) {
    val haptics = TelemoteTheme.haptics
    var shown by remember { mutableStateOf(phase) }
    LaunchedEffect(phase) {
        if (phase != shown) {
            shown = phase
            feedback(phase)?.let(haptics::play)
        }
    }
}

private fun feedback(phase: PaywallModel.Phase): HapticPattern? = when (phase) {
    is PaywallModel.Phase.Succeeded -> HapticPattern.Success
    PaywallModel.Phase.Pending -> HapticPattern.Warning
    is PaywallModel.Phase.Failed ->
        if (phase.failure == PaywallModel.Failure.NothingToRestore) HapticPattern.Warning else HapticPattern.Error
    else -> null
}

/** The widest the content gets on tablets and in landscape. */
private val READABLE_WIDTH = 560.dp

/** Below this height (a phone in landscape) the purchase section scrolls with the rest. */
private val COMPACT_HEIGHT = 480.dp

private val ICON_DIAMETER = 76.dp
private val ICON_SIZE = 36.dp
private const val ICON_BACKGROUND_ALPHA = 0.2f
private val SPINNER_SIZE = 16.dp
