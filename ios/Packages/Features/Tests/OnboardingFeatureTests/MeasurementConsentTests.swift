import Foundation
import Testing

@testable import OnboardingFeature

/// Paywall's measurement choice store, as the consent step sees it: asked until an answer is
/// stored.
@MainActor
private final class FakeMeasurementChoices {
    var isNeeded: Bool
    private(set) var answers: [Bool] = []
    private(set) var reads = 0

    init(isNeeded: Bool) {
        self.isNeeded = isNeeded
    }

    var prompt: MeasurementConsentPrompt {
        MeasurementConsentPrompt(
            isNeeded: {
                self.reads += 1
                return self.isNeeded
            },
            record: { isAllowed in
                self.answers.append(isAllowed)
                self.isNeeded = false
            }
        )
    }
}

/// Whether the user is signed in, as the app's session would answer.
@MainActor
private final class SessionFlag {
    var isSignedIn: Bool

    init(_ isSignedIn: Bool) {
        self.isSignedIn = isSignedIn
    }
}

@MainActor
private func makeModel(
    store: InMemoryOnboardingProgressStore = InMemoryOnboardingProgressStore(),
    session: SessionFlag,
    choices: FakeMeasurementChoices
) -> OnboardingModel {
    OnboardingModel(
        store: store,
        discovery: .test(FakeDiscovery(), clock: TestClock()),
        isSignedIn: { session.isSignedIn },
        measurementConsent: choices.prompt,
        routes: RouteRecorder().onboardingRoutes
    )
}

@MainActor
@Suite("Onboarding: Apple Ads measurement consent")
struct MeasurementConsentTests {
    @Test func signedOutUsersAreAskedRightAfterSignIn() {
        let session = SessionFlag(false)
        let choices = FakeMeasurementChoices(isNeeded: true)
        let model = makeModel(session: session, choices: choices)

        model.continueFromWelcome()
        #expect(model.step == .signIn)
        #expect(choices.reads == 0)

        session.isSignedIn = true
        model.signInCompleted()
        #expect(model.step == .measurementConsent)

        model.answerMeasurementConsent(isAllowed: true)
        #expect(choices.answers == [true])
        #expect(model.step == .localNetwork)
    }

    @Test func signedInUsersAreAskedAfterTheValueScreen() {
        let model = makeModel(session: SessionFlag(true), choices: FakeMeasurementChoices(isNeeded: true))
        #expect(model.step == .welcome)
        model.continueFromWelcome()
        #expect(model.step == .measurementConsent)
    }

    @Test func noStepWhenTheConsentIsNotNeeded() {
        let choices = FakeMeasurementChoices(isNeeded: false)
        let model = makeModel(session: SessionFlag(true), choices: choices)
        model.continueFromWelcome()
        #expect(model.step == .localNetwork)
        #expect(choices.answers.isEmpty)
    }

    @Test(arguments: [true, false])
    func bothAnswersAreStoredAndGoOnTheSameWay(isAllowed: Bool) {
        let choices = FakeMeasurementChoices(isNeeded: true)
        let model = makeModel(session: SessionFlag(true), choices: choices)
        model.continueFromWelcome()
        model.answerMeasurementConsent(isAllowed: isAllowed)
        #expect(choices.answers == [isAllowed])
        #expect(model.step == .localNetwork)
    }

    @Test func theAnswerCountsOnlyOnItsOwnStep() {
        let choices = FakeMeasurementChoices(isNeeded: true)
        let model = makeModel(session: SessionFlag(true), choices: choices)
        model.answerMeasurementConsent(isAllowed: true)
        #expect(model.step == .welcome)
        #expect(choices.answers.isEmpty)

        model.continueFromWelcome()
        model.answerMeasurementConsent(isAllowed: false)
        model.answerMeasurementConsent(isAllowed: true)
        #expect(choices.answers == [false])
    }

    @Test func aRelaunchBeforeAnsweringAsksAgain() {
        let store = InMemoryOnboardingProgressStore(OnboardingProgress(hasSeenWelcome: true))
        let choices = FakeMeasurementChoices(isNeeded: true)
        let first = makeModel(store: store, session: SessionFlag(true), choices: choices)
        #expect(first.step == .measurementConsent)

        let second = makeModel(store: store, session: SessionFlag(true), choices: choices)
        #expect(second.step == .measurementConsent)
        second.answerMeasurementConsent(isAllowed: false)

        let third = makeModel(store: store, session: SessionFlag(true), choices: choices)
        #expect(third.step == .localNetwork)
    }

    @Test func aRelaunchPastTheExplainerNeverAsks() {
        // At launch the storefront may not be known yet, which counts as a consent region.
        let progress = OnboardingProgress(hasSeenWelcome: true, hasSeenLocalNetworkExplainer: true)
        let store = InMemoryOnboardingProgressStore(progress)
        let choices = FakeMeasurementChoices(isNeeded: true)
        let model = makeModel(store: store, session: SessionFlag(true), choices: choices)
        #expect(model.step == .discovery)
        #expect(choices.reads == 0)
    }

    @Test func signingInAgainPastTheExplainerDoesNotAsk() {
        let progress = OnboardingProgress(hasSeenWelcome: true, hasSeenLocalNetworkExplainer: true)
        let session = SessionFlag(false)
        let choices = FakeMeasurementChoices(isNeeded: true)
        let model = makeModel(store: InMemoryOnboardingProgressStore(progress), session: session, choices: choices)
        #expect(model.step == .signIn)

        session.isSignedIn = true
        model.signInCompleted()
        #expect(model.step == .discovery)
        #expect(choices.reads == 0)
    }

    @Test func signedOutLaunchesDoNotAskYet() {
        let store = InMemoryOnboardingProgressStore(OnboardingProgress(hasSeenWelcome: true))
        let choices = FakeMeasurementChoices(isNeeded: true)
        let model = makeModel(store: store, session: SessionFlag(false), choices: choices)
        #expect(model.step == .signIn)
        #expect(choices.reads == 0)
    }

    @Test func theFlowWithoutAPromptNeverAsks() {
        let model = OnboardingModel(
            store: InMemoryOnboardingProgressStore(),
            discovery: .test(FakeDiscovery(), clock: TestClock()),
            isSignedIn: { true },
            routes: RouteRecorder().onboardingRoutes
        )
        model.continueFromWelcome()
        #expect(model.step == .localNetwork)
    }

    @Test func theConsentComesAfterSignInAndBeforeTheExplainer() {
        let welcomed = OnboardingProgress(hasSeenWelcome: true)
        let fresh = OnboardingProgress()
        let pastExplainer = OnboardingProgress(hasSeenWelcome: true, hasSeenLocalNetworkExplainer: true)
        let signedOut = OnboardingModel.firstStep(for: welcomed, isSignedIn: false, needsMeasurementConsent: true)
        let signedIn = OnboardingModel.firstStep(for: welcomed, isSignedIn: true, needsMeasurementConsent: true)
        let firstLaunch = OnboardingModel.firstStep(for: fresh, isSignedIn: true, needsMeasurementConsent: true)
        let resumed = OnboardingModel.firstStep(for: pastExplainer, isSignedIn: true, needsMeasurementConsent: true)
        #expect(signedOut == .signIn)
        #expect(signedIn == .measurementConsent)
        #expect(firstLaunch == .welcome)
        #expect(resumed == .discovery)
    }
}
