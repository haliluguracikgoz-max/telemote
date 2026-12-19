package app.telemote.features.onboarding.discovery

import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.LocalHaptics
import app.telemote.designsystem.TelemoteColors
import app.telemote.designsystem.TelemoteSizes
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.features.onboarding.SymbolRow
import app.telemote.l10n.R

/**
 * A tappable card: a symbol, lines of text and a forward chevron (it mirrors in Arabic), read by
 * TalkBack as one button. A press plays [haptic], shows the ripple and shrinks the card slightly.
 */
@Composable
internal fun DiscoveryCard(
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    haptic: HapticPattern = HapticPattern.KeyPress,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = TelemoteTheme.colors
    val haptics = LocalHaptics.current
    val shape = RoundedCornerShape(Tokens.Radius.lg.dp)
    val interaction = remember { MutableInteractionSource() }
    val isPressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (isPressed) PRESSED_SCALE else 1f, label = "card press")
    Row(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(colors.surface)
            .discoveryCardBorder(colors)
            .clickable(interactionSource = interaction, indication = ripple(), role = Role.Button) {
                haptics.play(haptic)
                onClick()
            }
            .heightIn(min = TelemoteSizes.minTouchTarget)
            .padding(Tokens.Spacing.lg.dp),
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SymbolRow(
            symbol = { DiscoveryCardSymbol(icon, tint = colors.accent) },
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            text = content,
        )
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(CHEVRON),
        )
    }
}

/** The hairline around every card of the list. */
internal fun Modifier.discoveryCardBorder(colors: TelemoteColors): Modifier =
    border(CARD_BORDER, colors.separator.copy(alpha = CARD_BORDER_ALPHA), RoundedCornerShape(Tokens.Radius.lg.dp))

/** A symbol in a tinted square, in front of a card's text. Decorative. */
@Composable
internal fun DiscoveryCardSymbol(icon: ImageVector, tint: Color) {
    Box(
        modifier = Modifier
            .size(CARD_SYMBOL)
            .background(tint.copy(alpha = CARD_SYMBOL_ALPHA), RoundedCornerShape(Tokens.Radius.md.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(CARD_ICON))
    }
}

/** The short line under a TV's name and brand, with a small symbol. */
@Composable
internal fun DiscoveryCardNote(icon: ImageVector, tint: Color, text: String, textColor: Color = tint) {
    Row(
        modifier = Modifier.padding(top = Tokens.Spacing.xxs.dp),
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.xs.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(NOTE_ICON))
        Text(text = text, style = Tokens.Typography.footnote.textStyle, color = textColor)
    }
}

/**
 * One TV in the discovery list: its name, brand and model as the TV reports them (plain text, never
 * a logo) and what connecting will ask of the user.
 */
@Composable
internal fun DiscoveredTVRow(tv: DiscoveredTV, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = TelemoteTheme.colors
    DiscoveryCard(icon = Icons.Rounded.Tv, onClick = onClick, modifier = modifier, haptic = HapticPattern.Selection) {
        Text(text = tv.name, style = Tokens.Typography.headline.textStyle, color = colors.textPrimary)
        tv.details?.let { details ->
            Text(text = details, style = Tokens.Typography.subheadline.textStyle, color = colors.textSecondary)
        }
        tv.hint?.let { hint ->
            DiscoveryCardNote(icon = hint.icon, tint = colors.accent, text = stringResource(hint.message))
        }
    }
}

/** Brand and model, both data from the TV, side by side; null when the TV reported neither. */
internal val DiscoveredTV.details: String?
    get() = listOfNotNull(brand, model).takeIf { it.isNotEmpty() }?.joinToString(" · ")

/** The short line under a TV's name. */
@get:StringRes
internal val PairingHint.message: Int
    get() = when (this) {
        PairingHint.ConfirmOnTv -> R.string.discovery_hint_confirm_on_tv
        PairingHint.CodeOnTv -> R.string.discovery_hint_code_on_tv
        PairingHint.NoPairing -> R.string.discovery_hint_no_pairing
    }

internal val PairingHint.icon: ImageVector
    get() = when (this) {
        PairingHint.ConfirmOnTv -> Icons.Rounded.CheckCircle
        PairingHint.CodeOnTv -> Icons.Rounded.Pin
        PairingHint.NoPairing -> Icons.Rounded.Bolt
    }

private const val PRESSED_SCALE = 0.98f
private val CARD_BORDER = 0.5.dp
private const val CARD_BORDER_ALPHA = 0.6f
private val CARD_SYMBOL = 44.dp
private const val CARD_SYMBOL_ALPHA = 0.12f
private val CARD_ICON = 24.dp
private val CHEVRON = 20.dp
private val NOTE_ICON = 16.dp
