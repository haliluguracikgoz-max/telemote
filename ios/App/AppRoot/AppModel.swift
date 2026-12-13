import AuthFeature
import BackendClient
import Entitlements
import Observation
import OnboardingFeature
import PairingFeature
import RemoteCore
import RemoteFeature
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
    /// The add-a-TV list, while the flow shows it or a pairing started from it.
    private(set) var setupList: DiscoveryListModel?
    /// The pairing on screen.
    private(set) var pairing: PairingAttempt?
    /// The remote of the TV on screen.
    private(set) var remote: RemoteScreenModel?
    /// The troubleshooting center a screen asked for; the root view presents it, then clears it.
    var troubleshooting: TroubleshootingRequest?
    /// What a troubleshooting button asked for, run once its sheet is gone.
    @ObservationIgnored var troubleshootingHandOff: TroubleshootingHandOff?
    /// The saved TVs, for the remote's TV menu.
    private(set) var savedTVs: [TVDevice]
    @ObservationIgnored private var settingsModel: SettingsModel?
    /// Times reconnections to the TV for `reconnected` (ADR 0004), leaving out time in the background.
    @ObservationIgnored var reconnectionTracker = ReconnectionTracker()
    /// The closable paywall (ADR 0002) that the free-window banner or the settings screen opened;
    /// the root view presents it while true. The hard paywall is a screen of its own (`.paywall`).
    var isPaywallPresented = false
    /// The Settings sheet, opened from the remote's toolbar; the root view presents it while true.
    var isSettingsPresented = false
    /// The server's minimum version (`minimumAppVersion`) is newer than this build: the update
    /// screen covers the app and the TV stays disconnected until the user updates. Known from the
    /// cached configuration at launch, then from each revalidation.
    private(set) var isUpdateRequired: Bool

    /// Decides the first screen from local data only: a cold start never waits for the network.
    /// - Parameter lastDevice: the TV the remote opens with, from the saved TVs.
    init(environment: AppEnvironment, lastDevice: TVDevice?) {
        self.environment = environment
        savedTVs = environment.devices.saved.devices
        let session = SessionModel(auth: environment.backend, wipeLocalData: { await environment.wipeLocalData() })
        self.session = session
        flow = AppFlow(
            isSignedIn: session.isSignedIn,
            lastDevice: lastDevice,
            isOnboardingComplete: environment.onboardingProgress.load().isCompleted
        )
        isUpdateRequired = environment.remoteConfig.requiresUpdate(appVersion: environment.configuration.appVersion)
        updateFeatureModels()
        // Read only when the rating prompt decides; without the model, nothing asks.
        environment.reviewPrompter.isRemoteCovered = { [weak self] in self?.isRemoteCovered ?? true }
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
                // Signed out, the first run starts again from its saved progress. Usage events of
                // this account that wait to be sent are deleted: never sent with another account.
                onboarding = nil
                analytics.discardQueued()
            }
            updateFeatureModels()
            // The saved TVs stay for the next sign-in; the connection to the TV ends now.
            await environment.sessions.disconnect()
            if access.userID != nil {
                await access.signOut(keepsStoreLinked: Self.keepsStoreLinked(after: reason))
            }
        }
    }

    /// The settings model that the Settings sheet and the locked paywall share (the sign-out and
    /// deletion dialogs are its state), made on first use.
    var settings: SettingsModel {
        if let settingsModel {
            return settingsModel
        }
        let made = makeSettingsModel()
        settingsModel = made
        return made
    }

    /// The settings screen's model: this session, the account's plan and its store actions, the
    /// build's name, version and links (the App Store review page for "Rate Telemote"), the
    /// usage-sharing switch over the app's one consent (ADR 0004), and the Apple Ads measurement
    /// switch on the shared consent.
    func makeSettingsModel() -> SettingsModel {
        let configuration = environment.configuration
        let access = environment.access
        let purchases = environment.purchases
        let measurement = environment.measurement
        return SettingsModel(
            session: session,
            appVersion: AppVersionInfo(
                name: configuration.appName,
                version: configuration.appVersion,
                build: configuration.buildNumber
            ),
            links: SettingsLinks(
                privacyPolicy: configuration.privacyURL,
                termsOfUse: configuration.termsURL,
                support: configuration.supportMailURL,
                writeReview: configuration.writeReviewURL
            ),
            plan: access,
            subscription: SubscriptionActions(
                openPaywall: { [weak self] in self?.openPaywall(from: .settings) },
                restorePurchases: {
                    // On the signed-in account, never on an earlier sign-in's (as the paywall does).
                    try await access.linkPurchases()
                    let status = try await purchases.restore()
                    access.apply(status)
                    return status
                },
                manageSubscription: { try await access.showManageSubscriptions() }
            ),
            usageSharing: analytics.setting,
            measurement: MeasurementSetting(
                isOn: { measurement.mayCollect },
                record: { measurement.setAllowed($0) }
            ),
            openLanguageSettings: { SystemSettings.open() }
        )
    }

    // MARK: - Feature models

    /// Keeps each feature model alive exactly while its screen can show, including during a pairing
    /// started from it (cancelling the pairing returns to the same list).
    private func updateFeatureModels() {
        // Compared by id: the remote's device takes what the TV reports about itself.
        if case .pairing(let device) = flow.route {
            if pairing?.device.id != device.id {
                pairing = makePairing(for: device)
            }
        } else {
            pairing = nil
        }
        if case .remote(let device) = flow.route {
            if remote?.device.id != device.id {
                remote = makeRemote(for: device)
            }
        } else {
            remote = nil
        }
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
        analytics.record(.onboardingCompleted)
        if let onboarding {
            onboarding.complete()
        } else {
            var progress = environment.onboardingProgress.load()
            progress.isCompleted = true
            environment.onboardingProgress.save(progress)
        }
    }

    private func makeOnboarding() -> OnboardingModel {
        let measurement = environment.measurement
        return OnboardingModel(
            store: environment.onboardingProgress,
            discovery: environment.discoveryDependencies,
            isSignedIn: { [weak self] in self?.session.isSignedIn ?? false },
            // Asked once after sign-in in the consent regions. The answer goes through the shared
            // consent, so the store starts collecting at a grant.
            measurementConsent: MeasurementConsentPrompt(
                isNeeded: { measurement.needsPrompt },
                record: { measurement.setAllowed($0) }
            ),
            // Asked next in every storefront (ADR 0004); nothing is recorded before the answer.
            analyticsConsent: analyticsConsentPrompt,
            routes: OnboardingRoutes(
                selectTV: { [weak self] device in self?.handle(.deviceChosen(device)) },
                needHelp: { [weak self] request in self?.requestHelp(request) },
                tryDemo: { [weak self] in self?.startDemo() },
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
                needHelp: { [weak self] request in self?.requestHelp(request) },
                tryDemo: { [weak self] in self?.startDemo() }
            )
        )
    }

    // MARK: - Launch and foreground

    /// The launch's background work, for the root view's `.task`: validates the restored session
    /// and follows session changes, keeps the account's access current, revalidates the remote
    /// configuration, and tells the TV session when the network changes. Nothing here holds up the
    /// first screen; it returns when the task is cancelled.
    func run() async {
        environment.access.start()
        // Subscribed before the session refresh starts, so its answer is not missed.
        let changes = await environment.backend.sessionChanges()
        let devices = environment.devices
        let analytics = self.analytics
        async let config: Void = refreshRemoteConfig()
        async let accountUpdates: Void = followAccountUpdates(changes)
        async let savedTVUpdates: Void = followSavedTVs()
        async let networkChanges: Void = followNetworkChanges(NetworkPaths.updates())
        async let reconnections: Void = followReconnections()
        async let usage: Void = analytics.send()
        // Finishes TV removals that an earlier run could not complete.
        async let loadedTVs = try? devices.load()
        await session.run()
        await accountUpdates
        await config
        _ = await loadedTVs
        await savedTVUpdates
        await networkChanges
        await reconnections
        await usage
    }

    /// The app is back in the foreground: the TV reconnects, purchases are re-read (and linked if
    /// that failed before), the remote configuration revalidated and waiting usage events sent. A
    /// build older than the minimum version only revalidates the configuration, which may lift the
    /// minimum again, and sends usage events.
    func didBecomeActive() async {
        reconnectionTracker.enterForeground(environment.sessions.state, at: ContinuousClock.now)
        // Usage events and diagnostics recorded before go out now (while the user shares them).
        let analytics = self.analytics
        async let usage: Void = analytics.send()
        guard !isUpdateRequired else {
            await refreshRemoteConfig()
            await usage
            return
        }
        let sessions = environment.sessions
        async let foreground: Void = sessions.enterForeground()
        async let config: Void = refreshRemoteConfig()
        await environment.access.refresh()
        await foreground
        await config
        await usage
    }

    /// The app went to the background: the session lets the TV connection go after a grace period.
    func didEnterBackground() async {
        reconnectionTracker.enterBackground()
        await environment.sessions.enterBackground()
    }

    /// Keeps `savedTVs` current until the task is cancelled.
    func followSavedTVs() async {
        for await saved in environment.devices.updates() {
            savedTVs = saved.devices
        }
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

    /// Revalidates the remote configuration (minimum version, kill switches, free window length)
    /// with the cached ETag; the update screen follows the minimum version, and the session manager
    /// re-checks the active TV's kill switch. Offline, the cached configuration stays.
    func refreshRemoteConfig() async {
        let backend = environment.backend
        guard await environment.remoteConfig.refresh(using: { try await backend.remoteConfig(previous: $0) }) else {
            return
        }
        await followMinimumVersion()
        await environment.sessions.killSwitchesDidChange()
    }
}

