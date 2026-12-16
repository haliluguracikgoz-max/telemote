// Ported from RemoteHeader in ios/App/Features/Remote/RemoteScreen.swift and RemoteSourceKey in
// RemoteSourceViews.swift.
package app.telemote.features.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.telemote.core.RemoteKey
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.LabeledAction
import app.telemote.designsystem.RemoteButton
import app.telemote.designsystem.RemoteControlAction
import app.telemote.designsystem.RemoteKeyProminence
import app.telemote.designsystem.StatusChip
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.isAccessibilityFontScale
import app.telemote.designsystem.textStyle
import app.telemote.l10n.R as L10n

/**
 * The chip that says how the connection is doing (with its button, while the controls are shown),
 * the Source key (#27) and the power key. At the largest font sizes the chip takes a line of its own,
 * above the keys.
 */
@Composable
internal fun RemoteHeader(viewModel: RemoteViewModel, state: RemoteScreenState, keySize: Dp) {
    val hasKeys = state.sourceButton != null || state.powerButton != null
    if (isAccessibilityFontScale) {
        // At these sizes the chip's words and the Source key's do not fit on one line: on two lines
        // neither is cut short. The remote scrolls at these sizes anyway.
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp)) {
            ConnectionStatus(viewModel, state)
            if (hasKeys) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HeaderKeys(viewModel, state, keySize)
                }
            }
        }
    } else {
        Row(
            Modifier.fillMaxWidth().heightIn(min = keySize),
            horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                ConnectionStatus(viewModel, state)
            }
            HeaderKeys(viewModel, state, keySize)
        }
    }
}

/** A panel offers its own buttons: the chip keeps its button only while the controls show. */
@Composable
private fun ConnectionStatus(viewModel: RemoteViewModel, state: RemoteScreenState) {
    val chip = state.chip
    val action = chip.action?.takeIf { state.panel == null }?.let { chipAction ->
        LabeledAction(stringResource(chipAction.title)) { viewModel.performChipAction() }
    }
    StatusChip(
        title = stringResource(chip.status.title),
        tone = chip.tone.statusTone,
        modifier = Modifier.testTag("remote.status"),
        action = action,
    )
}

@Composable
private fun HeaderKeys(viewModel: RemoteViewModel, state: RemoteScreenState, keySize: Dp) {
    state.sourceButton?.let { source -> RemoteSourceKey(viewModel, source, keySize) }
    state.powerButton?.let { power ->
        val label = when (power) {
            is PowerButton.Key -> power.key.label ?: L10n.string.remote_key_power
            PowerButton.Wake -> L10n.string.remote_key_wake
        }
        RemoteButton(
            icon = RemoteKey.Power.icon,
            action = RemoteControlAction(
                label = stringResource(label),
                identifier = "remote.power",
                haptic = HapticPattern.FirmPress,
                onActivate = { viewModel.activatePowerButton() },
            ),
            modifier = Modifier.size(keySize),
            prominence = RemoteKeyProminence.Destructive,
        )
    }
}

/**
 * The Source key (#27), beside the power key as on a TV remote. It sends the TV's own Source key and
 * the remote stays as it is (what the TV shows then is up to the TV), or it opens the list of the
 * TV's inputs. It follows the reading direction: a source has no physical direction. TalkBack reads
 * its visible word and what a double tap does.
 */
@Composable
private fun RemoteSourceKey(viewModel: RemoteViewModel, source: SourceButton, keySize: Dp) {
    val clickLabel = stringResource(
        if (source.listsInputs) L10n.string.remote_android_source_list_action else L10n.string.remote_android_source_key_action,
    )
    RemoteButton(
        action = RemoteControlAction(
            identifier = "remote.source",
            clickLabel = clickLabel,
            onActivate = { viewModel.activateSourceButton() },
        ),
        modifier = Modifier.height(keySize).widthIn(min = keySize * SOURCE_KEY_MINIMUM_WIDTH),
        shape = RoundedCornerShape(percent = 50),
    ) {
        Row(
            Modifier.padding(horizontal = Tokens.Spacing.lg.dp),
            horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.xs.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(RemoteKey.Input.icon, contentDescription = null, modifier = Modifier.size(Tokens.Size.iconSmall.dp))
            Text(
                text = stringResource(L10n.string.remote_key_source),
                style = Tokens.Typography.subheadline.textStyle.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The Source key is at least this many keys wide, so its word fits. */
private const val SOURCE_KEY_MINIMUM_WIDTH = 1.5f
