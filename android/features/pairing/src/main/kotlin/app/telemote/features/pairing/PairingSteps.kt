package app.telemote.features.pairing

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.telemote.core.CodeFormat
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.LocalHaptics
import app.telemote.designsystem.PhysicalDirection
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.l10n.R

/**
 * The title and explanation of a pairing step, centered under the illustration. The title is a
 * heading and a polite live region: TalkBack reads each new step's title when the step changes on
 * its own. Call it from one place so its text changes in place.
 */
@Composable
internal fun PairingHeader(title: String, message: String) {
    val colors = TelemoteTheme.colors
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
    ) {
        Text(
            text = title,
            style = Tokens.Typography.title.textStyle,
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                }
                .testTag("pairing.title"),
        )
        Text(
            text = message,
            style = Tokens.Typography.body.textStyle,
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().testTag("pairing.message"),
        )
    }
}

/**
 * The time left to answer the prompt on the TV: a ring that empties and the seconds left. When the
 * countdown is over the TV may still answer for a moment, so the screen says it still waits.
 */
@Composable
internal fun PairingCountdown(countdown: AcceptanceCountdown) {
    val colors = TelemoteTheme.colors
    if (countdown.hasEnded) {
        Row(
            modifier = Modifier
                .semantics(mergeDescendants = true) {}
                .testTag("pairing.countdown.ended"),
            horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SmallSpinner()
            Text(
                text = stringResource(R.string.pairing_accept_still_waiting),
                style = Tokens.Typography.callout.textStyle,
                color = colors.textSecondary,
            )
        }
    } else {
        val seconds = countdown.secondsRemaining
        val secondsLeft = pluralStringResource(R.plurals.pairing_accept_seconds_left, seconds, seconds)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
        ) {
            CountdownRing(countdown, secondsLeft)
            Text(
                text = secondsLeft,
                style = Tokens.Typography.footnote.textStyle,
                color = colors.textSecondary,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}

/** Time runs clockwise in every language, so the ring keeps its direction in Arabic. */
@Composable
private fun CountdownRing(countdown: AcceptanceCountdown, secondsLeft: String) {
    val colors = TelemoteTheme.colors
    val diameter = with(LocalDensity.current) { RING_DIAMETER.sp.toDp() }
    val reduceMotion = rememberReduceMotion()
    val fraction by animateFloatAsState(
        targetValue = countdown.fractionRemaining.toFloat(),
        animationSpec = if (reduceMotion) snap() else tween(TICK_MILLIS, easing = LinearEasing),
        label = "countdown",
    )
    val label = stringResource(R.string.pairing_accept_countdown_label)
    PhysicalDirection {
        Box(
            modifier = Modifier
                .size(diameter)
                // The tag goes first: clearing semantics also drops what comes after it on this node.
                .testTag("pairing.countdown")
                .clearAndSetSemantics {
                    contentDescription = label
                    stateDescription = secondsLeft
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val lineWidth = size.minDimension / 14f
                val inset = lineWidth / 2f
                val arcSize = Size(size.width - lineWidth, size.height - lineWidth)
                drawArc(
                    color = colors.separator,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = lineWidth),
                )
                drawArc(
                    color = colors.accent,
                    startAngle = -90f,
                    sweepAngle = 360f * fraction,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = lineWidth, cap = StrokeCap.Round),
                )
            }
            Text(
                text = localizedNumber(countdown.secondsRemaining),
                style = Tokens.Typography.title2.textStyle.copy(fontFeatureSettings = "tnum"),
                color = colors.textPrimary,
            )
        }
    }
}

/**
 * The code the TV shows, typed into one hidden text field (typing, pasting, voice) and drawn as one
 * box per character; a complete code is sent at once. Digits from any script and lower-case letters
 * become the TV's form as they are typed. The boxes keep the TV's left-to-right order in every
 * language. While the TV checks the code ([isChecking]) the boxes stay and the field goes.
 *
 * The line under the boxes is one node whose text changes in place: TalkBack reads it when it says
 * the input was rejected or that the code is being checked, not on every typed character.
 */
