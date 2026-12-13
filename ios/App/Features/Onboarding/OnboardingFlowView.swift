import DesignSystem
import OnboardingFeature
import SwiftUI

/// The first run (spec §8.1, ADR 0001): the value screen, sign-in, the consent steps (Apple Ads
/// measurement where it is needed, #23; usage and diagnostics everywhere, ADR 0004), the local
/// network explainer and the live discovery list, as `OnboardingModel` steps through them.
///
/// The app owns the model and provides the sign-in screen: when sign-in succeeds it calls
/// `model.signInCompleted()`, and once a TV is paired it calls `model.complete()`.
///
/// ```swift
/// OnboardingFlowView(model: onboarding, openSettings: SystemSettings.open) {
///     SignInFlowView(session: session)
/// }
/// ```
struct OnboardingFlowView<SignIn: View>: View {
    let model: OnboardingModel
    /// Opens the app's page in the Settings app (the local network switch is there).
    let openSettings: @MainActor () -> Void
    private let signIn: SignIn

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    init(
        model: OnboardingModel,
        openSettings: @escaping @MainActor () -> Void,
        @ViewBuilder signIn: () -> SignIn
    ) {
        self.model = model
        self.openSettings = openSettings
        self.signIn = signIn()
    }

    var body: some View {
        ZStack {
            switch model.step {
            case .welcome:
                WelcomeView(content: model.welcome) {
                    model.continueFromWelcome()
                }
                .transition(stepTransition)
            case .signIn:
                signIn
                    .transition(stepTransition)
            case .measurementConsent:
                MeasurementConsentView { isAllowed in
                    model.answerMeasurementConsent(isAllowed: isAllowed)
                }
                .transition(stepTransition)
            case .analyticsConsent:
                AnalyticsConsentView { isAllowed in
                    model.answerAnalyticsConsent(isAllowed: isAllowed)
                }
                .transition(stepTransition)
            case .localNetwork:
                LocalNetworkExplainerView {
                    model.continueFromLocalNetwork()
                }
                .transition(stepTransition)
            case .discovery:
                DiscoveryListView(model: model.discovery, openSettings: openSettings)
                    .transition(stepTransition)
            }
        }
        .animation(stepAnimation, value: model.step)
    }

    private var stepAnimation: Animation {
        reduceMotion ? .easeInOut(duration: Tokens.Motion.normal) : .smooth(duration: 0.4)
    }

    /// Steps slide forward (mirrored in right-to-left languages); with Reduce Motion they fade.
    private var stepTransition: AnyTransition {
        if reduceMotion {
            return .opacity
        }
        return .asymmetric(
            insertion: .move(edge: .trailing).combined(with: .opacity),
            removal: .move(edge: .leading).combined(with: .opacity)
        )
    }
}
