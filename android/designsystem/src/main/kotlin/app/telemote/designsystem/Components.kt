package app.telemote.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.generated.Tokens

/**
 * A titled action in a toast or a status chip ("Get Help", "Turn On"). For a close button, [title]
 * is the TalkBack label.
 */
@Immutable
class LabeledAction(val title: String, val handler: () -> Unit)

// MARK: - Card

/** How a card is filled. */
enum class CardStyle {
    /** The `surface` color: lists, settings, explanations. */
    Solid,

    /** The elevated surface with a hairline: panels floating over rich content (glass on iOS). */
    Elevated,
}

/** A rounded panel that groups related content. Content starts at the leading edge (it mirrors in Arabic). */
@Composable
fun TelemoteCard(
    modifier: Modifier = Modifier,
    style: CardStyle = CardStyle.Solid,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = TelemoteTheme.colors
    val shape = RoundedCornerShape(Tokens.Radius.lg.dp)
    val filled = when (style) {
        CardStyle.Solid -> modifier.background(colors.surface, shape)
        CardStyle.Elevated -> modifier.background(colors.surfaceElevated, shape).border(0.5.dp, colors.separator, shape)
    }
    Column(modifier = filled.fillMaxWidth().padding(Tokens.Spacing.lg.dp), content = content)
}

// MARK: - Inline toast

/** The tone of an inline toast. */
enum class ToastStyle {
    Error,
    Warning,
    Info,
    Success,
    ;

    val icon: ImageVector
        get() = when (this) {
            Error -> Icons.Rounded.Error
            Warning -> Icons.Rounded.Warning
            Info -> Icons.Rounded.Info
            Success -> Icons.Rounded.CheckCircle
        }

    /** The haptic a toast of this tone plays when it appears; none for information. */
    val haptic: HapticPattern?
        get() = when (this) {
            Error -> HapticPattern.Error
            Warning -> HapticPattern.Warning
            Info -> null
            Success -> HapticPattern.Success
        }

    fun tint(colors: TelemoteColors): Color =
        when (this) {
            Error -> colors.danger
            Warning -> colors.warning
            Info -> colors.accent
            Success -> colors.success
        }
}

/**
 * A short message shown inline over the content, never a system dialog: an icon, the message, an
 * optional action and an optional close button. TalkBack announces it when it appears (a live
 * region). It plays its tone's haptic when it appears ([ToastStyle.haptic]); a screen that plays
 * one per failure itself passes `playsHaptic = false`.
 *
 * @param action an optional button under the message, such as "Get Help". Its text lines up with
 *   the message (the right edge in Arabic).
 * @param dismiss an optional close button; its title is the TalkBack label ("Dismiss").
 */
@Composable
fun InlineToast(
    style: ToastStyle,
    message: String,
    modifier: Modifier = Modifier,
    action: LabeledAction? = null,
    dismiss: LabeledAction? = null,
    playsHaptic: Boolean = true,
) {
    val colors = TelemoteTheme.colors
    val haptics = LocalHaptics.current
    val tint = style.tint(colors)
    if (playsHaptic) {
        LaunchedEffect(Unit) { style.haptic?.let(haptics::play) }
    }
    val shape = RoundedCornerShape(Tokens.Radius.lg.dp)
    Row(
        modifier = modifier
            .shadow(8.dp, shape, clip = false, ambientColor = colors.shadow, spotColor = colors.shadow)
            .background(colors.surfaceElevated, shape)
            .border(1.dp, tint.copy(alpha = 0.45f), shape)
            .padding(
                start = Tokens.Spacing.lg.dp,
                end = if (dismiss == null) Tokens.Spacing.lg.dp else Tokens.Spacing.xs.dp,
                top = Tokens.Spacing.md.dp,
                bottom = Tokens.Spacing.md.dp,
            )
            .semantics {
                liveRegion = if (style == ToastStyle.Error) LiveRegionMode.Assertive else LiveRegionMode.Polite
            },
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = style.icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.padding(top = 1.dp).size(Tokens.Size.iconSmall.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xxs.dp)) {
            Text(text = message, style = Tokens.Typography.callout.textStyle, color = colors.textPrimary)
            if (action != null) {
                TertiaryButton(
                    text = action.title,
                    onClick = action.handler,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.alignedWithText().testTag("toast.action"),
                )
            }
        }
        if (dismiss != null) {
            Box(
                modifier = Modifier
                    .size(TelemoteSizes.minTouchTarget)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = dismiss.handler)
                    .semantics { contentDescription = dismiss.title }
                    .testTag("toast.dismiss"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(Tokens.Size.iconSmall.dp),
                )
            }
        }
    }
}

