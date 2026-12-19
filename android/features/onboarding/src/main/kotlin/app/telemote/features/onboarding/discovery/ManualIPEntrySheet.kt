package app.telemote.features.onboarding.discovery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.InlineToast
import app.telemote.designsystem.LabeledAction
import app.telemote.designsystem.LocalHaptics
import app.telemote.designsystem.PrimaryButton
import app.telemote.designsystem.TelemoteCard
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.TertiaryButton
import app.telemote.designsystem.ToastStyle
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.features.onboarding.OnboardingLayout
import app.telemote.l10n.R
import kotlinx.coroutines.launch

/**
 * Shows manual IP entry as a bottom sheet while [DiscoveryListViewModel.isManualEntryPresented] is
 * true. Cancel, a swipe down, Back or a tap outside close it; when the view model closes it (a TV
 * answered, or help was asked) the sheet slides away first, and the hand-off runs once it is gone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ManualEntrySheetHost(viewModel: DiscoveryListViewModel) {
    val isPresented by viewModel.isManualEntryPresented.collectAsStateWithLifecycle()
    var isShown by remember { mutableStateOf(false) }
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = SHEET_VALUES)
    val scope = rememberCoroutineScope()
    LaunchedEffect(isPresented) {
        if (isPresented) {
            isShown = true
        } else {
            if (isShown) {
                sheetState.hide()
                isShown = false
            }
            // Runs a pending hand-off, also one that arrived while the screen was being recreated.
            viewModel.manualEntryDismissed()
        }
    }
    if (isShown) {
        ModalBottomSheet(
            onDismissRequest = {
                isShown = false
                viewModel.manualEntryDismissed()
            },
            sheetState = sheetState,
            containerColor = TelemoteTheme.colors.background,
        ) {
            ManualIPEntryContent(
                controller = viewModel.manualEntry,
                onCancel = {
                    scope.launch { sheetState.hide() }.invokeOnCompletion {
                        isShown = false
                        viewModel.manualEntryDismissed()
                    }
                },
            )
        }
    }
}

/** Fully open or gone: the form is short, so it never stops halfway. */
@OptIn(ExperimentalMaterial3Api::class)
private val SHEET_VALUES = setOf(SheetValue.Hidden, SheetValue.Expanded)

/**
 * Manual IP entry: the user types the TV's address and the app asks that address which TV it is,
 * so nobody has to pick a brand. A supported TV closes the sheet and pairing starts; a failed check
 * offers help.
 */
@Composable
internal fun ManualIPEntryContent(
    controller: ManualEntryController,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = TelemoteTheme.colors
    val haptics = LocalHaptics.current
    val check by controller.check.collectAsStateWithLifecycle()
    val text = controller.text
    val status = check.visibleStatus(text)
    val isChecking = check.isChecking
    val canSubmit = !isChecking && ManualHostParser.normalized(text).isNotEmpty()
    val issue = (status as? ManualEntryStatus.Invalid)?.error?.let { manualHostErrorMessage(it) }
    val focusRequester = remember { FocusRequester() }
    val submit = {
        if (canSubmit) {
            controller.submit()
        }
    }

    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    StatusHaptics(status) { pattern -> haptics.play(pattern) }

    Column(
        modifier = modifier
            .widthIn(max = OnboardingLayout.contentWidth)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = Tokens.Spacing.xl.dp, end = Tokens.Spacing.xl.dp, bottom = Tokens.Spacing.xl.dp),
        verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.lg.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.discovery_manual_title),
                style = Tokens.Typography.headline.textStyle,
                color = colors.textPrimary,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            TertiaryButton(
                text = stringResource(R.string.discovery_manual_cancel),
                onClick = onCancel,
                modifier = Modifier.testTag("discovery.manual.cancel"),
            )
        }
        OutlinedTextField(
            value = text,
            onValueChange = { controller.text = it },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                .testTag("discovery.manual.field"),
            enabled = !isChecking,
            textStyle = Tokens.Typography.body.textStyle.copy(fontFeatureSettings = "tnum"),
            label = { Text(stringResource(R.string.discovery_manual_field_label)) },
            // The example address is data, the same in every language.
            placeholder = { Text(ManualHostParser.EXAMPLE) },
            supportingText = {
                if (issue != null) {
                    Text(
                        text = issue,
                        modifier = Modifier
                            .semantics { liveRegion = LiveRegionMode.Assertive }
                            .testTag("discovery.manual.issue"),
                    )
                } else {
                    Text(stringResource(R.string.discovery_manual_footer, ManualHostParser.EXAMPLE))
                }
            },
            isError = issue != null,
            singleLine = true,
            // The number pad types the language's decimal separator, which the parser accepts.
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Decimal,
                imeAction = ImeAction.Go,
                autoCorrectEnabled = false,
            ),
            keyboardActions = KeyboardActions(
                onGo = {
                    if (canSubmit) haptics.play(HapticPattern.FirmPress)
                    submit()
                },
            ),
            shape = RoundedCornerShape(Tokens.Radius.md.dp),
        )
        CheckStatus(status = status, onHelp = controller::needHelpTapped)
        PrimaryButton(
            text = stringResource(R.string.discovery_manual_connect),
            onClick = submit,
            enabled = canSubmit,
            isLoading = isChecking,
            modifier = Modifier.testTag("discovery.manual.connect"),
        )
    }
}

