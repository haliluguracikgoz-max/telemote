package app.telemote.features.onboarding

import androidx.lifecycle.ViewModel
import app.telemote.core.TVProtocol
import app.telemote.features.onboarding.discovery.DiscoveryDependencies
import app.telemote.features.onboarding.discovery.TVBrandName
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A reason to use the app, on the value screen. Each one names something that works in this build;
 * nothing is announced ahead of time.
 */
enum class WelcomeHighlight {
    /** The brands this build can control, as plain text. */
    SupportedBrands,

    /** TVs on the Wi-Fi network are found automatically. */
    AutomaticDiscovery,

    /** The Demo TV works without a TV. */
    DemoTv,

    /** No ads, no tracking. */
    Privacy,
}

/** What the value screen shows, built from what this build really supports. */
data class WelcomeContent(val highlights: List<WelcomeHighlight>, val brandNames: List<String>) {
    companion object {
        /**
         * The brand names come in a fixed order ("Samsung", "LG", ...); the screen formats them as a
         * list in the user's language.
         */
        fun of(supportedProtocols: Set<TVProtocol>, isDemoAvailable: Boolean): WelcomeContent {
            val brandNames = TVProtocol.entries
                .filter { it in supportedProtocols }
                .flatMap { TVBrandName.names(it) }
            val highlights = buildList {
                if (brandNames.isNotEmpty()) add(WelcomeHighlight.SupportedBrands)
                add(WelcomeHighlight.AutomaticDiscovery)
                if (isDemoAvailable) add(WelcomeHighlight.DemoTv)
                add(WelcomeHighlight.Privacy)
            }
            return WelcomeContent(highlights, brandNames)
        }
    }
}

/**
 * The usage and diagnostics consent step of the first run (ADR 0004, #25): whether to show it and
 * where the answer goes. It is asked once, in every storefront, and nothing is recorded before the
 * answer. The app builds it from its consent store, the one the Settings switch and the event queue
 * also go through, so every reader sees the answer at once.
 */
class AnalyticsConsentPrompt(
    /**
     * True while the step should show: the user has not answered yet. Read when the flow reaches the
     * step after sign-in, and at a launch that resumes at or before it, so it must answer at once
     * without waiting on the network.
     */
    val isNeeded: () -> Boolean,
    /** Stores the answer: true for Share, false for Don't Share. */
    val record: (isAllowed: Boolean) -> Unit,
) {
    companion object {
        /** Never shows the step: previews, UI tests, and launches where the app does not ask. */
        val NotNeeded = AnalyticsConsentPrompt(isNeeded = { false }, record = {})
    }
}

/** A step of the first-run flow. */
enum class OnboardingStep {
    /** The value screen. */
    Welcome,

    /** Sign-in, shown by the app (the auth feature), which calls [OnboardingViewModel.signInCompleted]. */
    SignIn,

    /** The usage and diagnostics consent (ADR 0004), only while [AnalyticsConsentPrompt.isNeeded]. */
    AnalyticsConsent,

    /**
     * The local network explainer, before the system asks for "Nearby devices" access: only where
     * the app must ask (Android 17 and later, while access is not granted).
     */
    LocalNetwork,

    /** The live discovery list, including the denied-permission recovery. */
    Discovery,
}

/**
 * The first-run flow (spec §8.1, ADR 0001, ADR 0005): the value screen, sign-in (shown by the app),
 * the usage and diagnostics consent, the local network explainer, then the live discovery list. The
 * value screen, the consent step and the explainer are shown once; the list stays until a TV is
 * paired. The discovery list has its own view model ([app.telemote.features.onboarding.discovery.DiscoveryListViewModel]).
 *
 * @param isSignedIn read when the value screen ends; when false the flow stops at [OnboardingStep.SignIn].
 * @param analyticsConsent read once the user is signed in and before the explainer was seen, to decide
 *   whether the consent step comes first. A launch reads it only when the first run stopped at or
 *   before that step.
 * @param needsLocalNetworkRequest whether the app must still ask for local network access (Android
 *   17 and later, not granted yet). Read when the flow reaches the explainer: when false the
 *   explainer is skipped and counts as seen.
 */
