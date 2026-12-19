// Ported from ios/App/Features/Remote/RemotePanelView.swift.
package app.telemote.features.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.LoadingState
import app.telemote.designsystem.PrimaryButton
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.TertiaryButton
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.l10n.R as L10n

/**
 * What the remote shows in place of its controls while they cannot be used: a spinner while it
 * connects for the first time, or why the TV cannot be used, with the next step (turn it on,
 * restart it, try again, pair again, get help).
 *
 * A long text can need more height than the remote leaves it, above all in landscape: the panel
 * [scrolls] then, where the remote around it does not.
 */
@Composable
internal fun RemotePanelView(viewModel: RemoteViewModel, state: RemoteScreenState, panel: RemotePanel, scrolls: Boolean) {
    if (panel == RemotePanel.Connecting) {
        Box(Modifier.fillMaxWidth().heightIn(min = CONNECTING_HEIGHT).testTag("remote.panel")) {
            LoadingState(stringResource(L10n.string.remote_panel_connecting, state.device.displayName))
        }
        return
    }
    val scroll = rememberScrollState()
    Box(
        // Off while the panel fits: buttons in a scroll container wait a moment before they show a press.
        Modifier
            .fillMaxWidth()
            .then(if (scrolls) Modifier.verticalScroll(scroll, enabled = scroll.maxValue > 0) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Explanation(viewModel, state, panel)
    }
}

/** Why the TV cannot be used, then the next step. */
@Composable
private fun Explanation(viewModel: RemoteViewModel, state: RemoteScreenState, panel: RemotePanel) {
    val colors = TelemoteTheme.colors
    Column(
        Modifier
            .widthIn(max = PANEL_MAX_WIDTH)
            .padding(horizontal = Tokens.Spacing.lg.dp)
            .testTag("remote.panel"),
        verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.lg.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(panel.icon, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(PANEL_ICON_SIZE))
        Column(
            verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            panel.title?.let { title ->
                Text(
                    text = stringResource(title),
                    style = Tokens.Typography.title2.textStyle,
                    color = colors.textPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() },
                )
            }
            panel.message?.let { message ->
                // Beside this panel no toast says that Try Again failed, so TalkBack reads the panel's text:
                // it reads a live region that appears, and one that turns on (the panel may stay during the
                // attempt).
                val isAnnounced = panel == RemotePanel.Unreachable && !state.isBusy
                Text(
                    text = stringResource(message),
                    style = Tokens.Typography.body.textStyle,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = if (isAnnounced) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
                )
            }
        }
        if (panel.action != null || panel.offersHelp) {
            Column(
                Modifier.padding(top = Tokens.Spacing.sm.dp),
                verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                panel.action?.let { action ->
                    PrimaryButton(
                        text = stringResource(action.panelTitle),
                        onClick = { viewModel.performPanelAction() },
                        modifier = Modifier.testTag("remote.panel.action"),
                        enabled = !state.isBusy,
                        isLoading = state.isBusy,
                    )
                }
                if (panel.offersHelp) {
                    TertiaryButton(
                        text = stringResource(L10n.string.remote_action_troubleshoot),
                        onClick = { viewModel.troubleshoot() },
                        modifier = Modifier.testTag("remote.panel.help"),
                    )
                }
            }
        }
    }
}

private val PANEL_MAX_WIDTH = 440.dp
private val PANEL_ICON_SIZE = 40.dp
private val CONNECTING_HEIGHT = 200.dp
