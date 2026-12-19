import Foundation

/// How this launch was started. The switches exist for UI tests and only in DEBUG builds: a
/// Release build ignores every argument, so a shipped app can never reach the stub backend or
/// skip sign-in.
struct LaunchOptions: Hashable, Sendable {
    /// Talk to the in-process stub of `docs/API.md` instead of the Railway backend.
    var usesStubBackend = false
    /// Keep data in a separate test location (never the user's real data), animations off.
    var isUITesting = false
    /// Start like a fresh install: wipe the test location (account, saved TVs, credentials).
    var resetsState = false
    /// Start signed in to the stub backend (skips the sign-in screens).
    var startsSignedIn = false
    /// Start signed in with the first run not finished: past the value screen, with the steps after
    /// sign-in (the measurement consent, the local network explainer) still ahead. Implies
    /// `startsSignedIn`.
    var resumesFirstRun = false
    /// Start with the Demo TV saved and selected (the returning-user path).
    var startsWithDemoTV = false
    /// Stub backend only: sign-in emails cannot be sent (`503 email_unavailable`).
    var stubEmailUnavailable = false
    /// Stub backend only: protocols whose kill switch is on (`TVProtocol` raw values).
    var stubKillSwitches: Set<String> = []
    /// Stub backend only: the configuration's `minimumAppVersion` (the update screen when it is
    /// newer than the app). nil keeps the stub's default, the first release.
    var stubMinimumAppVersion: String?
    /// Stub backend only: accounts get a free window that has already ended (the hard paywall).
    var stubFreeWindowEnded = false
    /// Stub backend only: the App Store storefront's country (ISO 3166-1 alpha-3) that Apple Ads
    /// measurement sees instead of StoreKit's. nil means "USA", where no consent step is needed.
    var stubStorefront: String?
    /// Purchases go to a fixed in-process offer instead of RevenueCat and the App Store. Always on
    /// with the stub backend: its made-up user ids must never reach RevenueCat.
    var usesStubPurchases = false
    /// UI tests only: the user already shares usage and diagnostics, as after a yes in onboarding.
    var startsSharingUsage = false
    /// UI tests only: "Share usage and diagnostics" is unanswered, so onboarding asks. Otherwise the
    /// stub user already declined, and flows that test something else never meet the step.
    var asksUsageSharing = false
    /// UI tests only: the app in light or dark whatever the simulator shows, for the snapshot tests
    /// (`XCUIDevice.appearance` does not switch the CI simulator). nil follows the system.
    var appearance: Appearance?
    /// UI tests only: the TV list finds one stub TV (`StubTV`), and connecting to it fails at once
    /// as if the TV did not answer, so the pairing screen can be tested without a TV.
    var usesStubTV = false
    /// UI tests only: the stub TV asks to be allowed instead of failing, so the pairing screen shows
    /// the TV's prompt and its countdown (`AskingTVController`). Implies `usesStubTV`.
    var stubTVAsksToPair = false
    #if DEBUG
    /// UI tests only: the TV list finds three stub TVs of different brands, named in the app's
    /// language (`StubTV.lineup`), for the App Store screenshots; connecting to any of them fails at
    /// once. Implies `usesStubTV`.
    var stubTVLineup = false
    /// UI tests only: the stub TV is on the network but does not respond (#28). It announces itself,
    /// which a stub hears in place of the network (`StubTVPresence`), and answers nothing: the TV list
    /// finds only this TV, and connecting to it fails at once. Implies `usesStubTV`.
    var stubTVNotResponding = false
    /// UI tests only: start with the stub TV saved and selected, so its remote opens. The TV looks
    /// off, or with `stubTVNotResponding` on but out of reach. Implies `usesStubTV`.
    var startsWithStubTV = false
    /// Stub backend only: the account already subscribes, as after a purchase
    /// (`SubscribedStubPurchases`), so the app shows no free-window banner: the App Store screenshots.
    var stubSubscribed = false
    #endif

    /// A normal launch.
    static let standard = LaunchOptions()

    /// A look the UI tests can ask for.
    enum Appearance: String, Hashable, Sendable {
        case light
        case dark
    }

