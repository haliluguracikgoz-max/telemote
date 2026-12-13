import AuthFeature
import BackendClient
import Entitlements
import Observation
import OnboardingFeature
import RemoteCore
import SettingsFeature

/// The app above its features: who is signed in (auth's `SessionModel`), what the account may use
/// (the access service), which screen shows (`AppFlow`), the feature models those screens need, and
/// the work that a launch and a return to the foreground start. The root view shows `screen`, sends
/// feature events to `handle(_:)`, and reports session and scene changes.
@MainActor
@Observable
final class AppModel {
    let environment: AppEnvironment
    let session: SessionModel
    private(set) var flow: AppFlow
    /// The first run, while the flow shows it or a pairing started from it.
    private(set) var onboarding: OnboardingModel?
    /// The add-or-switch-a-TV list, while the flow shows it or a pairing started from it.
    private(set) var setupList: DiscoveryListModel?
    /// Troubleshooting that a discovery screen asked for; the root view presents it, then clears it.
    var helpRequest: DiscoveryHelpRequest?
    /// The closable paywall (ADR 0002) that the free-window banner or the settings screen opened;
    /// the root view presents it while true. The hard paywall is a screen of its own (`.paywall`).
    var isPaywallPresented = false

    /// Decides the first screen from local data only: a cold start never waits for the network.
    /// - Parameter lastDevice: the TV the remote opens with, from the saved TVs.
    init(environment: AppEnvironment, lastDevice: TVDevice?) {
        self.environment = environment
        let session = SessionModel(auth: environment.backend, wipeLocalData: { await environment.wipeLocalData() })
        self.session = session
        flow = AppFlow(
            isSignedIn: session.isSignedIn,
            lastDevice: lastDevice,
            isOnboardingComplete: environment.onboardingProgress.load().isCompleted
        )
        updateFeatureModels()
    }

    /// The screen to show: the flow's route, gated by the account's access (ADR 0002).
    var screen: AppRoute {
        var gated = flow
        gated.access = AccessGate(environment.access.state)
        return gated.screen
    }

    /// A feature finished a step.
    func handle(_ event: AppEvent) {
        let wasOnboardingComplete = flow.isOnboardingComplete
        flow.handle(event)
        if !wasOnboardingComplete, flow.isOnboardingComplete {
            finishOnboarding()
        }
        updateFeatureModels()
    }

    // MARK: - Session

    /// Follows the session after it changed: signed in, signed out, account deleted, or ended by
    /// the server. The root view calls it on every change of `session.state`.
    ///
    /// The screen and the access state change together, before the first suspension, so no frame
    /// shows one without the other. The call then waits while the access service links the account's
    /// purchases (or unlinks them); nothing on screen waits for that.
    func sessionDidChange() async {
        let wasSignedIn = flow.isSignedIn
        let access = environment.access
        switch session.state {
        case .signedIn(let user):
            flow.handle(.signedIn)
            onboarding?.signInCompleted()
            updateFeatureModels()
            if access.userID != user.id {
                await access.signIn(user: user, serverTime: environment.backend.storedServerTime())
            }
        case .signedOut(let reason):
            flow.handle(reason == .accountDeleted ? .accountDeleted : .signedOut)
            if wasSignedIn {
                // Signed out, the first run starts again from its saved progress.
                onboarding = nil
            }
            updateFeatureModels()
            // The saved TVs stay for the next sign-in; the connection to the TV ends now.
            await environment.sessions.disconnect()
            if access.userID != nil {
                await access.signOut()
            }
        }
    }

    /// The settings screen's model: this session, the account's plan and its store actions, and the
    /// build's version and links.
    func makeSettingsModel() -> SettingsModel {
        let configuration = environment.configuration
        let access = environment.access
        let purchases = environment.purchases
        return SettingsModel(
            session: session,
            appVersion: AppVersionInfo(version: configuration.appVersion, build: configuration.buildNumber),
            links: SettingsLinks(
                privacyPolicy: configuration.privacyURL,
                termsOfUse: configuration.termsURL,
                support: configuration.supportMailURL
            ),
            plan: access,
            subscription: SubscriptionActions(
                openPaywall: { [weak self] in self?.isPaywallPresented = true },
                restorePurchases: {
                    let status = try await purchases.restore()
                    access.apply(status)
                    return status
                },
                manageSubscription: { try await access.showManageSubscriptions() }
            ),
            openLanguageSettings: { SystemSettings.open() }
        )
    }

