import Foundation
import Observation
import RemoteCore

/// A reason to use the app, on the value screen. Each one names something that works in this
/// build; nothing is announced ahead of time.
public enum WelcomeHighlight: String, Hashable, Sendable, CaseIterable, Identifiable {
    /// The brands this build can control, as plain text.
    case supportedBrands
    /// TVs on the Wi-Fi network are found automatically.
    case automaticDiscovery
    /// The Demo TV works without a TV.
    case demoTV
    /// No ads, no tracking.
    case privacy

    public var id: String { rawValue }
}

/// What the value screen shows, built from what this build really supports.
public struct WelcomeContent: Hashable, Sendable {
    public let highlights: [WelcomeHighlight]
    /// The brand names for the compatibility line, in a fixed order ("Samsung", "LG", ...). Format
    /// them as a localized list in the view.
    public let brandNames: [String]

    public init(supportedProtocols: Set<TVProtocol>, isDemoAvailable: Bool) {
        let brandNames = TVProtocol.allCases
            .filter { supportedProtocols.contains($0) }
            .flatMap { TVBrandName.names(for: $0) }
        var highlights: [WelcomeHighlight] = []
        if !brandNames.isEmpty {
            highlights.append(.supportedBrands)
        }
        highlights.append(.automaticDiscovery)
        if isDemoAvailable {
            highlights.append(.demoTV)
        }
        highlights.append(.privacy)
        self.highlights = highlights
        self.brandNames = brandNames
    }
}

/// Where onboarding hands off. The app wires each route.
public struct OnboardingRoutes: Sendable {
    /// The user picked a TV: start pairing. Call `OnboardingModel.complete()` once it is paired.
    public var selectTV: @MainActor @Sendable (TVDevice) -> Void
    /// Open the troubleshooting center.
    public var needHelp: @MainActor @Sendable (DiscoveryHelpRequest) -> Void
    /// Open the Demo TV.
    public var tryDemo: @MainActor @Sendable () -> Void
    /// Onboarding is complete and saved: show the main screen.
    public var finished: @MainActor @Sendable () -> Void

    public init(
        selectTV: @escaping @MainActor @Sendable (TVDevice) -> Void,
        needHelp: @escaping @MainActor @Sendable (DiscoveryHelpRequest) -> Void,
        tryDemo: @escaping @MainActor @Sendable () -> Void,
        finished: @escaping @MainActor @Sendable () -> Void
    ) {
        self.selectTV = selectTV
        self.needHelp = needHelp
        self.tryDemo = tryDemo
        self.finished = finished
    }

    /// Routes that do nothing, for previews.
    public static var unhandled: OnboardingRoutes {
        OnboardingRoutes(selectTV: { _ in }, needHelp: { _ in }, tryDemo: {}, finished: {})
    }
}

/// The first-run flow (spec §8.1, ADR 0001): the value screen, sign-in (shown by the app), the
/// consent steps, the local network explainer, then the live discovery list. The consent steps are
/// the Apple Ads measurement where it is needed (#23), then usage and diagnostics in every
/// storefront (ADR 0004). The value screen, the consent steps and the explainer are shown once; the
/// list stays until a TV is paired.
@MainActor
@Observable
public final class OnboardingModel {
    public enum Step: Hashable, Sendable {
        /// The value screen.
        case welcome
        /// Sign-in, shown by the app (AuthFeature), which calls `signInCompleted()`.
        case signIn
        /// The Apple Ads measurement consent, only while `MeasurementConsentPrompt.isNeeded()`.
        case measurementConsent
        /// The usage and diagnostics consent (ADR 0004), in every storefront, only while
        /// `AnalyticsConsentPrompt.isNeeded()`.
        case analyticsConsent
        /// The local network explainer, before the iOS prompt.
        case localNetwork
        /// The live discovery list, including the denied-permission recovery.
        case discovery
    }

    public private(set) var step: Step
    public private(set) var progress: OnboardingProgress
    public let welcome: WelcomeContent
    public let discovery: DiscoveryListModel

    @ObservationIgnored private let store: any OnboardingProgressStore
    @ObservationIgnored private let isSignedIn: @MainActor () -> Bool
    @ObservationIgnored private let measurementConsent: MeasurementConsentPrompt
    @ObservationIgnored private let analyticsConsent: AnalyticsConsentPrompt
    @ObservationIgnored private let routes: OnboardingRoutes

