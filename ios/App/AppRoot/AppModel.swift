import AuthFeature
import BackendClient
import Observation
import RemoteCore
import SettingsFeature

/// The app above its features: who is signed in (auth's `SessionModel`), which screen shows
/// (`AppFlow`), and the work that a launch and a return to the foreground start. The root view
/// shows `screen`, sends feature events to `handle(_:)`, and reports session and scene changes.
@MainActor
@Observable
final class AppModel {
    let environment: AppEnvironment
    let session: SessionModel
    private(set) var flow: AppFlow

    /// Decides the first screen from local data only: a cold start never waits for the network.
    /// - Parameter lastDevice: the TV the remote opens with, from the saved TVs.
    init(environment: AppEnvironment, lastDevice: TVDevice?) {
        self.environment = environment
        let session = SessionModel(auth: environment.backend, wipeLocalData: { environment.wipeLocalData() })
        self.session = session
        flow = AppFlow(
            isSignedIn: session.isSignedIn,
            lastDevice: lastDevice,
            isOnboardingComplete: environment.onboardingProgress.load().isCompleted
        )
    }

    /// The screen to show.
    var screen: AppRoute { flow.screen }

    /// A feature finished a step.
    func handle(_ event: AppEvent) {
        flow.handle(event)
    }

    // MARK: - Session

    /// Follows the session after it changed: signed in, signed out, account deleted, or ended by
    /// the server. The root view calls it on every change of `session.state`.
    func sessionDidChange() {
        switch session.state {
        case .signedIn:
            flow.handle(.signedIn)
        case .signedOut(.some(.accountDeleted)):
            flow.handle(.accountDeleted)
        case .signedOut:
            flow.handle(.signedOut)
        }
    }

    /// The settings screen's model: this session, and the build's version and links.
    func makeSettingsModel() -> SettingsModel {
        let configuration = environment.configuration
        return SettingsModel(
            session: session,
            appVersion: AppVersionInfo(version: configuration.appVersion, build: configuration.buildNumber),
            links: SettingsLinks(
                privacyPolicy: configuration.privacyURL,
                termsOfUse: configuration.termsURL,
                support: configuration.supportMailURL
            ),
            openLanguageSettings: { SystemSettings.open() }
        )
    }

    // MARK: - Launch and foreground

    /// The launch's background work, for the root view's `.task`: validates the restored session
    /// and follows session changes, and revalidates the remote configuration. Nothing here holds
    /// up the first screen; it returns when the task is cancelled.
    func run() async {
        async let config: Void = refreshRemoteConfig()
        await session.run()
        await config
    }

    /// The app is back in the foreground.
    func didBecomeActive() async {
        await refreshRemoteConfig()
    }

    /// Revalidates the remote configuration (kill switches, free window length) with the cached
    /// ETag. Offline, the cached configuration stays.
    func refreshRemoteConfig() async {
        let backend = environment.backend
        await environment.remoteConfig.refresh { try await backend.remoteConfig(previous: $0) }
    }
}
