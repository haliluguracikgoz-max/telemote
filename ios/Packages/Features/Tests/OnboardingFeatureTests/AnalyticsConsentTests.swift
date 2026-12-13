import Foundation
import Testing

@testable import OnboardingFeature

/// A consent store as a consent step sees it: asked until an answer is stored, unless it is a store
/// that keeps saying it needs one.
@MainActor
private final class FakeConsent {
    var isNeeded: Bool
    private(set) var answers: [Bool] = []
    private(set) var reads = 0
    private let keepsAsking: Bool

    init(isNeeded: Bool, keepsAsking: Bool = false) {
        self.isNeeded = isNeeded
        self.keepsAsking = keepsAsking
    }

    var analytics: AnalyticsConsentPrompt {
        AnalyticsConsentPrompt(isNeeded: { self.read() }, record: { self.save($0) })
    }

    var measurement: MeasurementConsentPrompt {
        MeasurementConsentPrompt(isNeeded: { self.read() }, record: { self.save($0) })
    }

    private func read() -> Bool {
        reads += 1
        return isNeeded
    }

    private func save(_ isAllowed: Bool) {
        answers.append(isAllowed)
        if !keepsAsking {
            isNeeded = false
        }
    }
}

/// Whether the user is signed in, as the app's session would answer.
@MainActor
private final class SignInState {
    var isSignedIn: Bool

    init(_ isSignedIn: Bool) {
        self.isSignedIn = isSignedIn
    }
}

@MainActor
private func makeModel(
    store: InMemoryOnboardingProgressStore = InMemoryOnboardingProgressStore(),
    signedIn: SignInState,
    measurement: FakeConsent,
    analytics: FakeConsent
) -> OnboardingModel {
    OnboardingModel(
        store: store,
        discovery: .test(FakeDiscovery(), clock: TestClock()),
        isSignedIn: { signedIn.isSignedIn },
        measurementConsent: measurement.measurement,
        analyticsConsent: analytics.analytics,
        routes: RouteRecorder().onboardingRoutes
    )
}

/// Outside the Apple Ads consent regions: only the usage and diagnostics step can show.
@MainActor
private func makeModel(
    store: InMemoryOnboardingProgressStore = InMemoryOnboardingProgressStore(),
    signedIn: SignInState,
    analytics: FakeConsent
) -> OnboardingModel {
    makeModel(store: store, signedIn: signedIn, measurement: FakeConsent(isNeeded: false), analytics: analytics)
}

@MainActor
@Suite("Onboarding: usage and diagnostics consent")
struct AnalyticsConsentTests {
    @Test func everyStorefrontIsAskedRightAfterSignIn() {
        let session = SignInState(false)
        let analytics = FakeConsent(isNeeded: true)
        let model = makeModel(signedIn: session, analytics: analytics)

        model.continueFromWelcome()
        #expect(model.step == .signIn)
        #expect(analytics.reads == 0)

        session.isSignedIn = true
        model.signInCompleted()
        #expect(model.step == .analyticsConsent)
        #expect(analytics.answers.isEmpty)

        model.answerAnalyticsConsent(isAllowed: true)
        #expect(analytics.answers == [true])
        #expect(model.step == .localNetwork)
    }

    @Test func consentRegionsAnswerTheAppleAdsChoiceFirst() {
        let measurement = FakeConsent(isNeeded: true)
        let analytics = FakeConsent(isNeeded: true)
        let model = makeModel(signedIn: SignInState(true), measurement: measurement, analytics: analytics)
        model.continueFromWelcome()
        #expect(model.step == .measurementConsent)

        model.answerMeasurementConsent(isAllowed: false)
        #expect(model.step == .analyticsConsent)
        #expect(measurement.answers == [false])
        #expect(analytics.answers.isEmpty)

        model.answerAnalyticsConsent(isAllowed: true)
        #expect(model.step == .localNetwork)
        #expect(measurement.answers == [false])
        #expect(analytics.answers == [true])
    }

    @Test(arguments: [true, false])
    func bothAnswersAreStoredAndGoOnTheSameWay(isAllowed: Bool) {
        let analytics = FakeConsent(isNeeded: true)
        let model = makeModel(signedIn: SignInState(true), analytics: analytics)
        model.continueFromWelcome()
        model.answerAnalyticsConsent(isAllowed: isAllowed)
        #expect(analytics.answers == [isAllowed])
        #expect(model.step == .localNetwork)
    }

