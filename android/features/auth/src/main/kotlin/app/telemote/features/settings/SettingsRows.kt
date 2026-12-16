package app.telemote.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.LocalHaptics
import app.telemote.designsystem.TelemoteSizes
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.l10n.R

/** One row of a settings section. */
internal typealias SettingsRow = @Composable () -> Unit

/**
 * A group of rows on one card, with a header above it and an optional explanation below. The rows
 * are separated by hairlines.
 */
@Composable
internal fun SettingsSection(header: String?, footer: String?, rows: List<SettingsRow>, modifier: Modifier = Modifier) {
    val colors = TelemoteTheme.colors
    val shape = RoundedCornerShape(Tokens.Radius.lg.dp)
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp)) {
        if (header != null) {
            Text(
                text = header,
                style = Tokens.Typography.footnote.textStyle,
                color = colors.textSecondary,
                modifier = Modifier
                    .padding(horizontal = Tokens.Spacing.lg.dp)
                    .semantics { heading() },
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surface, shape),
        ) {
            rows.forEachIndexed { index, row ->
                if (index > 0) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = Tokens.Spacing.lg.dp),
                        thickness = 1.dp,
                        color = colors.separator,
                    )
                }
                row()
            }
        }
        if (footer != null) {
            Text(
                text = footer,
                style = Tokens.Typography.footnote.textStyle,
                color = colors.textSecondary,
                modifier = Modifier.padding(horizontal = Tokens.Spacing.lg.dp),
            )
        }
    }
}

/** A label and its value, such as the account's email address. The value can be selected and copied. */
@Composable
internal fun ValueRow(label: String, value: String, modifier: Modifier = Modifier, selectable: Boolean = false) {
    val colors = TelemoteTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = TelemoteSizes.minTouchTarget)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = Tokens.Spacing.lg.dp, vertical = Tokens.Spacing.md.dp),
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = Tokens.Typography.body.textStyle, color = colors.textPrimary)
        val shown: @Composable () -> Unit = {
            Text(
                text = value,
                style = Tokens.Typography.body.textStyle,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
        }
        Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
            if (selectable) SelectionContainer { shown() } else shown()
        }
    }
}

/**
 * A row that does something when tapped: its title in the accent color (the danger color when
 * [isDestructive]); [value] and a chevron for a row that opens a list or another screen.
 */
@Composable
internal fun ActionRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isDestructive: Boolean = false,
    value: String? = null,
    opensScreen: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = TelemoteTheme.colors
    val haptics = LocalHaptics.current
    val tint = when {
        isDestructive -> colors.danger
        opensScreen -> colors.textPrimary
        else -> colors.accent
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = TelemoteSizes.minTouchTarget)
            .clickable(enabled = enabled, role = Role.Button) {
                haptics.play(HapticPattern.KeyPress)
                onClick()
            }
            .padding(horizontal = Tokens.Spacing.lg.dp, vertical = Tokens.Spacing.md.dp),
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = Tokens.Typography.body.textStyle,
            color = tint,
            modifier = Modifier.weight(1f),
        )
        if (value != null) {
            Text(
                text = value,
                style = Tokens.Typography.body.textStyle,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (opensScreen) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(Tokens.Size.iconSmall.dp),
            )
        }
    }
}

/** A row with a switch; the whole row toggles it. */
@Composable
internal fun SwitchRow(title: String, isOn: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val colors = TelemoteTheme.colors
    val haptics = LocalHaptics.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = TelemoteSizes.minTouchTarget)
            .toggleable(value = isOn, role = Role.Switch) { value ->
                haptics.play(HapticPattern.Selection)
                onChange(value)
            }
            .padding(horizontal = Tokens.Spacing.lg.dp, vertical = Tokens.Spacing.sm.dp),
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = Tokens.Typography.body.textStyle,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = isOn,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedTrackColor = colors.accent,
                checkedThumbColor = colors.onAccent,
                uncheckedBorderColor = colors.separator,
            ),
        )
    }
}

/** The arrow at the top of a settings screen that goes back. */
@Composable
internal fun BackArrow(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val haptics = LocalHaptics.current
    IconButton(
        onClick = {
            haptics.play(HapticPattern.KeyPress)
            onBack()
        },
        modifier = modifier,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.settings_android_back),
            tint = TelemoteTheme.colors.textPrimary,
        )
    }
}
