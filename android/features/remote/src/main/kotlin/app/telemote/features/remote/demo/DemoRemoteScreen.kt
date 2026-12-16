// Ported from ios/App/Features/DemoTV/DemoRemoteScreen.swift.
package app.telemote.features.remote.demo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.telemote.designsystem.CappedFontScale
import app.telemote.designsystem.TelemoteTheme
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.features.remote.RemoteScreen
import app.telemote.features.remote.RemoteViewModel
import app.telemote.protocols.demotv.DemoTvStation
import app.telemote.l10n.R as L10n

/**
 * The remote for the Demo TV, with the virtual TV's screen above it in portrait and beside it in
 * landscape. Everything the remote does shows up on the screen: Play review and the store screenshots
 * use it, and so can anyone without a supported TV.
 *
 * Use it in place of [RemoteScreen] for a device whose protocol is the Demo TV's; the view model
 * follows the session as for any TV:
 *
 * ```kotlin
 * LaunchedEffect(remote) { remote.followSession(sessions.state) }
 * DemoRemoteScreen(remote, Modifier.padding(innerPadding))
 * ```
 *
 * The session reaches the same Demo TV through `DemoTvAdapter`, which the controller factory registers
 * with the brand adapters (`DemoTvStation.shared.controller(device)`). The screen gives the station
 * the apps' and channels' names in the user's language.
 */
@Composable
fun DemoRemoteScreen(
    viewModel: RemoteViewModel,
    modifier: Modifier = Modifier,
    station: DemoTvStation = DemoTvStation.shared,
) {
    val names = localizedDemoNames()
    LaunchedEffect(station, names) { station.useNames(names) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val device = state.device
    val controller = remember(station, device.id) { station.controller(device) }
    RemoteScreen(viewModel, modifier) {
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(Tokens.Spacing.sm.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DemoTvScreen(controller, Modifier.fillMaxWidth().weight(1f))
            DemoIntro()
        }
    }
}

/**
 * The line under the TV. The TV gets the height this line leaves, so the line stops growing at the
 * capped font size and may shrink to about the default size: two lines then hold it in every
 * language, and it is never cut short.
 */
@Composable
private fun DemoIntro() {
    CappedFontScale {
        val style = Tokens.Typography.footnote.textStyle.copy(
            color = TelemoteTheme.colors.textSecondary,
            textAlign = TextAlign.Center,
        )
        val size = style.fontSize
        BasicText(
            text = stringResource(L10n.string.demo_intro),
            modifier = Modifier.fillMaxWidth(),
            style = style,
            maxLines = INTRO_LINES,
            overflow = TextOverflow.Ellipsis,
            autoSize = if (size.isSpecified) {
                TextAutoSize.StepBased(minFontSize = size * INTRO_MINIMUM_SCALE, maxFontSize = size, stepSize = INTRO_STEP)
            } else {
                null
            },
        )
    }
}

private const val INTRO_LINES = 2
private const val INTRO_MINIMUM_SCALE = 0.7f
private val INTRO_STEP = 0.5.sp
