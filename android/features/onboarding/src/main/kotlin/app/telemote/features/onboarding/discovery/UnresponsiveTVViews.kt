package app.telemote.features.onboarding.discovery

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.telemote.designsystem.TelemoteCard
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.features.onboarding.NumberedStep
import app.telemote.features.onboarding.OnboardingLink
import app.telemote.features.onboarding.SymbolRow
import app.telemote.l10n.R

/**
 * What to do about a TV that is on the network but does not respond: restart it, then wait. [waitStep]
 * says what happens after the restart.
 */
@Composable
internal fun RestartTVSteps(@StringRes waitStep: Int = R.string.discovery_not_responding_step_wait) {
    Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.lg.dp)) {
        NumberedStep(number = 1, text = stringResource(R.string.discovery_not_responding_step_restart))
        NumberedStep(number = 2, text = stringResource(waitStep))
    }
}

/**
 * A TV that does not respond, next to the TVs that were found: its name, its status, the steps to
 * restart it and help. It is no button like a found TV: connecting to it fails until it restarted.
 *
 * @param isAnnounced whether TalkBack speaks about the TV as the card appears.
 */
@Composable
internal fun UnresponsiveTVCard(tv: UnresponsiveTV, isAnnounced: Boolean, onHelp: () -> Unit) {
    val colors = TelemoteTheme.colors
    TelemoteCard(modifier = Modifier.discoveryCardBorder(colors)) {
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.lg.dp)) {
            SymbolRow(
                symbol = { DiscoveryCardSymbol(Icons.Rounded.Tv, tint = colors.warning) },
                modifier = Modifier
                    .semantics(mergeDescendants = true) {
                        if (isAnnounced) liveRegion = LiveRegionMode.Polite
                    }
                    .testTag("discovery.list.unresponsiveTV"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = tv.name, style = Tokens.Typography.headline.textStyle, color = colors.textPrimary)
                tv.brand?.takeIf { it != tv.name }?.let { brand ->
                    Text(text = brand, style = Tokens.Typography.subheadline.textStyle, color = colors.textSecondary)
                }
                DiscoveryCardNote(
                    icon = Icons.Rounded.Warning,
                    tint = colors.warning,
                    text = stringResource(R.string.discovery_not_responding_status),
                    textColor = colors.textSecondary,
                )
            }
            RestartTVSteps()
            OnboardingLink(
                text = stringResource(R.string.discovery_action_help),
                onClick = onHelp,
                modifier = Modifier.testTag("discovery.list.unresponsiveTV.help"),
            )
        }
    }
}

/** What is wrong, as a sentence about the TV: by the name of a saved TV, else by the brand. */
@Composable
internal fun unresponsiveTVMessage(tv: UnresponsiveTV): String {
    val brand = tv.brand
    // A brand such as "Android TV" already says TV: it stands alone in the sentence, like a name.
    return if (tv.savedName == null && brand != null && !brand.endsWith("TV")) {
        stringResource(R.string.discovery_not_responding_body_brand, brand)
    } else {
        stringResource(R.string.discovery_not_responding_body_name, tv.name)
    }
}
