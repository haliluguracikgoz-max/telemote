package app.telemote.features.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.telemote.core.TVDevice
import app.telemote.features.onboarding.discovery.DiscoveryHelpRequest
import app.telemote.features.onboarding.discovery.DiscoveryListScreen
import app.telemote.features.onboarding.discovery.DiscoveryListViewModel

/**
 * The first run (spec §8.1, ADR 0001, ADR 0005): the value screen, sign-in, the usage and
 * diagnostics consent (ADR 0004), the local network explainer with Android's permission request,
 * and the live discovery list, as [viewModel] steps through them.
 *
 * The app owns both view models and shows the sign-in screen: when sign-in succeeds it calls
 * [OnboardingViewModel.signInCompleted], and once a TV is paired it calls [OnboardingViewModel.complete].
 *
 * ```
 * OnboardingFlow(
 *     viewModel = onboarding,
 *     discovery = discoveryList,
 *     onSelectTV = { device -> navigator.pair(device) },
 *     onNeedHelp = { request -> navigator.troubleshoot(request) },
 *     onTryDemo = { navigator.demo() },
 * ) {
 *     SignInScreen(...)
 * }
 * ```
 *
 * @param openSettings opens the app's page in the Settings app; null opens the system's App info page.
 */
@Composable
fun OnboardingFlow(
    viewModel: OnboardingViewModel,
    discovery: DiscoveryListViewModel,
    onSelectTV: (TVDevice) -> Unit,
    onNeedHelp: (DiscoveryHelpRequest) -> Unit,
    onTryDemo: () -> Unit,
    modifier: Modifier = Modifier,
    openSettings: (() -> Unit)? = null,
    signIn: @Composable () -> Unit,
) {
    val step by viewModel.step.collectAsStateWithLifecycle()
    // Steps slide forward, toward the start edge: to the left, and to the right in Arabic.
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val continueFromExplainer = rememberLocalNetworkPermissionRequest(onFinished = viewModel::continueFromLocalNetwork)
    AnimatedContent(
        targetState = step,
        modifier = modifier,
        transitionSpec = {
            (slideInHorizontally { width -> forward * width } + fadeIn())
                .togetherWith(slideOutHorizontally { width -> -forward * width } + fadeOut())
        },
        label = "onboarding step",
    ) { current ->
        when (current) {
            OnboardingStep.Welcome -> WelcomeScreen(content = viewModel.welcome, onContinue = viewModel::continueFromWelcome)
            OnboardingStep.SignIn -> signIn()
            OnboardingStep.AnalyticsConsent -> AnalyticsConsentScreen(onAnswer = viewModel::answerAnalyticsConsent)
            OnboardingStep.LocalNetwork -> LocalNetworkExplainerScreen(onContinue = continueFromExplainer)
            OnboardingStep.Discovery -> DiscoveryListScreen(
                viewModel = discovery,
                onSelectTV = onSelectTV,
                onNeedHelp = onNeedHelp,
                onTryDemo = onTryDemo,
                openSettings = openSettings,
            )
        }
    }
}
