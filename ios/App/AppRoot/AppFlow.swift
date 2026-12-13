import RemoteCore

/// A top-level screen. Each feature runs its own steps inside its screen (email and code inside
/// `.signIn`, the local-network explainer and the discovery list inside `.setup`).
enum AppRoute: Hashable, Sendable {
    /// The value screen before sign-in (ADR 0001).
    case welcome
    /// Email and code (auth).
    case signIn
    /// The local-network explainer and the live discovery list (onboarding).
    case setup
    /// Pairing with the TV the user picked (pairing).
    case pairing(TVDevice)
    /// The remote of the active TV (remote).
    case remote(TVDevice)
    /// The hard paywall once the free window is over without a subscription (ADR 0002).
    case paywall
}

/// Something a feature reports to the app, which decides where to go next.
enum AppEvent: Hashable, Sendable {
    case welcomeFinished
    case signedIn
    case deviceChosen(TVDevice)
    case demoChosen(TVDevice)
    case paired(TVDevice)
    case pairingCancelled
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
    /// The TV the remote opens with, now and on the next launch.
    private(set) var lastDevice: TVDevice?
    /// False once the free window is over without a subscription (ADR 0002).
    var isAccessAllowed = true

    /// The first screen, decided from local data only: a cold start must reach the remote in
    /// under a second, so it never waits for the network.
    init(isSignedIn: Bool, lastDevice: TVDevice?) {
        self.lastDevice = lastDevice
        route = isSignedIn ? (lastDevice.map(AppRoute.remote) ?? .setup) : .welcome
    }

    /// What to show: the route, or the paywall when the route needs access the user does not have.
    /// Sign-in and the welcome screen never need it.
    var screen: AppRoute {
        switch route {
        case .welcome, .signIn, .paywall:
            return route
        case .setup, .pairing, .remote:
            return isAccessAllowed ? route : .paywall
        }
    }

    mutating func handle(_ event: AppEvent) {
        switch (event, route) {
        case (.welcomeFinished, .welcome):
            route = .signIn
        case (.signedIn, .signIn):
            route = lastDevice.map(AppRoute.remote) ?? .setup
        case (.deviceChosen(let device), .setup):
            route = .pairing(device)
        case (.demoChosen(let device), .setup), (.paired(let device), .pairing):
            lastDevice = device
            route = .remote(device)
        case (.pairingCancelled, .pairing), (.addTV, .remote):
            route = .setup
        case (.setupCancelled, .setup):
            if let lastDevice {
                route = .remote(lastDevice)
            }
        case (.signedOut, _):
            // Saved TVs belong to this phone, not to the account: they stay for the next sign-in.
            route = .welcome
        case (.accountDeleted, _):
            lastDevice = nil
            route = .welcome
        default:
            break
        }
    }
}
