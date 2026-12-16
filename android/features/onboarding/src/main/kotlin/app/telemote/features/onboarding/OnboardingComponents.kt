package app.telemote.features.onboarding

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.TertiaryButton
import app.telemote.designsystem.alignedWithText
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.generated.TypographyToken
import app.telemote.designsystem.isAccessibilityFontScale
import app.telemote.designsystem.screenBackground
import app.telemote.designsystem.textStyle
import java.text.NumberFormat
import kotlin.math.max

/** Layout shared by the onboarding and discovery screens. */
internal object OnboardingLayout {
    /** The readable width of the content on tablets, foldables and in landscape. */
    val contentWidth: Dp = 560.dp
}

/**
 * An onboarding screen: [content] scrolls at the readable width and [bottomBar], the main buttons,
 * stays above the bottom edge. The screen pads itself for the system bars, the display cutout and
 * the keyboard: a parent that already pads for them consumes them first (`consumeWindowInsets`).
 */
@Composable
internal fun OnboardingScaffold(
    modifier: Modifier = Modifier,
    bottomBar: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .screenBackground()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = OnboardingLayout.contentWidth)
                    .fillMaxWidth()
                    .padding(horizontal = Tokens.Spacing.xl.dp, vertical = Tokens.Spacing.xxl.dp),
                verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xl.dp),
                content = content,
            )
        }
        if (bottomBar != null) {
            Column(
                modifier = Modifier
                    .widthIn(max = OnboardingLayout.contentWidth)
                    .fillMaxWidth()
                    .padding(
                        start = Tokens.Spacing.xl.dp,
                        end = Tokens.Spacing.xl.dp,
                        top = Tokens.Spacing.md.dp,
                        bottom = Tokens.Spacing.sm.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
                content = bottomBar,
            )
        }
    }
}

/**
 * A screen title that never breaks a word in two. At the largest font sizes one long word can be
 * wider than the screen ("Televizyonunuz" at 200 %): the title then takes the largest size, up to the
 * user's, at which its longest word fits on one line. A title whose words fit keeps the user's size,
 * and no title goes below the default size.
 */
@Composable
internal fun OnboardingTitle(
    text: String,
    modifier: Modifier = Modifier,
    token: TypographyToken = Tokens.Typography.title,
    textAlign: TextAlign = TextAlign.Start,
) {
    val style = token.textStyle
    val measurer = rememberTextMeasurer()
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val maxWidth = constraints.maxWidth
        val fitted = remember(text, style, maxWidth, fontScale) {
            TitleFitting.style(text, style, maxWidth, fontScale, measurer)
        }
        Text(
            text = text,
            style = fitted,
            color = TelemoteTheme.colors.textPrimary,
            textAlign = textAlign,
            modifier = modifier
                .fillMaxWidth()
                .semantics { heading() },
        )
    }
}

/** How [OnboardingTitle] fits its longest word. */
internal object TitleFitting {
    /** Breaks between words; a no-break space (before a French "?") keeps its neighbors together. */
    private val wordBreaks = Regex("[ \\t\\n\\r\\u2000-\\u200B\\u3000]+")

    fun words(text: String): List<String> = text.split(wordBreaks).filter { it.isNotEmpty() }

    fun style(text: String, style: TextStyle, maxWidth: Int, fontScale: Float, measurer: TextMeasurer): TextStyle {
        if (maxWidth == Constraints.Infinity || maxWidth <= 0) return style
        val widest = words(text).maxOfOrNull { word ->
            measurer.measure(word, style, softWrap = false, maxLines = 1).size.width
        } ?: return style
        if (widest <= maxWidth) return style
        val factor = max(maxWidth.toFloat() / widest, 1f / max(fontScale, 1f))
        return style.copy(
            fontSize = if (style.fontSize.isSp) style.fontSize * factor else style.fontSize,
            lineHeight = if (style.lineHeight.isSpecified && style.lineHeight.isSp) style.lineHeight * factor else style.lineHeight,
        )
    }
}

/**
 * A large symbol in a tinted rounded square at the top of a screen. Decorative. With [isAnimating]
 * it pulses (searching); Android's "Remove animations" setting stills it.
 */
@Composable
internal fun OnboardingSymbol(
    icon: ImageVector,
    tint: Color = TelemoteTheme.colors.accent,
    isAnimating: Boolean = false,
) {
    val pulse = if (isAnimating) {
        rememberInfiniteTransition(label = "symbol").animateFloat(
            initialValue = 1f,
            targetValue = PULSE_ALPHA,
            animationSpec = infiniteRepeatable(tween(PULSE_MILLIS), RepeatMode.Reverse),
            label = "pulse",
        )
    } else {
        null
    }
    Box(
        modifier = Modifier
            .size(SYMBOL_SIZE)
            .background(tint.copy(alpha = SYMBOL_BACKGROUND_ALPHA), RoundedCornerShape(Tokens.Radius.xl.dp))
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .size(SYMBOL_ICON_SIZE)
                .graphicsLayer { alpha = pulse?.value ?: 1f },
        )
    }
}

/**
 * A symbol in front of text: side by side, or at the largest font sizes the symbol above the text,
 * which then gets the full width (beside a symbol column, long words such as "démonstration" would
 * break in the middle).
 */
