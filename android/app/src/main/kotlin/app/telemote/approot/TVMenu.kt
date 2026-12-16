package app.telemote.approot

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.telemote.core.TVDevice
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.LocalHaptics
import app.telemote.designsystem.TelemoteSizes
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.l10n.R

/**
 * The remote's title (a port of the iOS `TVMenu`): the active TV's name, which opens a menu with the
 * saved TVs to switch to and Add a TV. TV names are the user's or the TV's own, shown as they are.
 */
@Composable
internal fun TVMenu(
    current: TVDevice,
    savedTVs: List<TVDevice>,
    select: (TVDevice) -> Unit,
    addTV: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isExpanded by remember { mutableStateOf(false) }
    val haptics = LocalHaptics.current
    val colors = TelemoteTheme.colors
    Box(modifier) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(Tokens.Radius.md.dp))
                .clickable(role = Role.DropdownList) {
                    haptics.play(HapticPattern.Selection)
                    isExpanded = true
                }
                .heightIn(min = TelemoteSizes.minTouchTarget)
                .padding(horizontal = Tokens.Spacing.sm.dp),
            horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.xs.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = current.displayName,
                style = Tokens.Typography.headline.textStyle,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = colors.textPrimary)
        }
        DropdownMenu(expanded = isExpanded, onDismissRequest = { isExpanded = false }) {
            Text(
                text = stringResource(R.string.app_tv_menu_title),
                style = Tokens.Typography.footnote.textStyle,
                color = colors.textSecondary,
                modifier = Modifier
                    .padding(horizontal = Tokens.Spacing.lg.dp, vertical = Tokens.Spacing.sm.dp)
                    .semantics { heading() },
            )
            savedTVs.forEach { tv ->
                val isCurrent = tv.id == current.id
                DropdownMenuItem(
                    text = { Text(tv.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = {
                        haptics.play(HapticPattern.Selection)
                        isExpanded = false
                        select(tv)
                    },
                    trailingIcon = if (isCurrent) {
                        { Icon(Icons.Rounded.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    modifier = Modifier.semantics { selected = isCurrent },
                )
            }
            HorizontalDivider(color = colors.separator)
            DropdownMenuItem(
                text = { Text(stringResource(R.string.app_tv_menu_add)) },
                onClick = {
                    haptics.play(HapticPattern.KeyPress)
                    isExpanded = false
                    addTV()
                },
                leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                modifier = Modifier.testTag(AppTags.TV_MENU_ADD),
            )
        }
    }
}