    // MARK: - Feature models

    /// Keeps each feature model alive exactly while its screen can show, including during a pairing
    /// started from it (cancelling the pairing returns to the same list).
    private func updateFeatureModels() {
        switch flow.route {
        case .onboarding:
            if onboarding == nil {
                onboarding = makeOnboarding()
            }
            setupList = nil
        case .setup:
            if setupList == nil {
                setupList = makeSetupList()
            }
            onboarding = nil
        case .pairing:
            break
        case .signIn, .remote, .paywall, .checkingAccess:
            onboarding = nil
            setupList = nil
        }
    }

    /// The first TV is paired: the first run is saved as complete, by its model when it is open.
    private func finishOnboarding() {
        if let onboarding {
            onboarding.complete()
        } else {
            var progress = environment.onboardingProgress.load()
            progress.isCompleted = true
            environment.onboardingProgress.save(progress)
        }
    }

    private func makeOnboarding() -> OnboardingModel {
        OnboardingModel(
            store: environment.onboardingProgress,
            discovery: environment.discoveryDependencies,
            isSignedIn: { [weak self] in self?.session.isSignedIn ?? false },
            routes: OnboardingRoutes(
                selectTV: { [weak self] device in self?.handle(.deviceChosen(device)) },
                needHelp: { [weak self] request in self?.helpRequest = request },
                // The Demo TV card shows only once its adapter is registered (`isDemoAvailable`).
                tryDemo: {},
                // `handle(.paired)` already moved on to the remote.
                finished: {}
            )
        )
    }

    private func makeSetupList() -> DiscoveryListModel {
        DiscoveryListModel(
            dependencies: environment.discoveryDependencies,
            routes: DiscoveryRoutes(
                selectTV: { [weak self] device in self?.handle(.deviceChosen(device)) },
                needHelp: { [weak self] request in self?.helpRequest = request },
                tryDemo: {}
            )
        )
    }

    // MARK: - Launch and foreground

    /// The launch's background work, for the root view's `.task`: validates the restored session
    /// and follows session changes, keeps the account's access current, and revalidates the remote
    /// configuration. Nothing here holds up the first screen; it returns when the task is cancelled.
    func run() async {
        environment.access.start()
        // Subscribed before the session refresh starts, so its answer is not missed.
        let changes = await environment.backend.sessionChanges()
        let devices = environment.devices
        async let config: Void = refreshRemoteConfig()
        async let accountUpdates: Void = followAccountUpdates(changes)
        // Finishes TV removals that an earlier run could not complete.
        async let savedTVs = try? devices.load()
        await session.run()
        await accountUpdates
        await config
        _ = await savedTVs
    }

    /// The app is back in the foreground: the TV reconnects, purchases are re-read (and linked if
    /// that failed before) and the remote configuration revalidated.
    func didBecomeActive() async {
        let sessions = environment.sessions
        async let foreground: Void = sessions.enterForeground()
        async let config: Void = refreshRemoteConfig()
        await environment.access.refresh()
        await foreground
        await config
    }

    /// The app went to the background: the session lets the TV connection go after a grace period.
    func didEnterBackground() async {
        await environment.sessions.enterBackground()
    }

    /// Gives the access service the account's latest free window and server clock from every
    /// backend response of the session (`SessionChange.synced`), until the task is cancelled.
    func followAccountUpdates(_ changes: AsyncStream<SessionChange>) async {
        for await change in changes {
            if case .synced(let user, let serverTime) = change {
                environment.access.sync(user: user, serverTime: serverTime)
            }
        }
    }

    /// Revalidates the remote configuration (kill switches, free window length) with the cached
    /// ETag; the session manager then re-checks the active TV's kill switch. Offline, the cached
    /// configuration stays.
    func refreshRemoteConfig() async {
        let backend = environment.backend
        if await environment.remoteConfig.refresh(using: { try await backend.remoteConfig(previous: $0) }) {
            await environment.sessions.killSwitchesDidChange()
        }
    }
}
