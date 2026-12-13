import AuthFeature
import BackendClient
import Entitlements
import Foundation
import OnboardingFeature
import RemoteCore
import SettingsFeature
import Testing

@testable import Telemote

/// The app model on the UI-test composition root: the in-process stub backend and store, with the
/// session and the first-run progress in memory. Each test has a data directory of its own.
@MainActor
@Suite("App model")
struct AppModelTests: AppModelTesting {
    private let demo = TVDevice(tvProtocol: .demo, name: "Demo TV", host: "demo")
    private let livingRoom = TVDevice(tvProtocol: .samsungTizen, name: "Living room", host: "192.168.1.20")
    /// Signed in, past the value screen and the explainer, no TV paired yet.
    private let explained = OnboardingProgress(hasSeenWelcome: true, hasSeenLocalNetworkExplainer: true)

    // MARK: - Launch

    @Test func aFreshInstallStartsWithOnboarding() {
        let environment = makeEnvironment()
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        #expect(!model.session.isSignedIn)
        #expect(model.screen == .onboarding)
        #expect(model.onboarding?.step == .welcome)
        #expect(model.setupList == nil)
    }

    @Test func aReturningUserGoesStraightToTheRemote() {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        #expect(model.session.user?.email == AppEnvironment.stubEmail)
        #expect(model.screen == .remote(demo))
    }

    // MARK: - Session

    @Test func signingInDuringOnboardingMovesItToTheExplainer() async throws {
        let environment = makeEnvironment()
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        let onboarding = try #require(model.onboarding)
        onboarding.continueFromWelcome()
        #expect(onboarding.step == .signIn)

        await signIn(model)
        #expect(model.session.isSignedIn)
        await model.sessionDidChange()
        #expect(model.flow.isSignedIn)
        #expect(model.screen == .onboarding)
        #expect(model.onboarding === onboarding)
        #expect(onboarding.step == .localNetwork)
        #expect(environment.access.userID == model.session.user?.id)
        #expect(AccessGate(environment.access.state) == .allowed)
    }

    @Test func signingOutKeepsTheTVsAndAsksForSignIn() async {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        await model.session.signOut()
        await model.sessionDidChange()
        #expect(model.screen == .signIn)
        #expect(model.flow.lastDevice == demo)
        #expect(environment.backend.storedUser() == nil)
        #expect(environment.access.userID == nil)
    }

    @Test func deletingTheAccountWipesThePhoneAndStartsOver() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        _ = try await environment.devices.save(livingRoom)

        model.session.requestAccountDeletion()
        await model.session.confirmAccountDeletion()
        #expect(model.session.signOutReason == .accountDeleted)
        await model.sessionDidChange()
        #expect(model.screen == .onboarding)
        #expect(model.flow.lastDevice == nil)
        #expect(environment.devices.saved.devices.isEmpty)
        #expect(environment.onboardingProgress.load() == OnboardingProgress())
        #expect(environment.access.userID == nil)
    }

    @Test func aSessionChangeThatChangesNothingKeepsTheScreen() async {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        model.handle(.addTV)
        await model.sessionDidChange()
        #expect(model.screen == .setup)
    }

    @Test func settingsShowTheBuildsVersionAndLinks() {
        let configuration = AppConfiguration(infoDictionary: [
            "CFBundleDisplayName": "Telemote",
            "CFBundleShortVersionString": "1.2.0",
            "CFBundleVersion": "42",
            "TMPrivacyURL": "https://example.com/privacy",
            "TMTermsURL": "https://example.com/terms",
            "TMSupportEmail": "help@example.com",
            "TMAppStoreID": "1234567890",
        ])
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn], configuration: configuration)
        defer { remove(environment) }
        let settings = AppModel(environment: environment, lastDevice: demo).makeSettingsModel()
        #expect(settings.email == AppEnvironment.stubEmail)
        #expect(settings.appVersion == AppVersionInfo(name: "Telemote", version: "1.2.0", build: "42"))
        #expect(settings.links.privacyPolicy == URL(string: "https://example.com/privacy"))
        #expect(settings.links.termsOfUse == URL(string: "https://example.com/terms"))
        #expect(settings.links.support == URL(string: "mailto:help@example.com"))
        // The "Rate Telemote" row opens the App Store's review sheet.
        #expect(settings.writeReviewURL == URL(string: "https://apps.apple.com/app/id1234567890?action=write-review"))
    }

    // MARK: - First run and adding a TV

    @Test func theFirstPairingFinishesOnboarding() throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        environment.onboardingProgress.save(explained)
        let model = AppModel(environment: environment, lastDevice: nil)
        let onboarding = try #require(model.onboarding)
        #expect(onboarding.step == .discovery)

        model.handle(.deviceChosen(livingRoom))
        #expect(model.screen == .pairing(livingRoom))
        #expect(model.onboarding === onboarding)
        model.handle(.pairingCancelled)
        #expect(model.screen == .onboarding)
        #expect(model.onboarding === onboarding)

        model.handle(.deviceChosen(livingRoom))
        model.handle(.paired(livingRoom))
        #expect(model.screen == .remote(livingRoom))
        #expect(model.onboarding == nil)
        #expect(environment.onboardingProgress.load().isCompleted)
    }

    @Test func pairingFromTheAddATVListFinishesAnOpenOnboarding() {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        environment.onboardingProgress.save(explained)
        let model = AppModel(environment: environment, lastDevice: demo)
        #expect(model.onboarding == nil)

        model.handle(.addTV)
        let list = model.setupList
        #expect(list != nil)
        model.handle(.deviceChosen(livingRoom))
        #expect(model.setupList === list)
        model.handle(.paired(livingRoom))
        #expect(model.setupList == nil)
        #expect(environment.onboardingProgress.load().isCompleted)
    }

    @Test func theAddATVListLivesWhileItShows() {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        #expect(model.setupList == nil)
        model.handle(.addTV)
        #expect(model.setupList != nil)
        model.handle(.setupCancelled)
        #expect(model.setupList == nil)
        #expect(model.screen == .remote(demo))
    }

    @Test func signingOutRestartsAnUnfinishedOnboardingAtSignIn() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        environment.onboardingProgress.save(explained)
        let model = AppModel(environment: environment, lastDevice: nil)
        let before = try #require(model.onboarding)
        #expect(before.step == .discovery)

        await model.session.signOut()
        await model.sessionDidChange()
        let after = try #require(model.onboarding)
        #expect(after !== before)
        #expect(after.step == .signIn)
    }

    // MARK: - Foreground

    @Test func comingBackAppliesTheServersKillSwitches() async {
        let environment = makeEnvironment([LaunchOptions.Argument.stubKillSwitchPrefix + "roku"])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        #expect(environment.remoteConfig.isDisabledNow(.rokuECP) == false)
        await model.didBecomeActive()
        #expect(environment.remoteConfig.isDisabledNow(.rokuECP))
    }
}
