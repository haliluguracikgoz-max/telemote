import Foundation
import RemoteCore
import Testing

@testable import OnboardingFeature

/// Whether the user is signed in, as the app's session would answer.
@MainActor
private final class SignInFlag {
    var isSignedIn: Bool

    init(_ isSignedIn: Bool) {
        self.isSignedIn = isSignedIn
    }
}

@MainActor
private func makeModel(
    store: InMemoryOnboardingProgressStore,
    recorder: RouteRecorder,
    signedIn flag: SignInFlag,
    isDemoAvailable: Bool = true
) -> OnboardingModel {
    OnboardingModel(
        store: store,
        discovery: .test(FakeDiscovery(), clock: TestClock(), isDemoAvailable: isDemoAvailable),
        isSignedIn: { flag.isSignedIn },
        routes: recorder.onboardingRoutes
    )
}

@MainActor
@Suite("Onboarding flow")
struct OnboardingModelTests {
    @Test func aFreshInstallStartsWithTheValueScreen() {
        let model = makeModel(
            store: InMemoryOnboardingProgressStore(),
            recorder: RouteRecorder(),
            signedIn: SignInFlag(false)
        )
        #expect(model.step == .welcome)
        #expect(model.needsOnboarding)
    }

    @Test func signedOutUsersSignInAfterTheValueScreen() {
        let store = InMemoryOnboardingProgressStore()
        let flag = SignInFlag(false)
        let model = makeModel(store: store, recorder: RouteRecorder(), signedIn: flag)
        model.continueFromWelcome()
        #expect(model.step == .signIn)
        #expect(store.progress.hasSeenWelcome)

        flag.isSignedIn = true
        model.signInCompleted()
        #expect(model.step == .localNetwork)

        model.continueFromLocalNetwork()
        #expect(model.step == .discovery)
        #expect(store.progress.hasSeenLocalNetworkExplainer)
        #expect(!store.progress.isCompleted)
    }

    @Test func signedInUsersGoStraightToTheExplainer() {
        let store = InMemoryOnboardingProgressStore()
        let model = makeModel(store: store, recorder: RouteRecorder(), signedIn: SignInFlag(true))
        model.continueFromWelcome()
        #expect(model.step == .localNetwork)
    }

    @Test func signInIsCheckedWhenTheValueScreenEnds() {
        let flag = SignInFlag(false)
        let model = makeModel(store: InMemoryOnboardingProgressStore(), recorder: RouteRecorder(), signedIn: flag)
        flag.isSignedIn = true
        model.continueFromWelcome()
        #expect(model.step == .localNetwork)
    }

    @Test func aRelaunchResumesWhereTheUserLeft() {
        let afterWelcome = InMemoryOnboardingProgressStore(OnboardingProgress(hasSeenWelcome: true))
        let signedOut = makeModel(store: afterWelcome, recorder: RouteRecorder(), signedIn: SignInFlag(false))
        #expect(signedOut.step == .signIn)
        let signedIn = makeModel(store: afterWelcome, recorder: RouteRecorder(), signedIn: SignInFlag(true))
        #expect(signedIn.step == .localNetwork)

        let afterExplainer = InMemoryOnboardingProgressStore(
            OnboardingProgress(hasSeenWelcome: true, hasSeenLocalNetworkExplainer: true)
        )
        let listing = makeModel(store: afterExplainer, recorder: RouteRecorder(), signedIn: SignInFlag(true))
        #expect(listing.step == .discovery)
    }

    @Test(arguments: [false, true])
    func theFirstStepFollowsTheSavedProgress(isSignedIn: Bool) {
        let welcomed = OnboardingProgress(hasSeenWelcome: true)
        let explained = OnboardingProgress(hasSeenWelcome: true, hasSeenLocalNetworkExplainer: true)
        let afterWelcome: OnboardingModel.Step = isSignedIn ? .localNetwork : .signIn
        let afterExplainer: OnboardingModel.Step = isSignedIn ? .discovery : .signIn
        #expect(OnboardingModel.firstStep(for: OnboardingProgress(), isSignedIn: isSignedIn) == .welcome)
        #expect(OnboardingModel.firstStep(for: welcomed, isSignedIn: isSignedIn) == afterWelcome)
        #expect(OnboardingModel.firstStep(for: explained, isSignedIn: isSignedIn) == afterExplainer)
    }

    @Test func buttonsOnlyActOnTheirOwnStep() {
        let store = InMemoryOnboardingProgressStore()
        let model = makeModel(store: store, recorder: RouteRecorder(), signedIn: SignInFlag(true))
        model.continueFromLocalNetwork()
        model.signInCompleted()
        #expect(model.step == .welcome)
        #expect(!store.progress.hasSeenLocalNetworkExplainer)

        model.continueFromWelcome()
        model.continueFromWelcome()
        model.signInCompleted()
        #expect(model.step == .localNetwork)
    }

    @Test func completingSavesOnceAndFinishesOnce() {
        let store = InMemoryOnboardingProgressStore(
            OnboardingProgress(hasSeenWelcome: true, hasSeenLocalNetworkExplainer: true)
        )
        let recorder = RouteRecorder()
        let model = makeModel(store: store, recorder: recorder, signedIn: SignInFlag(true))
        model.complete()
        model.complete()
        #expect(recorder.finishedCount == 1)
        #expect(store.progress.isCompleted)
        #expect(!model.needsOnboarding)

        let relaunched = makeModel(store: store, recorder: RouteRecorder(), signedIn: SignInFlag(true))
        #expect(!relaunched.needsOnboarding)
    }

    @Test func discoveryHandOffsReachTheApp() {
        let recorder = RouteRecorder()
        let model = makeModel(store: InMemoryOnboardingProgressStore(), recorder: recorder, signedIn: SignInFlag(true))
        model.discovery.select(DiscoveredTV(Samples.samsung))
        model.discovery.needHelpTapped()
        model.discovery.tryDemoTapped()
        #expect(recorder.selected == [Samples.samsung])
        #expect(recorder.helpRequests == [DiscoveryHelpRequest(reason: .tvNotFound)])
        #expect(recorder.demoCount == 1)
        #expect(recorder.finishedCount == 0)
    }

    @Test func theValueScreenNamesOnlyWhatWorks() {
        let full = WelcomeContent(supportedProtocols: Samples.phaseOneProtocols, isDemoAvailable: true)
        #expect(full.highlights == [.supportedBrands, .automaticDiscovery, .demoTV, .privacy])
        #expect(full.brandNames == ["Samsung", "LG", "Roku", "Android TV", "Google TV"])

        let noDemo = WelcomeContent(supportedProtocols: [.lgWebOS, .samsungTizen], isDemoAvailable: false)
        #expect(noDemo.highlights == [.supportedBrands, .automaticDiscovery, .privacy])
        #expect(noDemo.brandNames == ["Samsung", "LG"])

        let nothing = WelcomeContent(supportedProtocols: [.demo, .dlna], isDemoAvailable: true)
        #expect(nothing.highlights == [.automaticDiscovery, .demoTV, .privacy])
        #expect(nothing.brandNames.isEmpty)
    }

    @Test func theModelOffersTheSameValueScreen() {
        let model = makeModel(
            store: InMemoryOnboardingProgressStore(),
            recorder: RouteRecorder(),
            signedIn: SignInFlag(true),
            isDemoAvailable: false
        )
        #expect(model.welcome == WelcomeContent(supportedProtocols: Samples.phaseOneProtocols, isDemoAvailable: false))
        #expect(!model.discovery.isDemoAvailable)
    }
}
