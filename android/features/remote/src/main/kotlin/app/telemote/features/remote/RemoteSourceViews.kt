// Ported from ios/App/Features/Remote/RemoteSourceViews.swift: the list of the TV's inputs (#27).
package app.telemote.features.remote

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.telemote.core.TVInput
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.LoadingState
import app.telemote.designsystem.LocalHaptics
import app.telemote.designsystem.SecondaryButton
import app.telemote.designsystem.TelemoteSizes
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.TertiaryButton
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.isAccessibilityFontScale
import app.telemote.designsystem.textStyle
import app.telemote.l10n.R as L10n

/**
 * Shows the list of the TV's inputs as a bottom sheet while the view model has one open. The user's
 * swipe down closes the list in the view model; the view model closes it itself after a choice or
 * when the TV can no longer be reached, and the sheet then slides away showing the list as it was.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RemoteSourceSheet(viewModel: RemoteViewModel, state: RemoteScreenState) {
    val picker = state.inputPicker
    // At the largest font sizes the list opens at full height: half a sheet would show too little.
    val stops = if (isAccessibilityFontScale) FULL_HEIGHT_ONLY else HALF_AND_FULL_HEIGHT
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, stops)
    var presented by remember { mutableStateOf(picker) }
    LaunchedEffect(picker) {
        if (picker != null) {
            presented = picker
        } else if (presented != null) {
            sheetState.hide()
            presented = null
        }
    }
    val shown = picker ?: presented ?: return
    ModalBottomSheet(
        onDismissRequest = { viewModel.closeSourceList() },
        sheetState = sheetState,
    ) {
        InputPickerSheet(viewModel, state, shown)
    }
}

/**
 * The TV's inputs, by the names the TV gives them: choosing one switches the TV to it. While the list
 * loads, cannot be loaded or is empty, it says so. A TV with its own Source key also offers to press
 * that key instead.
 */
@Composable
private fun InputPickerSheet(viewModel: RemoteViewModel, state: RemoteScreenState, picker: InputPicker) {
    val colors = TelemoteTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(bottom = Tokens.Spacing.lg.dp)
            .testTag("remote.source.list"),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = Tokens.Spacing.lg.dp, end = Tokens.Spacing.sm.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(L10n.string.remote_source_title),
                style = Tokens.Typography.headline.textStyle,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            TertiaryButton(
                text = stringResource(L10n.string.remote_source_close),
                onClick = { viewModel.closeSourceList() },
                modifier = Modifier.testTag("remote.source.close"),
            )
        }
        when (val content = picker.content) {
            InputPicker.Content.Loading -> Box(
                Modifier.fillMaxWidth().height(LOADING_HEIGHT).testTag("remote.source.loading"),
            ) {
                LoadingState(stringResource(L10n.string.remote_source_loading))
            }
            is InputPicker.Content.Inputs ->
                if (content.inputs.isEmpty()) {
                    Unavailable(viewModel, title = L10n.string.remote_source_empty, message = null)
                } else {
                    for (input in content.inputs) {
                        InputRow(viewModel, input, isCurrent = state.isCurrent(input))
                    }
                }
            is InputPicker.Content.Failed ->
                Unavailable(viewModel, title = L10n.string.remote_source_failed, message = explanation(content.issue))
        }
        if (picker.offersSourceKey) {
            HorizontalDivider(
                Modifier.padding(vertical = Tokens.Spacing.sm.dp, horizontal = Tokens.Spacing.lg.dp),
                color = colors.separator,
            )
            SourceKeyRow(viewModel)
        }
    }
}

/**
 * What the list says under "Couldn't Get the Sources": the issue's message, except when the TV
 * refused, whose message speaks of a button the TV does not support.
 */
private fun explanation(issue: RemoteIssue): Int? = if (issue == RemoteIssue.Unsupported) null else issue.message

/** An input, with a check mark (and TalkBack's "selected") when the TV shows it now. */
@Composable
private fun InputRow(viewModel: RemoteViewModel, input: TVInput, isCurrent: Boolean) {
    val colors = TelemoteTheme.colors
    val haptics = LocalHaptics.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ROW_HEIGHT)
            .clickable(
                onClickLabel = stringResource(L10n.string.remote_android_input_action),
                role = Role.Button,
            ) {
                haptics.play(HapticPattern.Selection)
                viewModel.chooseInput(input)
            }
            .semantics { selected = isCurrent }
            .padding(horizontal = Tokens.Spacing.lg.dp)
            .testTag("remote.source.input.${input.id}"),
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The TV's own name for the input, such as "HDMI 1" or "PlayStation": TV data.
        Text(
            text = input.name,
            style = Tokens.Typography.body.textStyle,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        if (isCurrent) {
            Icon(Icons.Rounded.Check, contentDescription = null, tint = colors.accent)
        }
    }
}

/** Presses the TV's own Source key; what the TV shows then is up to the TV. */
@Composable
private fun SourceKeyRow(viewModel: RemoteViewModel) {
    val colors = TelemoteTheme.colors
    val haptics = LocalHaptics.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ROW_HEIGHT)
            .clickable(
                onClickLabel = stringResource(L10n.string.remote_android_source_key_action),
                role = Role.Button,
            ) {
                haptics.play(HapticPattern.KeyPress)
                viewModel.useTvSourceKey()
            }
            .padding(horizontal = Tokens.Spacing.lg.dp)
            .testTag("remote.source.menu"),
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Tv, contentDescription = null, tint = colors.accent, modifier = Modifier.size(Tokens.Size.iconSmall.dp))
        Text(
            text = stringResource(L10n.string.remote_source_tv_key),
            style = Tokens.Typography.body.textStyle,
            color = colors.textPrimary,
        )
    }
}

/** Why there is nothing to choose, with Try Again. TalkBack announces it when it appears. */
@Composable
private fun Unavailable(viewModel: RemoteViewModel, title: Int, message: Int?) {
    val colors = TelemoteTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Tokens.Spacing.lg.dp, vertical = Tokens.Spacing.lg.dp),
        verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(title),
                style = Tokens.Typography.headline.textStyle,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            message?.let {
                Text(
                    text = stringResource(it),
                    style = Tokens.Typography.subheadline.textStyle,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
        SecondaryButton(
            text = stringResource(L10n.string.remote_source_retry),
            onClick = { viewModel.reloadInputs() },
            modifier = Modifier.testTag("remote.source.retry"),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
private val FULL_HEIGHT_ONLY = setOf(SheetValue.Hidden, SheetValue.Expanded)

@OptIn(ExperimentalMaterial3Api::class)
private val HALF_AND_FULL_HEIGHT = setOf(SheetValue.Hidden, SheetValue.PartiallyExpanded, SheetValue.Expanded)

private val ROW_HEIGHT = TelemoteSizes.minTouchTarget + Tokens.Spacing.sm.dp
private val LOADING_HEIGHT = 200.dp
