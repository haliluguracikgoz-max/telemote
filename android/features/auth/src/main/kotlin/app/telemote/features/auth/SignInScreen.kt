package app.telemote.features.auth

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.InlineToast
import app.telemote.designsystem.LocalHaptics
import app.telemote.designsystem.PhysicalDirection
import app.telemote.designsystem.PrimaryButton
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.TertiaryButton
import app.telemote.designsystem.ToastStyle
import app.telemote.designsystem.alignedWithText
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.features.auth.SignInViewModel.UiState
import app.telemote.l10n.R
import java.time.Duration
import java.time.Instant
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay

/**
 * The sign-in flow: the email screen, then the code screen (system back returns to the email
 * screen). When a code is accepted the session signs in and the app moves on, so the app shows this
 * screen only while signed out.
 *
 * @param freeWindowNotice the free-window notice under the send button (ADR 0002): how long access is
 *   free after the first sign-in and the yearly price after that. The app passes the paywall's notice;
 *   null shows none.
 */
@Composable
fun SignInScreen(
    viewModel: SignInViewModel,
    modifier: Modifier = Modifier,
    freeWindowNotice: (@Composable () -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    when (state.step) {
        SignInViewModel.Step.Email -> EmailEntry(viewModel, state, freeWindowNotice, modifier)
        SignInViewModel.Step.Code -> CodeEntry(viewModel, state, modifier)
    }
}

// Email step

/** The user types an email address and asks for a code. */
@Composable
private fun EmailEntry(
    viewModel: SignInViewModel,
    state: UiState,
    freeWindowNotice: (@Composable () -> Unit)?,
    modifier: Modifier,
) {
    val colors = TelemoteTheme.colors
    val focusRequester = remember { FocusRequester() }
    val submit = { if (viewModel.state.value.canSubmitEmail) viewModel.submitEmail() }
    IssueHaptic(state.emailIssue)
    LaunchedEffect(focusRequester) { focusRequester.requestFocus() }
    LaunchedEffect(state.emailIssue) {
        if (state.emailIssue != null) focusRequester.requestFocus()
    }
    SignInPage(modifier = modifier, topBar = null) {
        Text(
            text = stringResource(R.string.auth_email_title),
            style = Tokens.Typography.largeTitle.textStyle,
            color = colors.textPrimary,
            modifier = Modifier.testTag("auth.email.title").semantics { heading() },
        )
        state.notice?.let { notice ->
            InlineToast(
                style = ToastStyle.Info,
                message = notice.message(),
                modifier = Modifier.fillMaxWidth().testTag("auth.email.notice"),
            )
        }
        Text(
            text = stringResource(R.string.auth_email_subtitle),
            style = Tokens.Typography.body.textStyle,
            color = colors.textSecondary,
        )
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp)) {
            EmailField(viewModel, state, focusRequester, onSubmit = submit)
            state.emailIssue?.let { AuthIssueText(it, Modifier.testTag("auth.email.issue")) }
        }
        PrimaryButton(
            text = stringResource(if (state.isSendingCode) R.string.auth_email_sending else R.string.auth_email_send_code),
            onClick = submit,
            enabled = state.canSubmitEmail,
            isLoading = state.isSendingCode,
            modifier = Modifier.testTag("auth.email.send"),
        )
        freeWindowNotice?.invoke()
        Text(
            text = stringResource(R.string.auth_email_privacy_note),
            style = Tokens.Typography.footnote.textStyle,
            color = colors.textSecondary,
        )
    }
}

/**
 * The address field. It keeps its own text (typing stays smooth) and reports each change to the
 * model; autofill offers the user's addresses.
 */
@Composable
private fun EmailField(viewModel: SignInViewModel, state: UiState, focusRequester: FocusRequester, onSubmit: () -> Unit) {
    val colors = TelemoteTheme.colors
    val label = stringResource(R.string.auth_email_field_label)
    val fieldState = rememberTextFieldState(state.email)
    var isFocused by remember { mutableStateOf(false) }
    LaunchedEffect(fieldState) {
        snapshotFlow { fieldState.text.toString() }.collect { typed ->
            if (typed != viewModel.state.value.email) viewModel.onEmailChange(typed)
        }
    }
    val hasIssue = state.emailIssue != null
    val shape = RoundedCornerShape(Tokens.Radius.md.dp)
    val border = when {
        hasIssue -> colors.danger
        isFocused -> colors.accent
        else -> colors.separator
    }
    val height = scaledHeight(FIELD_HEIGHT)
    BasicTextField(
        state = fieldState,
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .onFocusChanged { isFocused = it.isFocused }
            .semantics {
                contentDescription = label
                contentType = ContentType.EmailAddress
            }
            .testTag("auth.email.field"),
        enabled = !state.isSendingCode,
        textStyle = Tokens.Typography.body.textStyle.copy(color = colors.textPrimary),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Email,
            imeAction = ImeAction.Send,
        ),
        onKeyboardAction = { onSubmit() },
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(colors.accent),
        decorator = TextFieldDecorator { innerTextField ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = height)
                    .background(colors.surface, shape)
                    .border(if (isFocused && !hasIssue) 2.dp else 1.dp, border, shape)
                    .padding(horizontal = Tokens.Spacing.lg.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (fieldState.text.isEmpty()) {
                    // The prompt; TalkBack reads the field's label instead.
                    Text(
                        text = label,
                        style = Tokens.Typography.body.textStyle,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
                innerTextField()
            }
        },
    )
}

