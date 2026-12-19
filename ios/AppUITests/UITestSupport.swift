import XCTest

/// The five app languages, with the locale and writing direction each UI test runs in.
enum TestLanguage: String, CaseIterable {
    case english = "en"
    case french = "fr"
    case spanish = "es"
    case turkish = "tr"
    case arabic = "ar"

    var locale: String {
        switch self {
        case .english: "en_US"
        case .french: "fr_FR"
        case .spanish: "es_ES"
        case .turkish: "tr_TR"
        case .arabic: "ar_SA"
        }
    }

    var isRightToLeft: Bool { self == .arabic }
}

/// The DEBUG-only launch arguments the app understands (`ios/App/AppRoot/LaunchOptions.swift`).
enum LaunchArgument {
    static let stubBackend = "--stub-backend"
    static let uiTesting = "--ui-testing"
    static let resetState = "--reset-state"
    static let signedIn = "--signed-in"
    /// Signed in, with the first run past the value screen: the steps after sign-in come next.
    static let resumeFirstRun = "--resume-first-run"
    static let demoTV = "--demo-tv"
    static let stubEmailUnavailable = "--stub-email-unavailable"
    static let stubFreeWindowEnded = "--stub-free-window-ended"
    static let stubPurchases = "--stub-purchases"
    /// "Share usage and diagnostics" is unanswered, so onboarding asks. Without it the stub user
    /// already declined, and flows that test something else never meet the step.
    static let askUsageSharing = "--ask-usage-sharing"
    /// Followed by an ISO 3166-1 alpha-3 country: the App Store storefront that Apple Ads
    /// measurement sees. Without it the stub's storefront is "USA", where nothing is asked.
    static let stubStorefrontPrefix = "--stub-storefront="
    /// Followed by a version: the stub configuration's `minimumAppVersion`. A version newer than the
    /// app's brings up the update screen after the first configuration check.
    static let stubMinimumVersionPrefix = "--stub-minimum-version="
    /// Followed by `light` or `dark`: the app's look whatever the simulator's
    /// (`XCUIDevice.appearance` does not switch the CI simulator).
    static let appearancePrefix = "--ui-appearance="
    /// The TV list finds one stub TV; connecting to it fails at once, as if the TV did not answer.
    static let stubTV = "--stub-tv"
    /// The stub TV asks to be allowed instead, as a new TV does: the pairing screen shows the TV's
    /// prompt and its countdown, and nobody answers it. Implies `stubTV`.
    static let stubTVAsksToPair = "--stub-tv-asks-to-pair"
    /// The TV list finds three stub TVs of different brands instead, named in the app's language, for
    /// the App Store screenshots; connecting to any of them fails at once. Implies `stubTV`.
    static let stubTVLineup = "--stub-tv-lineup"
    /// The stub TV is on the network but does not respond (#28): it announces itself, and answers
    /// nothing. The TV list finds only this TV and says to restart it. Implies `stubTV`.
    static let stubTVNotResponding = "--stub-tv-not-responding"
    /// The stub TV is saved and was used last, so the app opens its remote. The TV never answers: the
    /// remote calls it off, or with `stubTVNotResponding` says to restart it. Implies `stubTV`.
    static let stubTVSaved = "--stub-tv-saved"
    /// The stub account already subscribes, as after a purchase: once its purchases link, a moment
    /// after launch, the app shows no free-window banner.
    static let stubSubscribed = "--stub-subscribed"
    /// The default text size (Large), set for the app at launch.
    static let defaultTextSize = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryL"]
    /// The text size AX3 (accessibility extra large), set for the app at launch.
    static let accessibilityTextSize = [
        "-UIPreferredContentSizeCategoryName",
        "UICTContentSizeCategoryAccessibilityXL",
    ]
    /// The largest text size, AX5 (accessibility extra extra extra large), set for the app at launch.
    static let largestTextSize = [
        "-UIPreferredContentSizeCategoryName",
        "UICTContentSizeCategoryAccessibilityXXXL",
    ]

