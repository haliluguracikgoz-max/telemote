package app.telemote.features.paywall

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.isAccessibilityFontScale
import app.telemote.designsystem.textStyle

/**
 * One line of what the subscription includes on the paywall: an icon, a title and a short description.
 *
 * At the default font sizes the icon stands in a column beside the text. At the largest font sizes it sits
 * above the text instead, which then gets the card's full width: beside the scaled icon column, long words
 * such as "telefonunuzda" or "télécommande" broke in the middle.
 */
@Composable
fun ValuePointRow(icon: ImageVector, title: String, detail: String, modifier: Modifier = Modifier) {
    val merged = modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
    // The icon grows with the text, like the headline next to it.
    val iconSize = with(LocalDensity.current) { ICON_SIZE.toDp() }
    if (isAccessibilityFontScale) {
        Column(modifier = merged, verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xs.dp)) {
            ValueIcon(icon, Modifier.size(iconSize))
            Texts(title, detail, Modifier.fillMaxWidth())
        }
    } else {
        Row(modifier = merged, horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp)) {
            ValueIcon(icon, Modifier.width(with(LocalDensity.current) { ICON_COLUMN.toDp() }).size(iconSize))
            Texts(title, detail, Modifier.weight(1f))
        }
    }
}

@Composable
private fun ValueIcon(icon: ImageVector, modifier: Modifier) {
    Icon(imageVector = icon, contentDescription = null, tint = TelemoteTheme.colors.accent, modifier = modifier)
}

@Composable
private fun Texts(title: String, detail: String, modifier: Modifier) {
    val colors = TelemoteTheme.colors
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xxs.dp)) {
        Text(text = title, style = Tokens.Typography.headline.textStyle, color = colors.textPrimary)
        Text(text = detail, style = Tokens.Typography.subheadline.textStyle, color = colors.textSecondary)
    }
}

private val ICON_SIZE = 22.sp
private val ICON_COLUMN = 28.sp
