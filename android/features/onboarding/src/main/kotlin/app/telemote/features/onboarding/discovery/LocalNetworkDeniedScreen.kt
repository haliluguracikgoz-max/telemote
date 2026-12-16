package app.telemote.features.onboarding.discovery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SignalWifiBad
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.PrimaryButton
import app.telemote.designsystem.SecondaryButton
import app.telemote.designsystem.TelemoteCard
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.features.onboarding.NumberedStep
import app.telemote.features.onboarding.OnboardingLink
import app.telemote.features.onboarding.OnboardingScaffold
import app.telemote.features.onboarding.OnboardingSymbol
import app.telemote.features.onboarding.OnboardingTitle
import app.telemote.l10n.R

/**
 * The recovery screen when local network access is off (spec §5; Android 17 and later): how to
 * allow "Nearby devices" in Settings, a button that opens the app's page there, and a re-check
 * (also automatic when the app comes back from Settings). Help and the Demo TV stay reachable.
 */
@Composable
internal fun LocalNetworkDeniedScreen(
    isRechecking: Boolean,
    isDemoAvailable: Boolean,
    onOpenSettings: () -> Unit,
    onCheckAgain: () -> Unit,
    onHelp: () -> Unit,
    onTryDemo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OnboardingScaffold(
        modifier = modifier,
        bottomBar = {
            PrimaryButton(
                text = stringResource(R.string.discovery_android_denied_open_settings),
                onClick = onOpenSettings,
                modifier = Modifier.testTag("discovery.denied.openSettings"),
            )
            SecondaryButton(
                text = stringResource(if (isRechecking) R.string.discovery_denied_checking else R.string.discovery_denied_check_again),
                onClick = onCheckAgain,
                isLoading = isRechecking,
                modifier = Modifier.testTag("discovery.denied.checkAgain"),
            )
        },
    ) {
        OnboardingSymbol(Icons.Rounded.SignalWifiBad, tint = TelemoteTheme.colors.warning)
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp)) {
            OnboardingTitle(
                text = stringResource(R.string.discovery_denied_title),
                modifier = Modifier.testTag("discovery.denied.title"),
            )
            Text(
                text = stringResource(R.string.discovery_denied_body),
                style = Tokens.Typography.body.textStyle,
                color = TelemoteTheme.colors.textSecondary,
            )
        }
        TelemoteCard {
            Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.lg.dp)) {
                NumberedStep(1, stringResource(R.string.discovery_android_denied_step_settings))
                NumberedStep(2, stringResource(R.string.discovery_android_denied_step_turn_on))
                NumberedStep(3, stringResource(R.string.discovery_denied_step_return))
            }
        }
        Column {
            OnboardingLink(
                text = stringResource(R.string.discovery_action_help),
                onClick = onHelp,
                modifier = Modifier.testTag("discovery.denied.help"),
            )
            if (isDemoAvailable) {
                OnboardingLink(
                    text = stringResource(R.string.discovery_action_demo),
                    onClick = onTryDemo,
                    modifier = Modifier.testTag("discovery.denied.demo"),
                )
            }
        }
    }
}
