package app.telemote.features.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.PrimaryButton
import app.telemote.designsystem.TelemoteCard
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.l10n.R

/**
 * The local network explainer (spec §5), shown on Android 17 and later right before Android asks
 * for access to nearby devices: why the app needs it and what it is used for. Its button asks
 * ([OnboardingFlow] makes the request), then the discovery list appears whatever the answer.
 */
@Composable
fun LocalNetworkExplainerScreen(onContinue: () -> Unit, modifier: Modifier = Modifier) {
    OnboardingScaffold(
        modifier = modifier,
        bottomBar = {
            PrimaryButton(
                text = stringResource(R.string.onboarding_local_network_continue_button),
                onClick = onContinue,
                modifier = Modifier.testTag("onboarding.permission.continue"),
            )
        },
    ) {
        OnboardingSymbol(Icons.Rounded.Wifi)
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp)) {
            OnboardingTitle(
                text = stringResource(R.string.onboarding_local_network_title),
                modifier = Modifier.testTag("onboarding.permission.title"),
            )
            Text(
                text = stringResource(R.string.onboarding_local_network_body),
                style = Tokens.Typography.body.textStyle,
                color = TelemoteTheme.colors.textSecondary,
            )
        }
        TelemoteCard {
            Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.lg.dp)) {
                OnboardingPoint(Icons.Rounded.Home, stringResource(R.string.onboarding_local_network_point_home))
                OnboardingPoint(Icons.Rounded.Shield, stringResource(R.string.onboarding_local_network_point_private))
            }
        }
        OnboardingPoint(
            icon = Icons.Rounded.TouchApp,
            text = stringResource(R.string.onboarding_android_local_network_next_step),
            modifier = Modifier.testTag("onboarding.permission.nextStep"),
        )
    }
}
