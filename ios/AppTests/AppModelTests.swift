import AuthFeature
import BackendClient
import Foundation
import OnboardingFeature
import RemoteCore
import SettingsFeature
import Testing

@testable import Telemote

/// The app model on the UI-test composition root: the in-process stub backend, with the session and
/// the first-run progress in memory. Each test has a data directory of its own.
@MainActor
@Suite("App model")
struct AppModelTests {
    private let demo = TVDevice(tvProtocol: .demo, name: "Demo TV", host: "demo")

    // MARK: - Launch

    @Test func aFreshInstallStartsWithOnboarding() {
        let environment = makeEnvironment()
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        #expect(!model.session.isSignedIn)
        #expect(model.screen == .onboarding)
    }

    @Test func aReturningUserGoesStraightToTheRemote() {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        #expect(model.session.user?.email == AppEnvironment.stubEmail)
        #expect(model.screen == .remote(demo))
    }

    // MARK: - Session

    @Test func signingInDuringOnboardingLetsOnboardingGoOn() async {
        let environment = makeEnvironment()
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        let signIn = SignInModel(session: model.session, locale: "en")
        signIn.email = AppEnvironment.stubEmail
        await signIn.submitEmail()
        signIn.code = StubBackend.code
        await signIn.submitCode()
        #expect(model.session.isSignedIn)

        model.sessionDidChange()
        #expect(model.flow.isSignedIn)
        #expect(model.screen == .onboarding)
    }

    @Test func signingOutKeepsTheTVsAndAsksForSignIn() async {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        await model.session.signOut()
        model.sessionDidChange()
        #expect(model.screen == .signIn)
        #expect(model.flow.lastDevice == demo)
        #expect(environment.backend.storedUser() == nil)
    }

    @Test func deletingTheAccountWipesThePhoneAndStartsOver() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        let savedTVs = environment.storage.directory.appending(path: "devices.json")
        try Data("[]".utf8).write(to: savedTVs)

        model.session.requestAccountDeletion()
        await model.session.confirmAccountDeletion()
        #expect(model.session.signOutReason == .accountDeleted)
        model.sessionDidChange()
        #expect(model.screen == .onboarding)
        #expect(model.flow.lastDevice == nil)
        #expect(!FileManager.default.fileExists(atPath: savedTVs.path(percentEncoded: false)))
        #expect(environment.onboardingProgress.load() == OnboardingProgress())
    }

    @Test func aSessionChangeThatChangesNothingKeepsTheScreen() {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        model.handle(.addTV)
        model.sessionDidChange()
        #expect(model.screen == .setup)
    }

    @Test func settingsShowTheBuildsVersionAndLinks() {
        let configuration = AppConfiguration(infoDictionary: [
            "CFBundleShortVersionString": "1.2.0",
            "CFBundleVersion": "42",
            "TMPrivacyURL": "https://example.com/privacy",
            "TMTermsURL": "https://example.com/terms",
            "TMSupportEmail": "help@example.com",
        ])
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn], configuration: configuration)
        defer { remove(environment) }
        let settings = AppModel(environment: environment, lastDevice: demo).makeSettingsModel()
        #expect(settings.email == AppEnvironment.stubEmail)
        #expect(settings.appVersion == AppVersionInfo(version: "1.2.0", build: "42"))
        #expect(settings.links.privacyPolicy == URL(string: "https://example.com/privacy"))
        #expect(settings.links.termsOfUse == URL(string: "https://example.com/terms"))
        #expect(settings.links.support == URL(string: "mailto:help@example.com"))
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

    // MARK: - Helpers

    private func makeEnvironment(
        _ arguments: [String] = [],
        configuration: AppConfiguration = .main
    ) -> AppEnvironment {
        let directory = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        let storage = StorageLocation(directory: directory, isShared: false)
        try? storage.prepare()
        var launchArguments = ["Telemote", LaunchOptions.Argument.uiTesting, LaunchOptions.Argument.stubBackend]
        launchArguments += arguments
        return AppEnvironment.uiTesting(
            configuration: configuration,
            options: LaunchOptions(arguments: launchArguments),
            storage: storage
        )
    }

    private func remove(_ environment: AppEnvironment) {
        try? FileManager.default.removeItem(at: environment.storage.directory)
    }
}
