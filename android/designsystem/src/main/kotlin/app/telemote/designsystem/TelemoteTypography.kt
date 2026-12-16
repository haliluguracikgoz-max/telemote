package app.telemote.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.generated.TypographyToken

/**
 * The Material 3 slot each token text style uses. Sizes are Material's (in sp, so they follow the
 * user's font size); the weights come from the tokens. iOS uses the same roles with its own sizes.
 */
fun Typography.styleFor(role: TypographyToken.TextStyle): TextStyle =
    when (role) {
        TypographyToken.TextStyle.LargeTitle -> headlineLarge
        TypographyToken.TextStyle.Title -> headlineMedium
        TypographyToken.TextStyle.Title2, TypographyToken.TextStyle.Title3 -> titleLarge
        TypographyToken.TextStyle.Headline -> titleMedium
        TypographyToken.TextStyle.Body -> bodyLarge
        TypographyToken.TextStyle.Callout, TypographyToken.TextStyle.Subheadline -> bodyMedium
        TypographyToken.TextStyle.Footnote -> bodySmall
        TypographyToken.TextStyle.Caption -> labelMedium
        TypographyToken.TextStyle.Caption2 -> labelSmall
    }

/** The token weight as a Compose weight. */
val TypographyToken.Weight.fontWeight: FontWeight
    get() = when (this) {
        TypographyToken.Weight.Regular -> FontWeight.Normal
        TypographyToken.Weight.Medium -> FontWeight.Medium
        TypographyToken.Weight.Semibold -> FontWeight.SemiBold
        TypographyToken.Weight.Bold -> FontWeight.Bold
        TypographyToken.Weight.Heavy -> FontWeight.ExtraBold
    }

/** This text role in the current theme: `Text(text, style = Tokens.Typography.headline.textStyle)`. */
val TypographyToken.textStyle: TextStyle
    @Composable
    @ReadOnlyComposable
    get() = MaterialTheme.typography.styleFor(style).copy(fontWeight = weight.fontWeight)

/** Material's type scale with the token roles' weights in the slots they use. */
internal val TelemoteTypography: Typography =
    Typography().let { base ->
        val roles = listOf(
            Tokens.Typography.largeTitle,
            Tokens.Typography.title,
            Tokens.Typography.title2,
            Tokens.Typography.headline,
            Tokens.Typography.body,
            Tokens.Typography.callout,
            Tokens.Typography.subheadline,
            Tokens.Typography.footnote,
            Tokens.Typography.caption,
        )
        fun weightOf(slot: TypographyToken.TextStyle, fallback: TextStyle): TextStyle {
            val role = roles.firstOrNull { it.style == slot } ?: return fallback
            return fallback.copy(fontWeight = role.weight.fontWeight)
        }
        base.copy(
            headlineLarge = weightOf(TypographyToken.TextStyle.LargeTitle, base.headlineLarge),
            headlineMedium = weightOf(TypographyToken.TextStyle.Title, base.headlineMedium),
            titleLarge = weightOf(TypographyToken.TextStyle.Title2, base.titleLarge),
            titleMedium = weightOf(TypographyToken.TextStyle.Headline, base.titleMedium),
            bodyLarge = weightOf(TypographyToken.TextStyle.Body, base.bodyLarge),
            bodyMedium = weightOf(TypographyToken.TextStyle.Callout, base.bodyMedium),
            bodySmall = weightOf(TypographyToken.TextStyle.Footnote, base.bodySmall),
            labelMedium = weightOf(TypographyToken.TextStyle.Caption, base.labelMedium),
        )
    }

/** Corner radii from the tokens: small controls `sm`, fields `md`, cards and buttons `lg`, sheets `xl`. */
internal val TelemoteShapes: Shapes =
    Shapes(
        extraSmall = RoundedCornerShape(Tokens.Radius.sm.dp),
        small = RoundedCornerShape(Tokens.Radius.md.dp),
        medium = RoundedCornerShape(Tokens.Radius.lg.dp),
        large = RoundedCornerShape(Tokens.Radius.xl.dp),
        extraLarge = RoundedCornerShape(Tokens.Radius.xl.dp),
    )