    /// - Parameters:
    ///   - isSignedIn: Read when the value screen ends; when false the flow stops at `.signIn`.
    ///   - measurementConsent: Read once the user is signed in and before the explainer was seen, to
    ///     decide whether the consent step comes first. A launch reads it only when the first run
    ///     stopped at or before that step.
    ///   - analyticsConsent: Read the same way, for the usage and diagnostics step that follows.
    public init(
        store: any OnboardingProgressStore,
        discovery dependencies: DiscoveryDependencies,
        isSignedIn: @escaping @MainActor () -> Bool,
        measurementConsent: MeasurementConsentPrompt = .notNeeded,
        analyticsConsent: AnalyticsConsentPrompt = .notNeeded,
        routes: OnboardingRoutes
    ) {
        let progress = store.load()
        self.store = store
        self.isSignedIn = isSignedIn
        self.measurementConsent = measurementConsent
        self.analyticsConsent = analyticsConsent
        self.routes = routes
        self.progress = progress
        welcome = WelcomeContent(
            supportedProtocols: dependencies.supportedProtocols,
            isDemoAvailable: dependencies.isDemoAvailable
        )
        discovery = DiscoveryListModel(
            dependencies: dependencies,
            routes: DiscoveryRoutes(selectTV: routes.selectTV, needHelp: routes.needHelp, tryDemo: routes.tryDemo)
        )
        // A launch asks only when the first run stopped at or before the consent steps: past the
        // explainer they were answered or not needed, and at launch the storefront may not be known
        // yet, which would count as a consent region for Apple Ads measurement.
        let signedIn = isSignedIn()
        let asksConsent = signedIn && progress.hasSeenWelcome && !progress.hasSeenLocalNetworkExplainer
        step = OnboardingModel.firstStep(
            for: progress,
            isSignedIn: signedIn,
            needsMeasurementConsent: asksConsent && measurementConsent.isNeeded(),
            needsAnalyticsConsent: asksConsent && analyticsConsent.isNeeded()
        )
    }

    /// False once onboarding was completed: the app goes straight to its main screen.
    public var needsOnboarding: Bool { !progress.isCompleted }

    /// The value screen's button.
    public func continueFromWelcome() {
        guard step == .welcome else { return }
        progress.hasSeenWelcome = true
        store.save(progress)
        step = stepAfterWelcome(isSignedIn: isSignedIn())
    }

    /// The app calls this when sign-in succeeded during onboarding.
    public func signInCompleted() {
        guard step == .signIn else { return }
        step = stepAfterWelcome(isSignedIn: true)
    }

    /// The Apple Ads step's two buttons, Allow (`true`) and Don't Allow (`false`): the answer is
    /// stored, and both go on to the same next step.
    public func answerMeasurementConsent(isAllowed: Bool) {
        guard step == .measurementConsent else { return }
        measurementConsent.record(isAllowed)
        step = Self.stepAfterWelcome(progress, isSignedIn: true, needsAnalyticsConsent: analyticsConsent.isNeeded())
    }

    /// The usage and diagnostics step's two buttons, Share (`true`) and Don't Share (`false`): the
    /// answer is stored, and both go on to the explainer. Nothing is recorded before this call.
    public func answerAnalyticsConsent(isAllowed: Bool) {
        guard step == .analyticsConsent else { return }
        analyticsConsent.record(isAllowed)
        step = Self.stepAfterWelcome(progress, isSignedIn: true)
    }

    /// The explainer's button: the discovery list appears and its scan triggers the iOS prompt.
    public func continueFromLocalNetwork() {
        guard step == .localNetwork else { return }
        progress.hasSeenLocalNetworkExplainer = true
        store.save(progress)
        step = .discovery
    }

    /// The app calls this when a TV was paired: onboarding is saved as complete, then `finished`
    /// runs once.
    public func complete() {
        guard !progress.isCompleted else { return }
        progress.isCompleted = true
        store.save(progress)
        routes.finished()
    }

    /// Asks for consent only once the user is signed in, and only before the explainer.
    private func stepAfterWelcome(isSignedIn: Bool) -> Step {
        let asksConsent = isSignedIn && !progress.hasSeenLocalNetworkExplainer
        return Self.stepAfterWelcome(
            progress,
            isSignedIn: isSignedIn,
            needsMeasurementConsent: asksConsent && measurementConsent.isNeeded(),
            needsAnalyticsConsent: asksConsent && analyticsConsent.isNeeded()
        )
    }

    nonisolated static func firstStep(
        for progress: OnboardingProgress,
        isSignedIn: Bool,
        needsMeasurementConsent: Bool = false,
        needsAnalyticsConsent: Bool = false
    ) -> Step {
        guard progress.hasSeenWelcome else { return .welcome }
        return stepAfterWelcome(
            progress,
            isSignedIn: isSignedIn,
            needsMeasurementConsent: needsMeasurementConsent,
            needsAnalyticsConsent: needsAnalyticsConsent
        )
    }

    /// After sign-in, the consent steps still needed come first, Apple Ads measurement before usage
    /// and diagnostics, then the explainer.
    nonisolated static func stepAfterWelcome(
        _ progress: OnboardingProgress,
        isSignedIn: Bool,
        needsMeasurementConsent: Bool = false,
        needsAnalyticsConsent: Bool = false
    ) -> Step {
        guard isSignedIn else { return .signIn }
        // The consent steps come before the explainer: once the explainer was seen, they were
        // answered or not needed.
        guard !progress.hasSeenLocalNetworkExplainer else { return .discovery }
        if needsMeasurementConsent {
            return .measurementConsent
        }
        return needsAnalyticsConsent ? .analyticsConsent : .localNetwork
    }
}