    @Test func nothingIsRecordedBeforeTheAnswer() {
        let store = InMemoryOnboardingProgressStore()
        let analytics = FakeConsent(isNeeded: true)
        let model = makeModel(store: store, signedIn: SignInState(true), analytics: analytics)
        model.continueFromWelcome()
        #expect(model.step == .analyticsConsent)

        // The app is closed on the step without an answer, then opened again.
        let relaunched = makeModel(store: store, signedIn: SignInState(true), analytics: analytics)
        #expect(relaunched.step == .analyticsConsent)
        #expect(analytics.answers.isEmpty)
        #expect(analytics.isNeeded)
    }

    @Test func noStepOnceTheUserAnswered() {
        let analytics = FakeConsent(isNeeded: false)
        let model = makeModel(signedIn: SignInState(true), analytics: analytics)
        model.continueFromWelcome()
        #expect(model.step == .localNetwork)
        #expect(analytics.answers.isEmpty)
    }

    @Test func eachAnswerCountsOnlyOnItsOwnStep() {
        let measurement = FakeConsent(isNeeded: true)
        let analytics = FakeConsent(isNeeded: true)
        let model = makeModel(signedIn: SignInState(true), measurement: measurement, analytics: analytics)
        model.answerAnalyticsConsent(isAllowed: true)
        #expect(model.step == .welcome)

        model.continueFromWelcome()
        model.answerAnalyticsConsent(isAllowed: true)
        #expect(model.step == .measurementConsent)
        #expect(analytics.answers.isEmpty)

        model.answerMeasurementConsent(isAllowed: true)
        model.answerMeasurementConsent(isAllowed: false)
        model.answerAnalyticsConsent(isAllowed: false)
        model.answerAnalyticsConsent(isAllowed: true)
        #expect(measurement.answers == [true])
        #expect(analytics.answers == [false])
    }

    @Test func storesThatKeepAskingDoNotHoldTheFlow() {
        let measurement = FakeConsent(isNeeded: true, keepsAsking: true)
        let analytics = FakeConsent(isNeeded: true, keepsAsking: true)
        let model = makeModel(signedIn: SignInState(true), measurement: measurement, analytics: analytics)
        model.continueFromWelcome()
        model.answerMeasurementConsent(isAllowed: true)
        #expect(model.step == .analyticsConsent)
        model.answerAnalyticsConsent(isAllowed: false)
        #expect(model.step == .localNetwork)
    }

    @Test func aRelaunchBeforeAnsweringAsksAgain() {
        let store = InMemoryOnboardingProgressStore(OnboardingProgress(hasSeenWelcome: true))
        let analytics = FakeConsent(isNeeded: true)
        let first = makeModel(store: store, signedIn: SignInState(true), analytics: analytics)
        #expect(first.step == .analyticsConsent)

        let second = makeModel(store: store, signedIn: SignInState(true), analytics: analytics)
        #expect(second.step == .analyticsConsent)
        second.answerAnalyticsConsent(isAllowed: true)

        let third = makeModel(store: store, signedIn: SignInState(true), analytics: analytics)
        #expect(third.step == .localNetwork)
    }

    @Test func aRelaunchPastTheExplainerNeverAsks() {
        let progress = OnboardingProgress(hasSeenWelcome: true, hasSeenLocalNetworkExplainer: true)
        let store = InMemoryOnboardingProgressStore(progress)
        let analytics = FakeConsent(isNeeded: true)
        let model = makeModel(store: store, signedIn: SignInState(true), analytics: analytics)
        #expect(model.step == .discovery)
        #expect(analytics.reads == 0)
    }

    @Test func signedOutLaunchesDoNotAskYet() {
        let store = InMemoryOnboardingProgressStore(OnboardingProgress(hasSeenWelcome: true))
        let analytics = FakeConsent(isNeeded: true)
        let model = makeModel(store: store, signedIn: SignInState(false), analytics: analytics)
        #expect(model.step == .signIn)
        #expect(analytics.reads == 0)
    }

    @Test func theStepsComeAfterSignInAndBeforeTheExplainer() {
        let welcomed = OnboardingProgress(hasSeenWelcome: true)
        let pastExplainer = OnboardingProgress(hasSeenWelcome: true, hasSeenLocalNetworkExplainer: true)
        let both = OnboardingModel.firstStep(
            for: welcomed,
            isSignedIn: true,
            needsMeasurementConsent: true,
            needsAnalyticsConsent: true
        )
        let analyticsOnly = OnboardingModel.firstStep(for: welcomed, isSignedIn: true, needsAnalyticsConsent: true)
        let signedOut = OnboardingModel.firstStep(for: welcomed, isSignedIn: false, needsAnalyticsConsent: true)
        let resumed = OnboardingModel.firstStep(for: pastExplainer, isSignedIn: true, needsAnalyticsConsent: true)
        #expect(both == .measurementConsent)
        #expect(analyticsOnly == .analyticsConsent)
        #expect(signedOut == .signIn)
        #expect(resumed == .discovery)
    }
}