/** The check of the typed address: in progress, or what it found. */
@Composable
private fun CheckStatus(status: ManualEntryStatus, onHelp: () -> Unit) {
    val colors = TelemoteTheme.colors
    val help = LabeledAction(stringResource(R.string.discovery_action_help), onHelp)
    when (status) {
        is ManualEntryStatus.Checking -> Row(
            modifier = Modifier
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                .testTag("discovery.manual.checking"),
            horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(PROGRESS_SIZE),
                color = colors.accent,
                strokeWidth = PROGRESS_STROKE,
            )
            Text(
                text = stringResource(R.string.discovery_manual_checking, status.address),
                style = Tokens.Typography.callout.textStyle,
                color = colors.textSecondary,
            )
        }
        is ManualEntryStatus.Found -> InlineToast(
            style = ToastStyle.Success,
            message = stringResource(R.string.discovery_manual_found),
            playsHaptic = false,
            modifier = Modifier.testTag("discovery.manual.found"),
        )
        is ManualEntryStatus.NotFound -> InlineToast(
            style = ToastStyle.Warning,
            message = stringResource(R.string.discovery_manual_not_found, status.address),
            action = help,
            playsHaptic = false,
            modifier = Modifier.testTag("discovery.manual.notFound"),
        )
        is ManualEntryStatus.NotResponding -> Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp)) {
            InlineToast(
                style = ToastStyle.Warning,
                message = stringResource(R.string.discovery_manual_not_responding, status.address),
                action = help,
                playsHaptic = false,
                modifier = Modifier.testTag("discovery.manual.notResponding"),
            )
            TelemoteCard(modifier = Modifier.testTag("discovery.manual.restartSteps")) {
                RestartTVSteps(waitStep = R.string.discovery_manual_step_try_again)
            }
        }
        is ManualEntryStatus.Unsupported -> InlineToast(
            style = ToastStyle.Warning,
            message = stringResource(R.string.discovery_manual_unsupported, status.address),
            action = help,
            playsHaptic = false,
            modifier = Modifier.testTag("discovery.manual.unsupported"),
        )
        ManualEntryStatus.Editing, is ManualEntryStatus.Invalid -> Unit
    }
}

/**
 * One haptic per outcome, as the outcome appears: an error for an address that cannot be used or a
 * check that failed, success for a TV that answered. Nothing replays when the screen is recreated.
 */
@Composable
private fun StatusHaptics(status: ManualEntryStatus, play: (HapticPattern) -> Unit) {
    var shown by remember { mutableStateOf(status) }
    LaunchedEffect(status) {
        if (status == shown) return@LaunchedEffect
        val previous = shown
        shown = status
        when (status) {
            is ManualEntryStatus.Invalid, is ManualEntryStatus.NotFound, is ManualEntryStatus.Unsupported ->
                play(HapticPattern.Error)
            // A better explanation for a check that already failed is no new failure.
            is ManualEntryStatus.NotResponding -> if (previous !is ManualEntryStatus.NotFound) play(HapticPattern.Error)
            is ManualEntryStatus.Found -> play(HapticPattern.Success)
            ManualEntryStatus.Editing, is ManualEntryStatus.Checking -> Unit
        }
    }
}

/** What the manual entry screen says about an address it cannot use. */
@Composable
internal fun manualHostErrorMessage(error: ManualHostError): String = when (error) {
    ManualHostError.Empty, ManualHostError.InvalidFormat ->
        stringResource(R.string.discovery_manual_error_format, ManualHostParser.EXAMPLE)
    ManualHostError.NotLocal -> stringResource(R.string.discovery_manual_error_not_local)
    ManualHostError.Reserved -> stringResource(R.string.discovery_manual_error_reserved)
}

private val PROGRESS_SIZE = 20.dp
private val PROGRESS_STROKE = 2.dp
