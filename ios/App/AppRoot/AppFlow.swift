import RemoteCore

/// A top-level screen. Each feature runs its own steps inside its screen.
enum AppRoute: Hashable, Sendable {
    /// The first run, driven by onboarding's `OnboardingModel`: the value screen (ADR 0001), sign-in
    /// (auth's screen, shown inside it), the local-network explainer and the discovery list.
    case onboarding
    /// Sign-in after a sign-out, once onboarding is complete (auth).
    case signIn
    /// The discovery list on its own, to add or switch a TV after onboarding.
    case setup
    /// Pairing with the TV the user picked (pairing).
    case pairing(TVDevice)
    /// The remote of the active TV (remote).
    case remote(TVDevice)
    /// The hard paywall once the free window is over without a subscription (ADR 0002).
    case paywall
    /// A short progress state while the account's access is not known yet.
    case checkingAccess
}

/// Whether the signed-in account may use the app (ADR 0002), as the access service decides it.
enum AccessGate: Hashable, Sendable {
    /// In the free window, or subscribed.
    case allowed
    /// Not known yet: signed in, nothing cached and no answer yet. Rare and short.
    case checking
    /// The free window is over without a subscription: the hard paywall.
    case locked
}

/// Something a feature reports to the app, which decides where to go next.
enum AppEvent: Hashable, Sendable {
    /// A session started (auth).
    case signedIn
    /// The user picked a TV to pair (discovery, inside onboarding or on its own).
    case deviceChosen(TVDevice)
    /// The user opened the Demo TV (discovery).
    case demoChosen(TVDevice)
    case paired(TVDevice)
    case pairingCancelled
    /// Pair the remote's TV again, from scratch (the remote's failure panel or troubleshooting).
    case pairAgain(TVDevice)
    /// Switch the remote to another saved TV (the remote's TV menu).
    case tvSelected(TVDevice)
    /// Add a TV, from the remote.
    case addTV
    case setupCancelled
    case signedOut
    case accountDeleted
}

/// The app's top-level navigation as a pure state machine, so every path is unit tested. An event
/// that does not fit the current screen is ignored: a late callback (a pairing that finishes after
/// sign-out) can never navigate.
struct AppFlow: Hashable, Sendable {
    /// Where the user is in the flow.
    private(set) var route: AppRoute
    private(set) var isSignedIn: Bool
    /// The TV the remote opens with, now and on the next launch.
    private(set) var lastDevice: TVDevice?
    /// True once a TV was paired: a signed-out user then goes straight to sign-in.
    private(set) var isOnboardingComplete: Bool
    /// The account's access; only screens after sign-in depend on it.
    var access = AccessGate.allowed
    /// The screen a pairing started from, so cancelling it returns there.
    private var pairingOrigin = AppRoute.setup

    /// The first screen, decided from local data only: a cold start must reach the remote in
    /// under a second, so it never waits for the network.
    init(isSignedIn: Bool, lastDevice: TVDevice?, isOnboardingComplete: Bool) {
        self.isSignedIn = isSignedIn
        self.lastDevice = lastDevice
        self.isOnboardingComplete = isOnboardingComplete
        route = Self.home(isSignedIn: isSignedIn, lastDevice: lastDevice, isOnboardingComplete: isOnboardingComplete)
    }

    /// What to show: the route, or the paywall (or the access check) when a signed-in route needs
    /// access the account does not have (yet). Signed out, nothing is gated.
    var screen: AppRoute {
        guard isSignedIn else { return route }
        switch route {
        case .signIn, .paywall, .checkingAccess:
            return route
        case .onboarding, .setup, .pairing, .remote:
            switch access {
            case .allowed:
                return route
            case .checking:
                return .checkingAccess
            case .locked:
                return .paywall
            }
        }
    }

    mutating func handle(_ event: AppEvent) {
        switch (event, route) {
        case (.signedIn, .onboarding):
            // Onboarding goes on with the explainer; the app tells `OnboardingModel`.
            isSignedIn = true
        case (.signedIn, .signIn):
            isSignedIn = true
            route = Self.home(isSignedIn: true, lastDevice: lastDevice, isOnboardingComplete: isOnboardingComplete)
        case (.deviceChosen(let device), .onboarding), (.deviceChosen(let device), .setup):
            guard isSignedIn else { return }
            pairingOrigin = route
            route = .pairing(device)
        case (.demoChosen(let device), .onboarding), (.demoChosen(let device), .setup):
            guard isSignedIn else { return }
            lastDevice = device
            route = .remote(device)
        case (.paired(let device), .pairing):
            lastDevice = device
            isOnboardingComplete = true
            route = .remote(device)
        case (.pairingCancelled, .pairing):
            route = pairingOrigin
        case (.pairAgain(let device), .remote):
            pairingOrigin = route
            route = .pairing(device)
        case (.tvSelected(let device), .remote):
            lastDevice = device
            route = .remote(device)
        case (.addTV, .remote):
            route = .setup
        case (.setupCancelled, .setup):
            if let lastDevice {
                route = .remote(lastDevice)
            }
        case (.signedOut, _):
            // Saved TVs belong to this phone, not to the account: they stay for the next sign-in.
            isSignedIn = false
            route = isOnboardingComplete ? .signIn : .onboarding
        case (.accountDeleted, _):
            // The app wipes everything it kept on the phone, onboarding progress included.
            isSignedIn = false
            lastDevice = nil
            isOnboardingComplete = false
            route = .onboarding
        default:
            break
        }
    }

    /// Where a launch or a sign-in lands.
    private static func home(isSignedIn: Bool, lastDevice: TVDevice?, isOnboardingComplete: Bool) -> AppRoute {
        guard isSignedIn else { return isOnboardingComplete ? .signIn : .onboarding }
        if let lastDevice {
            return .remote(lastDevice)
        }
        return isOnboardingComplete ? .setup : .onboarding
    }
}