// MARK: - Status chip

/** What a status chip's indicator says. */
enum class StatusTone {
    /** Working (connected): a success dot. */
    Positive,

    /** In progress (connecting): a small spinner. */
    Progress,

    /** Needs attention (reconnecting, limited mode): a warning dot. */
    Attention,

    /** Failed: a danger dot. */
    Critical,

    /** Off or idle (asleep, not connected): a neutral dot. */
    Inactive,
    ;

    fun dotColor(colors: TelemoteColors): Color =
        when (this) {
            Positive -> colors.success
            Progress -> colors.accent
            Attention -> colors.warning
            Critical -> colors.danger
            Inactive -> colors.textSecondary
        }
}

/**
 * A compact capsule with a status ("Connected") and an optional action ("Turn On"). Without an
 * action TalkBack reads it as one element; with one, the action is a button of its own.
 */
@Composable
fun StatusChip(
    title: String,
    tone: StatusTone,
    modifier: Modifier = Modifier,
    action: LabeledAction? = null,
) {
    val colors = TelemoteTheme.colors
    val capsule = RoundedCornerShape(percent = 50)
    val grouping = if (action == null) Modifier.semantics(mergeDescendants = true) {} else Modifier
    Row(
        modifier = modifier
            .heightIn(min = if (action == null) CHIP_HEIGHT.dp else TelemoteSizes.minTouchTarget)
            .shadow(2.dp, capsule, clip = false, ambientColor = colors.shadow, spotColor = colors.shadow)
            .background(colors.surfaceElevated, capsule)
            .border(0.5.dp, colors.separator, capsule)
            .padding(horizontal = Tokens.Spacing.md.dp)
            .then(grouping),
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusIndicator(tone, colors)
        Text(
            text = title,
            style = Tokens.Typography.caption.textStyle,
            color = colors.textPrimary,
            maxLines = 2,
        )
        if (action != null) {
            Box(
                Modifier
                    .width(1.dp)
                    .height(16.dp)
                    .background(colors.separator)
                    .clearAndSetSemantics {},
            )
            Box(
                modifier = Modifier
                    .heightIn(min = TelemoteSizes.minTouchTarget)
                    .clickable(role = Role.Button, onClick = action.handler)
                    .testTag("statusChip.action"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = action.title,
                    style = Tokens.Typography.caption.textStyle.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.accent,
                )
            }
        }
    }
}

@Composable
private fun StatusIndicator(tone: StatusTone, colors: TelemoteColors) {
    if (tone == StatusTone.Progress) {
        CircularProgressIndicator(
            modifier = Modifier.size(12.dp).clearAndSetSemantics {},
            color = tone.dotColor(colors),
            strokeWidth = 2.dp,
        )
    } else {
        Box(
            Modifier
                .size(8.dp)
                .background(tone.dotColor(colors), CircleShape)
                .clearAndSetSemantics {},
        )
    }
}

private const val CHIP_HEIGHT = 32.0

// MARK: - Loading state

/** A centered loading indicator with an optional message, for screens and panels that are loading. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LoadingState(message: String?, modifier: Modifier = Modifier) {
    val colors = TelemoteTheme.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(Tokens.Spacing.xl.dp)
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LoadingIndicator(color = colors.accent)
        if (message != null) {
            Text(
                text = message,
                style = Tokens.Typography.callout.textStyle,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