// MARK: - Purchases

extension AppModel {
    /// Whether the store stays on the account that signed out (`AccessService.signOut(keepsStoreLinked:)`):
    /// only after the user's own sign-out, so that RevenueCat makes no anonymous customer before the next
    /// sign-in. After account deletion or an ended session the account may be gone, and without a
    /// known reason nothing says otherwise: purchases are unlinked (#15).
    static func keepsStoreLinked(after reason: SignOutReason?) -> Bool {
        reason == .userInitiated
    }
}

// MARK: - Minimum version

extension AppModel {
    /// Applies the configuration's minimum version. A build that has just become too old closes
    /// what was open over its screen and lets the TV go; the update screen then covers everything.
    private func followMinimumVersion() async {
        let required = environment.remoteConfig.requiresUpdate(appVersion: environment.configuration.appVersion)
        guard required != isUpdateRequired else { return }
        isUpdateRequired = required
        guard required else { return }
        isPaywallPresented = false
        isSettingsPresented = false
        troubleshootingHandOff = nil
        troubleshooting = nil
        await environment.sessions.disconnect()
    }
}

// MARK: - Launch

extension AppModel {
    /// The model for this process: the build's configuration, the launch arguments, the live
    /// services, and the remote opening at once on the last used TV.
    static func launch() -> AppModel {
        let configuration = AppConfiguration.main
        let options = LaunchOptions.current
        let environment = AppEnvironment.launch(
            configuration: configuration,
            options: options,
            live: .live(configuration: configuration, options: options)
        )
        return AppModel(environment: environment, lastDevice: environment.launchDevice)
    }
}