@Composable
internal fun SymbolRow(
    symbol: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    spacing: Dp = Tokens.Spacing.md.dp,
    text: @Composable ColumnScope.() -> Unit,
) {
    if (isAccessibilityFontScale) {
        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xs.dp)) {
            symbol()
            Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xxs.dp), content = text)
        }
    } else {
        Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalAlignment = verticalAlignment,
        ) {
            symbol()
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xxs.dp),
                content = text,
            )
        }
    }
}

/** A row with a symbol, a heading and a sentence, read by TalkBack as one element. */
@Composable
internal fun OnboardingFeatureRow(icon: ImageVector, title: String, message: String, modifier: Modifier = Modifier) {
    val colors = TelemoteTheme.colors
    SymbolRow(
        symbol = {
            Icon(icon, contentDescription = null, tint = colors.accent, modifier = Modifier.size(FEATURE_ICON_SIZE))
        },
        modifier = modifier.semantics(mergeDescendants = true) {},
        spacing = Tokens.Spacing.lg.dp,
    ) {
        Text(text = title, style = Tokens.Typography.headline.textStyle, color = colors.textPrimary)
        Text(text = message, style = Tokens.Typography.subheadline.textStyle, color = colors.textSecondary)
    }
}

/** A short line with a symbol in front, such as a point of an explanation. */
@Composable
internal fun OnboardingPoint(icon: ImageVector, text: String, modifier: Modifier = Modifier) {
    val colors = TelemoteTheme.colors
    SymbolRow(
        symbol = {
            Icon(icon, contentDescription = null, tint = colors.accent, modifier = Modifier.size(POINT_ICON_SIZE))
        },
        modifier = modifier,
    ) {
        Text(text = text, style = Tokens.Typography.body.textStyle, color = colors.textPrimary)
    }
}

/** One numbered instruction, read by TalkBack as one element. The number uses the language's digits. */
@Composable
internal fun NumberedStep(number: Int, text: String, modifier: Modifier = Modifier) {
    val colors = TelemoteTheme.colors
    val locale = LocalConfiguration.current.locales[0]
    val numeral = remember(number, locale) { NumberFormat.getIntegerInstance(locale).format(number) }
    SymbolRow(
        symbol = {
            Box(
                modifier = Modifier
                    .sizeIn(minWidth = STEP_BADGE_SIZE, minHeight = STEP_BADGE_SIZE)
                    .background(colors.accent, CircleShape)
                    .padding(horizontal = Tokens.Spacing.xs.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = numeral,
                    style = Tokens.Typography.subheadline.textStyle.copy(fontWeight = FontWeight.Bold),
                    color = colors.onAccent,
                )
            }
        },
        modifier = modifier.semantics(mergeDescendants = true) {},
    ) {
        Text(text = text, style = Tokens.Typography.body.textStyle, color = colors.textPrimary)
    }
}

/** A text action lined up with the text above it (the right edge in Arabic). */
@Composable
internal fun OnboardingLink(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TertiaryButton(
        text = text,
        onClick = onClick,
        textAlign = TextAlign.Start,
        modifier = modifier.alignedWithText(),
    )
}

/**
 * Choices of equal weight, for a consent: side by side at the same width when every label fits on
 * one line that way, otherwise stacked at full width (long translations, large text). Neither
 * choice gets more room than the other. The first child comes first (on the right in Arabic).
 */
@Composable
internal fun EqualChoices(
    modifier: Modifier = Modifier,
    spacing: Dp = Tokens.Spacing.md.dp,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier.fillMaxWidth()) { measurables, constraints ->
        if (measurables.isEmpty()) return@Layout layout(constraints.minWidth, constraints.minHeight) {}
        val gap = spacing.roundToPx()
        val count = measurables.size
        val widest = measurables.maxOf { it.maxIntrinsicWidth(Constraints.Infinity) }
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else widest * count + gap * (count - 1)
        val itemWidth = (width - gap * (count - 1)) / count
        if (itemWidth >= widest) {
            val placeables = measurables.map { it.measure(Constraints.fixedWidth(itemWidth)) }
            val height = placeables.maxOf { it.height }
            layout(width, height) {
                placeables.forEachIndexed { index, placeable ->
                    placeable.placeRelative(index * (itemWidth + gap), 0)
                }
            }
        } else {
            val placeables = measurables.map { it.measure(Constraints.fixedWidth(width)) }
            val height = placeables.sumOf { it.height } + gap * (count - 1)
            layout(width, height) {
                var y = 0
                for (placeable in placeables) {
                    placeable.placeRelative(0, y)
                    y += placeable.height + gap
                }
            }
        }
    }
}

private val SYMBOL_SIZE = 88.dp
private val SYMBOL_ICON_SIZE = 40.dp
private const val SYMBOL_BACKGROUND_ALPHA = 0.14f
private const val PULSE_ALPHA = 0.45f
private const val PULSE_MILLIS = 900
private val FEATURE_ICON_SIZE = 28.dp
private val POINT_ICON_SIZE = 24.dp
private val STEP_BADGE_SIZE = 28.dp