@Composable
internal fun PairingCodeArea(model: PairingViewModel, entry: CodeEntry?, isChecking: Boolean) {
    val colors = TelemoteTheme.colors
    val haptics = LocalHaptics.current
    val characters = entry?.characters.orEmpty()
    val format = entry?.format
    val length = format?.length ?: 0
    val isDigitsOnly = format?.alphabet == CodeFormat.Alphabet.Digits
    val hasRejectedInput = !isChecking && entry?.hasRejectedInput == true
    var isFocused by remember { mutableStateOf(false) }

    // A warning haptic when input is rejected, once (not again after a rotation).
    val rejection = remember { LastHandled(hasRejectedInput) }
    LaunchedEffect(hasRejectedInput) {
        if (hasRejectedInput && !rejection.value) haptics.play(HapticPattern.Warning)
        rejection.value = hasRejectedInput
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
    ) {
        PhysicalDirection {
            Box {
                PairingCodeBoxes(
                    characters = characters,
                    length = length,
                    currentIndex = if (isFocused && !isChecking) characters.length else null,
                    hasIssue = hasRejectedInput,
                )
                if (!isChecking) {
                    CodeField(
                        characters = characters,
                        isDigitsOnly = isDigitsOnly,
                        onInput = { typed ->
                            model.updateCode(typed)
                            model.codeEntry?.characters ?: typed
                        },
                        onSubmit = model::submitCode,
                        onFocusChange = { isFocused = it },
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
        }
        val remaining = entry?.remainingCount ?: 0
        val status = when {
            isChecking -> stringResource(R.string.pairing_code_checking)
            hasRejectedInput ->
                stringResource(if (isDigitsOnly) R.string.pairing_code_invalid_digits else R.string.pairing_code_invalid_hex)
            else -> pluralStringResource(R.plurals.pairing_code_remaining, remaining, remaining)
        }
        val tint = if (hasRejectedInput) colors.warning else colors.textSecondary
        Row(
            modifier = Modifier
                .semantics(mergeDescendants = true) {
                    if (isChecking || hasRejectedInput) liveRegion = LiveRegionMode.Polite
                }
                .testTag(
                    when {
                        isChecking -> "pairing.code.checking"
                        hasRejectedInput -> "pairing.code.hint"
                        else -> "pairing.code.remaining"
                    },
                ),
            horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isChecking) {
                SmallSpinner()
            } else if (hasRejectedInput) {
                Icon(
                    imageVector = Icons.Rounded.Error,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(Tokens.Size.iconSmall.dp),
                )
            }
            Text(
                text = status,
                style = if (isChecking) Tokens.Typography.callout.textStyle else Tokens.Typography.footnote.textStyle,
                color = tint,
            )
        }
    }
}

/**
 * Invisible text and caret over the boxes, which show the code. It takes focus when it appears.
 * What the user types goes to [onInput], which answers with the model's characters for it; the field
 * then shows those, so rejected or reformatted input never stays in it.
 */
@Composable
private fun CodeField(
    characters: String,
    isDigitsOnly: Boolean,
    onInput: (String) -> String,
    onSubmit: () -> Unit,
    onFocusChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusRequester = remember { FocusRequester() }
    val label = stringResource(R.string.pairing_code_field_label)
    val fieldState = rememberTextFieldState(characters)
    // The text the model last agreed to: the field's echo of it is not input.
    val synced = remember { LastHandled(characters) }
    val currentOnInput by rememberUpdatedState(onInput)
    // The model changed the code by itself (a new request starts empty): show its characters.
    LaunchedEffect(characters) {
        if (fieldState.text.toString() != characters) {
            synced.value = characters
            fieldState.setTextAndPlaceCursorAtEnd(characters)
        }
    }
    LaunchedEffect(fieldState) {
        snapshotFlow { fieldState.text.toString() }.collect { typed ->
            if (typed == synced.value) return@collect
            val accepted = currentOnInput(typed)
            synced.value = accepted
            if (accepted != typed) fieldState.setTextAndPlaceCursorAtEnd(accepted)
        }
    }
    BasicTextField(
        state = fieldState,
        modifier = modifier
            .focusRequester(focusRequester)
            .onFocusChanged { onFocusChange(it.isFocused) }
            .semantics { contentDescription = label }
            .testTag("pairing.code.field"),
        textStyle = TextStyle(color = Color.Transparent),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
            keyboardType = if (isDigitsOnly) KeyboardType.Number else KeyboardType.Ascii,
            imeAction = ImeAction.Done,
        ),
        onKeyboardAction = { onSubmit() },
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(Color.Transparent),
    )
    LaunchedEffect(focusRequester) {
        focusRequester.requestFocus()
    }
}

/** One box per code character, the next one highlighted while the field has focus. */
@Composable
internal fun PairingCodeBoxes(characters: String, length: Int, currentIndex: Int?, hasIssue: Boolean) {
    val colors = TelemoteTheme.colors
    val height = with(LocalDensity.current) { BOX_HEIGHT.sp.toDp() }
    val shape = RoundedCornerShape(Tokens.Radius.md.dp)
    val style = Tokens.Typography.title.textStyle.copy(
        fontFamily = FontFamily.Monospace,
        color = colors.textPrimary,
        textAlign = TextAlign.Center,
    )
    // Each box is hidden from TalkBack (the text field reads the code); its tag is for tests.
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
    ) {
        repeat(length) { index ->
            val isCurrent = index == currentIndex
            val border = when {
                hasIssue -> colors.warning
                isCurrent -> colors.accent
                else -> colors.separator
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = height)
                    .background(colors.surface, shape)
                    .border(if (isCurrent) 2.dp else 1.dp, border, shape)
                    .testTag("pairing.code.box.$index")
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = characters.getOrNull(index)?.toString().orEmpty(),
                    style = style,
                    maxLines = 1,
                    autoSize = TextAutoSize.StepBased(minFontSize = MIN_CODE_FONT.sp, maxFontSize = style.fontSize),
                )
            }
        }
    }
}

/** A small indeterminate spinner beside a status text. */
@Composable
internal fun SmallSpinner() {
    CircularProgressIndicator(
        modifier = Modifier.size(Tokens.Size.iconSmall.dp),
        color = TelemoteTheme.colors.accent,
        strokeWidth = 2.dp,
    )
}

private const val RING_DIAMETER = 96
private const val BOX_HEIGHT = 56
private const val MIN_CODE_FONT = 12
private const val TICK_MILLIS = 1_000
