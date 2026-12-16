package app.telemote.features.onboarding

import android.icu.text.ListFormatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.OndemandVideo
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.PhysicalDirection
import app.telemote.designsystem.PrimaryButton
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.l10n.R

/**
 * The value screen (ADR 0001), shown before sign-in: what the app does. Every highlight names
 * something that works in this build; brand names are plain text, never logos.
 */
@Composable
fun WelcomeScreen(content: WelcomeContent, onContinue: () -> Unit, modifier: Modifier = Modifier) {
    val colors = TelemoteTheme.colors
    OnboardingScaffold(
        modifier = modifier,
        bottomBar = {
            PrimaryButton(
                text = stringResource(R.string.onboarding_welcome_start_button),
                onClick = onContinue,
                modifier = Modifier.testTag("onboarding.welcome.continue"),
            )
        },
    ) {
        WelcomeHero(modifier = Modifier.align(Alignment.CenterHorizontally))
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp)) {
            OnboardingTitle(
                text = stringResource(R.string.onboarding_welcome_title),
                token = Tokens.Typography.largeTitle,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("onboarding.welcome.title"),
            )
            Text(
                text = stringResource(R.string.onboarding_welcome_subtitle),
                style = Tokens.Typography.body.textStyle,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.xl.dp)) {
            for (highlight in content.highlights) {
                HighlightRow(highlight, content.brandNames)
            }
        }
        if (WelcomeHighlight.SupportedBrands in content.highlights) {
            Text(
                text = stringResource(R.string.onboarding_welcome_disclaimer),
                style = Tokens.Typography.footnote.textStyle,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("onboarding.welcome.disclaimer"),
            )
        }
    }
}

@Composable
private fun HighlightRow(highlight: WelcomeHighlight, brandNames: List<String>) {
    when (highlight) {
        WelcomeHighlight.SupportedBrands -> OnboardingFeatureRow(
            icon = Icons.Rounded.Tv,
            title = stringResource(R.string.onboarding_welcome_highlight_brands_title),
            message = stringResource(R.string.onboarding_welcome_highlight_brands_body, localizedList(brandNames)),
            modifier = Modifier.testTag("onboarding.welcome.brands"),
        )
        WelcomeHighlight.AutomaticDiscovery -> OnboardingFeatureRow(
            icon = Icons.Rounded.Sensors,
            title = stringResource(R.string.onboarding_welcome_highlight_discovery_title),
            message = stringResource(R.string.onboarding_welcome_highlight_discovery_body),
        )
        WelcomeHighlight.DemoTv -> OnboardingFeatureRow(
            icon = Icons.Rounded.OndemandVideo,
            title = stringResource(R.string.onboarding_welcome_highlight_demo_title),
            message = stringResource(R.string.onboarding_welcome_highlight_demo_body),
        )
        WelcomeHighlight.Privacy -> OnboardingFeatureRow(
            icon = Icons.Rounded.PanTool,
            title = stringResource(R.string.onboarding_welcome_highlight_privacy_title),
            message = stringResource(R.string.onboarding_welcome_highlight_privacy_body),
        )
    }
}

/** "Samsung, LG and Roku" in the user's language: commas and the word for "and" come from the locale. */
@Composable
private fun localizedList(items: List<String>): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(items, locale) { ListFormatter.getInstance(locale).format(items) }
}

/**
 * The value screen's picture: a remote reaching a TV. Decorative; the picture keeps its direction
 * in right-to-left languages.
 */
@Composable
private fun WelcomeHero(modifier: Modifier = Modifier) {
    val colors = TelemoteTheme.colors
    val shape = RoundedCornerShape(Tokens.Radius.xl.dp)
    PhysicalDirection {
        Row(
            modifier = modifier.clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(Tokens.Spacing.md.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(HERO_TILE)
                    .shadow(HERO_SHADOW, shape, ambientColor = colors.shadow, spotColor = colors.shadow)
                    .background(Brush.linearGradient(listOf(colors.accent, colors.brandIndigo)), shape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.SettingsRemote,
                    contentDescription = null,
                    tint = colors.onAccent,
                    modifier = Modifier.size(HERO_REMOTE),
                )
            }
            // Wi-Fi waves turned to point from the remote to the TV.
            Icon(
                imageVector = Icons.Rounded.Wifi,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier
                    .size(HERO_WAVES)
                    .rotate(90f),
            )
            Icon(
                imageVector = Icons.Rounded.Tv,
                contentDescription = null,
                tint = colors.textPrimary,
                modifier = Modifier.size(HERO_TILE),
            )
        }
    }
}

private val HERO_TILE = 96.dp
private val HERO_REMOTE = 44.dp
private val HERO_WAVES = 32.dp
private val HERO_SHADOW = 12.dp