class OnboardingViewModel(
    private val store: OnboardingProgressStore,
    discovery: DiscoveryDependencies,
    private val isSignedIn: () -> Boolean,
    private val analyticsConsent: AnalyticsConsentPrompt = AnalyticsConsentPrompt.NotNeeded,
    private val needsLocalNetworkRequest: () -> Boolean = { false },
) : ViewModel() {
    private var progress: OnboardingProgress = store.load()

    val welcome: WelcomeContent = WelcomeContent.of(discovery.supportedProtocols, discovery.isDemoAvailable)

    private val mutableStep: MutableStateFlow<OnboardingStep>
    private val mutableNeedsOnboarding = MutableStateFlow(!progress.isCompleted)

    /** The step to show. */
    val step: StateFlow<OnboardingStep>

    /** False once onboarding was completed: the app goes to its main screen. */
    val needsOnboarding: StateFlow<Boolean> = mutableNeedsOnboarding.asStateFlow()

    init {
        // A launch asks only when the first run stopped at or before the consent step: past the
        // explainer it was answered or not needed.
        val signedIn = isSignedIn()
        val asksConsent = signedIn && progress.hasSeenWelcome && !progress.hasSeenLocalNetworkExplainer
        val first = firstStep(
            progress,
            isSignedIn = signedIn,
            needsAnalyticsConsent = asksConsent && analyticsConsent.isNeeded(),
        )
        mutableStep = MutableStateFlow(resolved(first))
        step = mutableStep.asStateFlow()
    }

    /** The current progress, for tests and the app's diagnostics. */
    val currentProgress: OnboardingProgress get() = progress

    /** The value screen's button. */
    fun continueFromWelcome() {
        if (mutableStep.value != OnboardingStep.Welcome) return
        save(progress.copy(hasSeenWelcome = true))
        mutableStep.value = resolved(stepAfterWelcome(isSignedIn()))
    }

    /** The app calls this when sign-in succeeded during onboarding. */
    fun signInCompleted() {
        if (mutableStep.value != OnboardingStep.SignIn) return
        mutableStep.value = resolved(stepAfterWelcome(isSignedIn = true))
    }

    /**
     * The consent step's two buttons, Share (true) and Don't Share (false): the answer is stored,
     * and both go on to the explainer. Nothing is recorded before this call.
     */
    fun answerAnalyticsConsent(isAllowed: Boolean) {
        if (mutableStep.value != OnboardingStep.AnalyticsConsent) return
        analyticsConsent.record(isAllowed)
        mutableStep.value = resolved(stepAfterWelcome(progress, isSignedIn = true))
    }

    /**
     * The explainer's button, after the system asked for access (whatever the answer): the
     * discovery list appears and reports a refusal itself.
     */
    fun continueFromLocalNetwork() {
        if (mutableStep.value != OnboardingStep.LocalNetwork) return
        save(progress.copy(hasSeenLocalNetworkExplainer = true))
        mutableStep.value = OnboardingStep.Discovery
    }

    /** The app calls this when a TV was paired: onboarding is saved as complete, once. */
    fun complete() {
        if (progress.isCompleted) return
        save(progress.copy(isCompleted = true))
        mutableNeedsOnboarding.value = false
    }

    /** Asks for consent only once the user is signed in, and only before the explainer. */
    private fun stepAfterWelcome(isSignedIn: Boolean): OnboardingStep {
        val asksConsent = isSignedIn && !progress.hasSeenLocalNetworkExplainer
        return stepAfterWelcome(
            progress,
            isSignedIn = isSignedIn,
            needsAnalyticsConsent = asksConsent && analyticsConsent.isNeeded(),
        )
    }

    /**
     * The explainer shows only where the app must ask for access; elsewhere it counts as seen and
     * the list comes next.
     */
    private fun resolved(step: OnboardingStep): OnboardingStep {
        if (step != OnboardingStep.LocalNetwork || needsLocalNetworkRequest()) return step
        save(progress.copy(hasSeenLocalNetworkExplainer = true))
        return OnboardingStep.Discovery
    }

    private fun save(next: OnboardingProgress) {
        if (next == progress) return
        progress = next
        store.save(next)
    }

    companion object {
        internal fun firstStep(
            progress: OnboardingProgress,
            isSignedIn: Boolean,
            needsAnalyticsConsent: Boolean = false,
        ): OnboardingStep {
            if (!progress.hasSeenWelcome) return OnboardingStep.Welcome
            return stepAfterWelcome(progress, isSignedIn, needsAnalyticsConsent)
        }

        /** After sign-in, the consent step comes first when it is still needed, then the explainer. */
        internal fun stepAfterWelcome(
            progress: OnboardingProgress,
            isSignedIn: Boolean,
            needsAnalyticsConsent: Boolean = false,
        ): OnboardingStep {
            if (!isSignedIn) return OnboardingStep.SignIn
            // The consent step comes before the explainer: once the explainer was seen, it was
            // answered or not needed.
            if (progress.hasSeenLocalNetworkExplainer) return OnboardingStep.Discovery
            return if (needsAnalyticsConsent) OnboardingStep.AnalyticsConsent else OnboardingStep.LocalNetwork
        }
    }
}