// Code step

/**
 * The user types, pastes or autofills the emailed code. A complete code is verified at once; the
 * screen also offers a new code after the cooldown and a way back to fix the address.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CodeEntry(viewModel: SignInViewModel, state: UiState, modifier: Modifier) {
    val colors = TelemoteTheme.colors
    val haptics = LocalHaptics.current
    val focusRequester = remember { FocusRequester() }
    val submit = { if (viewModel.state.value.canSubmitCode) viewModel.submitCode() }
    BackHandler { viewModel.changeEmail() }
    IssueHaptic(state.codeIssue)
    LaunchedEffect(focusRequester) { focusRequester.requestFocus() }
    LaunchedEffect(state.codeIssue) {
        if (state.codeIssue != null) focusRequester.requestFocus()
    }
    // A code that becomes complete is checked at once (not again after a rotation).
    var wasComplete by rememberSaveable { mutableStateOf(state.isCodeComplete) }
    LaunchedEffect(state.isCodeComplete) {
        if (state.isCodeComplete && !wasComplete) submit()
        wasComplete = state.isCodeComplete
    }
    SignInPage(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(
                        onClick = {
                            haptics.play(HapticPattern.KeyPress)
                            viewModel.changeEmail()
                        },
                        modifier = Modifier.testTag("auth.code.back"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.auth_android_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.background,
                    navigationIconContentColor = colors.textPrimary,
                ),
            )
        },
    ) {
        CodeHeader(state)
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp)) {
            CodeField(viewModel, state, focusRequester, onSubmit = submit)
            val issue = state.codeIssue
            if (issue != null) {
                AuthIssueText(issue, Modifier.testTag("auth.code.issue"))
            } else if (state.didResendCode) {
                AuthSuccessText(stringResource(R.string.auth_code_resent), Modifier.testTag("auth.code.resent"))
            }
        }
        PrimaryButton(
            text = stringResource(if (state.isVerifying) R.string.auth_code_verifying else R.string.auth_code_submit),
            onClick = submit,
            enabled = state.canSubmitCode,
            isLoading = state.isVerifying,
            modifier = Modifier.testTag("auth.code.submit"),
        )
        // The titles line up with the text above (the right edge in Arabic).
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xs.dp)) {
            ResendButton(viewModel, state)
            TertiaryButton(
                text = stringResource(R.string.auth_code_change_email),
                onClick = viewModel::changeEmail,
                enabled = !state.isVerifying,
                textAlign = TextAlign.Start,
                modifier = Modifier.alignedWithText().testTag("auth.code.changeEmail"),
            )
        }
        Text(
            text = stringResource(R.string.auth_code_spam_hint),
            style = Tokens.Typography.footnote.textStyle,
            color = colors.textSecondary,
        )
    }
}

/**
 * The headline, then the sentence and the address the code went to. The address has a line of its
 * own, shown as typed and shortened in the middle when it does not fit. TalkBack reads the sentence
 * and the whole address together.
 */
@Composable
private fun CodeHeader(state: UiState) {
    val colors = TelemoteTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp)) {
        Text(
            text = stringResource(R.string.auth_code_title),
            style = Tokens.Typography.title.textStyle,
            color = colors.textPrimary,
            modifier = Modifier.testTag("auth.code.title").semantics { heading() },
        )
        Column(
            modifier = Modifier.testTag("auth.code.sentTo").semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xs.dp),
        ) {
            Text(
                text = pluralStringResource(R.plurals.auth_code_subtitle, state.codeLength, state.codeLength),
                style = Tokens.Typography.body.textStyle,
                color = colors.textSecondary,
            )
            Text(
                text = state.sentToEmail,
                style = Tokens.Typography.body.textStyle.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
        }
    }
}

/**
 * One text field for typing, pasting and autofill (invisible text and caret) over one box per
 * digit. The model filters what is typed; the field then shows the model's digits, so rejected
 * input never stays in it. The digits keep their left-to-right order in every language.
 */
