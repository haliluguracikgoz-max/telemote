import DesignSystem
import Entitlements
import OnboardingFeature
import RemoteCore
import RemoteFeature
import SwiftUI

/// The app's root: the screen `AppModel` picks (the first run, sign-in, adding or pairing a TV, the
/// remote, the hard paywall) with the free-window banner under it, the sheets screens ask for
/// (Settings, the closable paywall, troubleshooting), or only the update screen while this build is
/// older than the server's minimum version. It starts the launch work and reports session and scene
/// changes to the model.
struct RootView: View {
    @Bindable var model: AppModel
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        // A container, so the launch work keeps running when the update screen comes or goes.
        ZStack {
            if model.isUpdateRequired {
                UpdateRequiredView(appStorePage: model.environment.configuration.appStorePageURL)
                    .onAppear { model.updateScreenAppeared() }
            } else {
                app
            }
        }
        .onAppear { model.environment.options.appearance?.apply() }
        .task { await model.run() }
        .task(id: model.session.state) { await model.sessionDidChange() }
        .onChange(of: scenePhase) { _, phase in
            switch phase {
            case .active:
                Task { await model.didBecomeActive() }
            case .background:
                Task { await model.didEnterBackground() }
            case .inactive:
                break
            @unknown default:
                break
            }
        }
    }

    /// Everything but the update screen.
    private var app: some View {
        screen
            .sheet(isPresented: isClosablePaywallOverScreen) { closablePaywall }
            .sheet(isPresented: $model.isSettingsPresented) { settingsSheet }
            .sheet(
                item: $model.troubleshooting,
                onDismiss: { model.troubleshootingDismissed() },
                content: { request in troubleshootingSheet(for: request) }
            )
            .onChange(of: model.screen) { _, screen in
                if screen == .paywall {
                    // Nothing covers the hard paywall: it shows the account dialogs itself.
                    model.isSettingsPresented = false
                    model.isPaywallPresented = false
                }
            }
            .onChange(of: model.session.isSignedIn) { _, isSignedIn in
                if !isSignedIn {
                    model.isSettingsPresented = false
                }
            }
    }

    // MARK: - Screens

    @ViewBuilder
    private var screen: some View {
        switch model.screen {
        case .onboarding:
            if let onboarding = model.onboarding {
                withFreeWindowBanner(
                    OnboardingFlowView(model: onboarding, openSettings: SystemSettings.open) {
                        signIn
                    }
                )
            }
        case .signIn:
            signIn
        case .setup:
            if let list = model.setupList {
                setupScreen(list)
            }
        case .pairing:
            if let pairing = model.pairing {
                pairingScreen(pairing)
            }
        case .remote:
            if let remote = model.remote {
                remoteScreen(remote)
            }
        case .paywall:
            lockedPaywall
        case .checkingAccess:
            checkingAccess
        }
    }

    /// Sign-in. Its email step discloses the free window and the yearly price (ADR 0002): the
    /// cached config's window, 24 hours before the first config, and the one purchases provider.
    private var signIn: some View {
        SignInFlowView(
            session: model.session,
            freeWindowHours: model.environment.remoteConfig.freeWindowHours,
            purchases: model.environment.purchases
        )
    }

    /// The free-window banner under `content`, as a bottom safe-area inset, so the screen lays out
    /// above it; the banner hides itself outside the free window. In a `NavigationStack` it goes on
    /// the stack's root view: an inset outside the stack does not reach the screens in it, which
    /// then lay out under the banner (at accessibility text sizes the remote's lower keys could not
    /// be reached).
    private func withFreeWindowBanner(_ content: some View) -> some View {
        content.safeAreaInset(edge: .bottom, spacing: 0) {
            FreeWindowBanner(remaining: model.environment.access.freeTimeRemaining) {
                model.openPaywall(from: .banner)
            }
            .padding(.horizontal, Tokens.Spacing.lg)
        }
    }

    /// Adding a TV from the remote. Cancel returns to the remote; without a TV there is nothing to
    /// return to.
    private func setupScreen(_ list: DiscoveryListModel) -> some View {
        NavigationStack {
            withFreeWindowBanner(DiscoveryListView(model: list, openSettings: SystemSettings.open))
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    if model.flow.lastDevice != nil {
                        ToolbarItem(placement: .cancellationAction) {
                            Button {
                                model.handle(.setupCancelled)
                            } label: {
                                Text(L10n.App.Action.cancel)
                            }
                            .accessibilityIdentifier("setup.cancel")
                        }
                    }
                }
        }
    }

    private func pairingScreen(_ pairing: PairingAttempt) -> some View {
        NavigationStack {
            withFreeWindowBanner(
                PairingView(
                    model: pairing.model,
                    troubleshootingTest: model.troubleshootingTest(forPairing: pairing),
                    openSettings: SystemSettings.open,
                    onPaired: { Task { await model.pairingSucceeded() } },
                    onClose: { model.handle(.pairingCancelled) }
                )
            )
        }
        .id(pairing.device.id)
    }

    /// The remote, with the TV menu as its title and the settings button. The Demo TV's remote
    /// shows the virtual TV with it.
    private func remoteScreen(_ remote: RemoteScreenModel) -> some View {
        NavigationStack {
            withFreeWindowBanner(
                Group {
                    if remote.device.tvProtocol == .demo {
                        DemoRemoteScreen(model: remote, exposesStateToUITests: model.environment.options.isUITesting)
                    } else {
                        RemoteScreen(model: remote)
                    }
                }
            )
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .principal) {
                    TVMenu(
                        current: remote.device,
                        savedTVs: model.savedTVs,
                        select: { model.selectTV($0) },
                        addTV: { model.handle(.addTV) }
                    )
                }
                ToolbarItem(placement: .primaryAction) {
                    Button {
                        HapticEngine.shared.play(.keyPress)
                        model.isSettingsPresented = true
                    } label: {
                        Image(systemName: "gearshape")
                            .accessibilityLabel(Text(L10n.Settings.title))
                    }
                    .accessibilityIdentifier("remote.settings")
                }
            }
        }
        .id(remote.device.id)
        .task(id: ObjectIdentifier(remote)) { await model.runRemote(remote) }
        .onChange(of: remote.failureCount) { model.commandFailed(on: remote) }
    }

    /// The hard paywall (ADR 0002): sign out and account deletion stay reachable through its
    /// buttons, with the same dialogs as Settings.
    @ViewBuilder
    private var lockedPaywall: some View {
        let settings = model.settings
        PaywallView(
            purchases: model.paywallPurchases,
            access: model.environment.access,
            presentation: .locked(
                model.lockReason,
                signOut: { settings.requestSignOut() },
                deleteAccount: { settings.requestAccountDeletion() }
            ),
            links: PaywallLinks(configuration: model.environment.configuration)
        )
        .accountActionDialogs(settings)
        .onAppear { model.lockedPaywallAppeared() }
    }

    /// While the account's access is decided, at most a moment after sign-in.
    private var checkingAccess: some View {
        ProgressView()
            .controlSize(.large)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .screenBackground()
            .accessibilityLabel(Text(L10n.App.checkingAccess))
            .accessibilityIdentifier("app.checkingAccess")
    }

    // MARK: - Sheets

    /// The closable paywall over the screen; opened from Settings, it shows over the settings sheet.
    private var isClosablePaywallOverScreen: Binding<Bool> {
        Binding(
            get: { model.isPaywallPresented && !model.isSettingsPresented },
            set: { isPresented in
                if !isPresented {
                    model.isPaywallPresented = false
                }
            }
        )
    }

    private var closablePaywall: some View {
        PaywallView(
            purchases: model.paywallPurchases,
            access: model.environment.access,
            presentation: .dismissible(close: { model.isPaywallPresented = false }),
            links: PaywallLinks(configuration: model.environment.configuration)
        )
    }

    private var settingsSheet: some View {
        NavigationStack {
            SettingsView(model: model.settings, onDone: { model.isSettingsPresented = false })
        }
        .sheet(isPresented: $model.isPaywallPresented) { closablePaywall }
    }

    private func troubleshootingSheet(for request: TroubleshootingRequest) -> some View {
        TroubleshootingSheet(
            context: request.context,
            test: model.troubleshootingTest(for: request.device),
            openSettings: SystemSettings.open,
            onPairAgain: model.pairAgainHandOff(for: request),
            onEnterIPAddress: { model.troubleshootingHandOff = .enterIPAddress }
        )
    }
}
