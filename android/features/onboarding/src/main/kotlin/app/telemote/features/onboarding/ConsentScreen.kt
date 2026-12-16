package app.telemote.features.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ListAlt
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.SecondaryButton
import app.telemote.designsystem.TelemoteCard
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.l10n.R

/** One point in a consent screen's card. */
internal class ConsentPoint(val icon: ImageVector, val text: String)

/**
 * One consent question of the first run: what it is for, a few plain points, and two answers of
 * equal weight. Neither answer is preselected or emphasized: same style, same size, same haptic.
 * The test tags are `<tag>.title`, `<tag>.allow` and `<tag>.decline`.
 */
@Composable
internal fun ConsentScreen(
    icon: ImageVector,
    title: String,
    message: String,
    points: List<ConsentPoint>,
    allowLabel: String,
    declineLabel: String,
    tag: String,
    onAnswer: (isAllowed: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    OnboardingScaffold(
        modifier = modifier,
        bottomBar = {
            EqualChoices {
                SecondaryButton(
                    text = declineLabel,
                    onClick = { onAnswer(false) },
                    haptic = HapticPattern.Selection,
                    modifier = Modifier.testTag("$tag.decline"),
                )
                SecondaryButton(
                    text = allowLabel,
                    onClick = { onAnswer(true) },
                    haptic = HapticPattern.Selection,
                    modifier = Modifier.testTag("$tag.allow"),
                )
            }
        },
    ) {
        OnboardingSymbol(icon)
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp)) {
            OnboardingTitle(text = title, modifier = Modifier.testTag("$tag.title"))
            Text(text = message, style = Tokens.Typography.body.textStyle, color = TelemoteTheme.colors.textSecondary)
        }
        TelemoteCard {
            Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.lg.dp)) {
                for (point in points) {
                    OnboardingPoint(icon = point.icon, text = point.text)
                }
            }
        }
    }
}

/**
 * The usage and diagnostics consent (ADR 0004, #25), shown once after sign-in in every storefront:
 * what is shared and why, that nothing is linked to the account, and two choices of equal weight.
 * Nothing is shared before the answer.
 *
 * @param onAnswer true for Share, false for Don't Share.
 */
@Composable
fun AnalyticsConsentScreen(onAnswer: (isAllowed: Boolean) -> Unit, modifier: Modifier = Modifier) {
    ConsentScreen(
        icon = Icons.Rounded.MonitorHeart,
        title = stringResource(R.string.onboarding_analytics_title),
        message = stringResource(R.string.onboarding_analytics_body),
        points = listOf(
            ConsentPoint(Icons.AutoMirrored.Rounded.ListAlt, stringResource(R.string.onboarding_analytics_point_events)),
            ConsentPoint(Icons.Rounded.PanTool, stringResource(R.string.onboarding_analytics_point_anonymous)),
            ConsentPoint(Icons.Rounded.Settings, stringResource(R.string.onboarding_analytics_point_settings)),
        ),
        allowLabel = stringResource(R.string.onboarding_analytics_allow_button),
        declineLabel = stringResource(R.string.onboarding_analytics_decline_button),
        tag = "onboarding.analytics",
        onAnswer = onAnswer,
        modifier = modifier,
    )
}