@Composable
private fun CodeField(viewModel: SignInViewModel, state: UiState, focusRequester: FocusRequester, onSubmit: () -> Unit) {
    val label = stringResource(R.string.auth_code_field_label)
    val fieldState = rememberTextFieldState(state.code)
    // The code the model last agreed to: the field's echo of it is not input.
    val synced = remember { SyncedText(state.code) }
    var isFocused by remember { mutableStateOf(false) }
    // The model changed the code by itself (a wrong code is cleared): show its digits.
    LaunchedEffect(state.code) {
        if (fieldState.text.toString() != state.code) {
            synced.value = state.code
            fieldState.setTextAndPlaceCursorAtEnd(state.code)
        }
    }
    LaunchedEffect(fieldState) {
        snapshotFlow { fieldState.text.toString() }.collect { typed ->
            if (typed == synced.value) return@collect
            viewModel.onCodeChange(typed)
            val accepted = viewModel.state.value.code
            synced.value = accepted
            if (accepted != typed) fieldState.setTextAndPlaceCursorAtEnd(accepted)
        }
    }
    val height = scaledHeight(DIGIT_BOX_HEIGHT)
    PhysicalDirection {
        Box(modifier = Modifier.fillMaxWidth()) {
            DigitBoxes(
                code = state.code,
                length = state.codeLength,
                currentIndex = if (isFocused) state.code.length.coerceAtMost(state.codeLength - 1) else null,
                hasIssue = state.codeIssue != null,
                height = height,
            )
            BasicTextField(
                state = fieldState,
                modifier = Modifier
                    .matchParentSize()
                    .focusRequester(focusRequester)
                    .onFocusChanged { isFocused = it.isFocused }
                    .semantics {
                        contentDescription = label
                        contentType = ContentType.SmsOtpCode
                    }
                    .testTag("auth.code.field"),
                textStyle = TextStyle(color = Color.Transparent),
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                ),
                onKeyboardAction = { onSubmit() },
                lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(Color.Transparent),
            )
        }
    }
}

/** One box per digit, the next one highlighted while the field has focus. */
@Composable
private fun DigitBoxes(code: String, length: Int, currentIndex: Int?, hasIssue: Boolean, height: Dp) {
    val colors = TelemoteTheme.colors
    val shape = RoundedCornerShape(Tokens.Radius.md.dp)
    val style = Tokens.Typography.title.textStyle.copy(
        color = colors.textPrimary,
        textAlign = TextAlign.Center,
        fontFeatureSettings = "tnum",
    )
    // The boxes are hidden from TalkBack (the field reads the code); their tags are for tests.
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp)) {
        repeat(length) { index ->
            val isCurrent = index == currentIndex
            val border = when {
                hasIssue -> colors.danger
                isCurrent -> colors.accent
                else -> colors.separator
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = height)
                    .background(colors.surface, shape)
                    .border(if (isCurrent) 2.dp else 1.dp, border, shape)
                    .testTag("auth.code.box.$index")
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = code.getOrNull(index)?.toString().orEmpty(),
                    style = style,
                    maxLines = 1,
                    autoSize = TextAutoSize.StepBased(minFontSize = MIN_DIGIT_FONT.sp, maxFontSize = style.fontSize),
                )
            }
        }
    }
}

/** "Resend code", counting down while the server's cooldown runs. */
@Composable
private fun ResendButton(viewModel: SignInViewModel, state: UiState) {
    var now by remember { mutableStateOf(viewModel.now()) }
    val availableAt = state.resendAvailableAt
    LaunchedEffect(availableAt) {
        while (true) {
            val current = viewModel.now()
            now = current
            delay(untilNextSecond(current, availableAt) ?: break)
        }
    }
    val remaining = state.resendCooldown(now)
    TertiaryButton(
        text = if (remaining > 0) {
            stringResource(R.string.auth_code_resend_countdown, AuthTime.countdown(remaining, appLocale()))
        } else {
            stringResource(R.string.auth_code_resend)
        },
        onClick = viewModel::resendCode,
        enabled = state.canResendCode(now),
        textAlign = TextAlign.Start,
        modifier = Modifier.alignedWithText().testTag("auth.code.resend"),
    )
}

/**
 * The time from [now] until the whole seconds left before [end] go down by one, so a countdown ticks
 * when its number changes; null once [end] has passed (or without one).
 */
internal fun untilNextSecond(now: Instant, end: Instant?): kotlin.time.Duration? {
    if (end == null) return null
    val left = Duration.between(now, end)
    if (left.isNegative || left.isZero) return null
    return if (left.nano == 0) 1.seconds else left.nano.nanoseconds
}

// Layout

/**
 * A sign-in page: an optional top bar, then the content scrolling in one column (at most
 * [MAX_CONTENT_WIDTH] wide), clear of the system bars and the keyboard.
 */
@Composable
private fun SignInPage(
    modifier: Modifier,
    topBar: (@Composable () -> Unit)?,
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        modifier = modifier,
        topBar = { topBar?.invoke() },
        containerColor = TelemoteTheme.colors.background,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = MAX_CONTENT_WIDTH)
                    .fillMaxWidth()
                    .padding(Tokens.Spacing.xl.dp),
                verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xl.dp),
                content = content,
            )
        }
    }
}

/** A height that grows with the user's font size, as the text inside it does. */
@Composable
private fun scaledHeight(height: Int): Dp = with(LocalDensity.current) { height.sp.toDp() }

/** The last text both the field and the model agreed on. */
private class SyncedText(var value: String)

private val MAX_CONTENT_WIDTH = 560.dp
private const val FIELD_HEIGHT = 52
private const val DIGIT_BOX_HEIGHT = 56
private const val MIN_DIGIT_FONT = 12