    /// The arguments UI tests pass (`XCUIApplication.launchArguments`).
    enum Argument {
        static let stubBackend = "--stub-backend"
        static let uiTesting = "--ui-testing"
        static let resetState = "--reset-state"
        static let signedIn = "--signed-in"
        static let resumeFirstRun = "--resume-first-run"
        static let demoTV = "--demo-tv"
        static let stubEmailUnavailable = "--stub-email-unavailable"
        static let stubFreeWindowEnded = "--stub-free-window-ended"
        static let stubPurchases = "--stub-purchases"
        static let sharingUsage = "--sharing-usage"
        static let askUsageSharing = "--ask-usage-sharing"
        static let stubTV = "--stub-tv"
        static let stubTVAsksToPair = "--stub-tv-asks-to-pair"
        #if DEBUG
        static let stubTVLineup = "--stub-tv-lineup"
        static let stubTVNotResponding = "--stub-tv-not-responding"
        static let stubTVSaved = "--stub-tv-saved"
        static let stubSubscribed = "--stub-subscribed"
        #endif
        /// Followed by `=<protocol>`, for example `--stub-kill-switch=samsung`; repeatable.
        static let stubKillSwitchPrefix = "--stub-kill-switch="
        /// Followed by `=<version>`, for example `--stub-minimum-version=99.0`.
        static let stubMinimumVersionPrefix = "--stub-minimum-version="
        /// Followed by `=<country>`, ISO 3166-1 alpha-3, for example `--stub-storefront=FRA`.
        static let stubStorefrontPrefix = "--stub-storefront="
        /// Followed by `=light` or `=dark`, for example `--ui-appearance=dark`.
        static let appearancePrefix = "--ui-appearance="
    }
}

extension LaunchOptions {
    /// Parses process arguments. Unknown arguments (`-AppleLanguages (ar)`) are left to the system.
    init(arguments: [String]) {
        self.init()
        #if DEBUG
        let flags = Set(arguments)
        usesStubBackend = flags.contains(Argument.stubBackend)
        isUITesting = flags.contains(Argument.uiTesting)
        resetsState = flags.contains(Argument.resetState)
        resumesFirstRun = flags.contains(Argument.resumeFirstRun)
        startsSignedIn = flags.contains(Argument.signedIn) || resumesFirstRun
        startsWithDemoTV = flags.contains(Argument.demoTV)
        stubEmailUnavailable = flags.contains(Argument.stubEmailUnavailable)
        stubFreeWindowEnded = flags.contains(Argument.stubFreeWindowEnded)
        usesStubPurchases = flags.contains(Argument.stubPurchases) || usesStubBackend
        startsSharingUsage = flags.contains(Argument.sharingUsage)
        asksUsageSharing = flags.contains(Argument.askUsageSharing)
        stubTVAsksToPair = flags.contains(Argument.stubTVAsksToPair)
        stubTVLineup = flags.contains(Argument.stubTVLineup)
        stubTVNotResponding = flags.contains(Argument.stubTVNotResponding)
        startsWithStubTV = flags.contains(Argument.stubTVSaved)
        let impliesStubTV = stubTVAsksToPair || stubTVLineup || stubTVNotResponding || startsWithStubTV
        usesStubTV = flags.contains(Argument.stubTV) || impliesStubTV
        stubSubscribed = flags.contains(Argument.stubSubscribed)
        for argument in arguments where argument.hasPrefix(Argument.stubKillSwitchPrefix) {
            let value = argument.dropFirst(Argument.stubKillSwitchPrefix.count)
            if !value.isEmpty {
                stubKillSwitches.insert(String(value))
            }
        }
        for argument in arguments where argument.hasPrefix(Argument.stubStorefrontPrefix) {
            let value = argument.dropFirst(Argument.stubStorefrontPrefix.count)
            stubStorefront = value.isEmpty ? nil : String(value)
        }
        for argument in arguments where argument.hasPrefix(Argument.stubMinimumVersionPrefix) {
            let value = argument.dropFirst(Argument.stubMinimumVersionPrefix.count)
            stubMinimumAppVersion = value.isEmpty ? nil : String(value)
        }
        for argument in arguments where argument.hasPrefix(Argument.appearancePrefix) {
            appearance = Appearance(rawValue: String(argument.dropFirst(Argument.appearancePrefix.count)))
        }
        #endif
    }

    /// The running process's options.
    static var current: LaunchOptions {
        LaunchOptions(arguments: ProcessInfo.processInfo.arguments)
    }
}
