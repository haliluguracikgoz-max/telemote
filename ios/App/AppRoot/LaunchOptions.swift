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
    /// Start with the Demo TV saved and selected (the returning-user path).
    var startsWithDemoTV = false
    /// Stub backend only: sign-in emails cannot be sent (`503 email_unavailable`).
    var stubEmailUnavailable = false
    /// Stub backend only: protocols whose kill switch is on (`TVProtocol` raw values).
    var stubKillSwitches: Set<String> = []

    /// A normal launch.
    static let standard = LaunchOptions()

    /// The arguments UI tests pass (`XCUIApplication.launchArguments`).
    enum Argument {
        static let stubBackend = "--stub-backend"
        static let uiTesting = "--ui-testing"
        static let resetState = "--reset-state"
        static let signedIn = "--signed-in"
        static let demoTV = "--demo-tv"
        static let stubEmailUnavailable = "--stub-email-unavailable"
        /// Followed by `=<protocol>`, for example `--stub-kill-switch=samsung`; repeatable.
        static let stubKillSwitchPrefix = "--stub-kill-switch="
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
        startsSignedIn = flags.contains(Argument.signedIn)
        startsWithDemoTV = flags.contains(Argument.demoTV)
        stubEmailUnavailable = flags.contains(Argument.stubEmailUnavailable)
        for argument in arguments where argument.hasPrefix(Argument.stubKillSwitchPrefix) {
            let value = argument.dropFirst(Argument.stubKillSwitchPrefix.count)
            if !value.isEmpty {
                stubKillSwitches.insert(String(value))
            }
        }
        #endif
    }

    /// The running process's options.
    static var current: LaunchOptions {
        LaunchOptions(arguments: ProcessInfo.processInfo.arguments)
    }
}