    /// A fresh install talking to the stub backend: what most flows start from.
    static let freshInstall = [uiTesting, stubBackend, resetState]
    /// A signed-in user whose last TV is the Demo TV: the returning-user path.
    static let returningDemoUser = freshInstall + [signedIn, demoTV]
    /// A signed-in user whose free window ended, with the fixed offer instead of the App Store:
    /// the hard paywall, with no network and no StoreKit.
    static let lockedUser = freshInstall + [signedIn, demoTV, stubFreeWindowEnded, stubPurchases]
    /// Signed in in France, where Apple Ads measurement needs consent: the first run asks next.
    static let firstRunInConsentRegion = freshInstall + [resumeFirstRun, stubStorefrontPrefix + "FRA"]
    /// Signed in, with usage sharing unanswered: the first run asks about it next.
    static let firstRunAskingUsageSharing = freshInstall + [resumeFirstRun, askUsageSharing]
    /// A signed-in user without a saved TV, whose TV is on the network but does not respond: the TV
    /// list says to restart it.
    static let unresponsiveTVInList = freshInstall + [signedIn, stubTVNotResponding]
    /// The same TV, saved: its remote says to restart it once the session has tried to connect for
    /// about ten seconds.
    static let unresponsiveSavedTV = unresponsiveTVInList + [stubTVSaved]
}

/// Test data for the DEBUG stub backend; not real accounts or secrets.
enum StubAccount {
    static let email = "tester@example.com"
    /// The code the stub backend accepts (`StubBackend.code`).
    static let code = "123456"
}

extension XCUIApplication {
    /// An app that starts in `language` with the given launch arguments.
    static func telemote(language: TestLanguage = .english, arguments: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-AppleLanguages", "(\(language.rawValue))", "-AppleLocale", language.locale]
        app.launchArguments += arguments
        return app
    }
}

extension XCTestCase {
    /// Keeps a screenshot of the whole screen in the result bundle. CI exports it as
    /// `<name>.png` into the ios-screenshots artifact, so names must be unique per run.
    @MainActor
    func keepScreenshot(of app: XCUIApplication, named name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    /// Waits for the element with `identifier` (any element type) and returns it.
    @MainActor
    @discardableResult
    func waitFor(
        _ identifier: String,
        in app: XCUIApplication,
        timeout: TimeInterval = 15,
        file: StaticString = #filePath,
        line: UInt = #line
    ) -> XCUIElement {
        let element = app.descendants(matching: .any)[identifier].firstMatch
        let appeared = element.waitForExistence(timeout: timeout)
        XCTAssertTrue(appeared, "\(identifier) did not appear", file: file, line: line)
        return element
    }

    /// The element with `identifier` (any element type), without waiting.
    @MainActor
    func element(_ identifier: String, in app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any)[identifier].firstMatch
    }

    /// Waits until the element with `identifier` no longer exists; false on timeout.
    @MainActor
    func waitUntilGone(_ identifier: String, in app: XCUIApplication, timeout: TimeInterval = 10) -> Bool {
        let gone = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "exists == false"),
            object: element(identifier, in: app)
        )
        return XCTWaiter().wait(for: [gone], timeout: timeout) == .completed
    }

    /// Swipes up through a list until the element with `identifier` can be tapped (at most six
    /// swipes) and returns it.
    @MainActor
    func scrollTo(_ identifier: String, in app: XCUIApplication) -> XCUIElement {
        let target = element(identifier, in: app)
        var swipes = 0
        while !(target.exists && target.isHittable), swipes < 6 {
            app.swipeUp()
            swipes += 1
        }
        return target
    }

    /// Taps the Demo TV remote's `remote.key.<key>` until the Demo TV reports it (a press before the
    /// session connected only shows a toast); where the remote scrolls, the tap scrolls the key
    /// into view first. False if the Demo TV never reports it, with a failure if a tap opened the
    /// paywall instead.
    @MainActor
    func pressDemoKey(_ key: String, in app: XCUIApplication, attempts: Int = 1) -> Bool {
        let button = waitFor("remote.key.\(key)", in: app)
        for _ in 0..<attempts {
            button.tap()
            if label(of: "demo.lastCommand", in: app, becomes: "key.\(key)", timeout: 5) {
                return true
            }
            if element("paywall.screen", in: app).exists {
                XCTFail("A tap meant for \(key) opened the paywall")
                return false
            }
        }
        return false
    }

    /// Waits until the label of the element with `identifier` is `expected`; false on timeout.
    @MainActor
    func label(
        of identifier: String,
        in app: XCUIApplication,
        becomes expected: String,
        timeout: TimeInterval
    ) -> Bool {
        let predicate = NSPredicate(format: "label == %@", expected)
        let expectation = XCTNSPredicateExpectation(predicate: predicate, object: element(identifier, in: app))
        return XCTWaiter().wait(for: [expectation], timeout: timeout) == .completed
    }
}
