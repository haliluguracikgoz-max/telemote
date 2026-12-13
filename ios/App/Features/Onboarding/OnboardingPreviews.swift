#if DEBUG
import OnboardingFeature
import SwiftUI

#Preview("Welcome") {
    WelcomeView(
        content: WelcomeContent(supportedProtocols: DiscoveryPreviewData.supportedProtocols, isDemoAvailable: true),
        onContinue: {}
    )
}

#Preview("Local network explainer") {
    LocalNetworkExplainerView(onContinue: {})
}

#Preview("Apple Ads measurement") {
    MeasurementConsentView { _ in }
}

#Preview("Usage and diagnostics") {
    AnalyticsConsentView { _ in }
}

#Preview("First run") {
    OnboardingFlowView(
        model: OnboardingModel(
            store: InMemoryOnboardingProgressStore(),
            discovery: DiscoveryPreviewData.dependencies(),
            isSignedIn: { true },
            routes: .unhandled
        ),
        openSettings: {},
        signIn: {
            EmptyView()
        }
    )
}
#endif
