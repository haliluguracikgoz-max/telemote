import XCTest

/// App Store screenshots (#30): the real app with the Demo TV and stub TVs, in each language, dark
/// and light, at the default text size, in portrait. Each screen is kept at the device's resolution,
/// status bar included, as the attachment `store-<language>-<nn>-<screen>-<dark|light>`, where `nn`
/// is its place in the listing (`StoreScreen`). They run only when store-screenshots.yml sets
/// `TEST_RUNNER_TELEMOTE_STORE_SCREENSHOTS=1`, once per simulator, and that workflow sets the status
/// bar. The stub account already subscribes, so no free-window banner and no price shows.
final class StoreScreenshotUITests: XCTestCase {
    override func setUpWithError() throws {
        try super.setUpWithError()
        let isEnabled = ProcessInfo.processInfo.environment["TELEMOTE_STORE_SCREENSHOTS"] == "1"
        try XCTSkipUnless(isEnabled, "Store screenshots run only in store-screenshots.yml (#30).")
        // A screen that cannot be reached must not cost the others.
        continueAfterFailure = true
    }

    @MainActor
    func testEnglish() {
        captureStoreScreens(in: .english)
    }

    @MainActor
    func testFrench() {
        captureStoreScreens(in: .french)
    }

    @MainActor
    func testSpanish() {
        captureStoreScreens(in: .spanish)
    }

    @MainActor
    func testTurkish() {
        captureStoreScreens(in: .turkish)
    }

    @MainActor
    func testArabic() {
        captureStoreScreens(in: .arabic)
    }

    /// Every store screen in `language`, dark, then light.
    @MainActor
    private func captureStoreScreens(in language: TestLanguage) {
        XCUIDevice.shared.orientation = .portrait
        for look in StoreLook.all(in: language) {
            captureRemote(look)
            captureTVList(look)
            capturePairingPrompt(look)
            captureSourceList(look)
            captureWelcome(look)
        }
    }

    /// 01: the Demo TV's remote at rest, once its chip says Connected. 04: the same with the number
    /// pad open. An iPad shows the number pad on the remote itself, with no key that opens it: its 01
    /// has the pad already, and it gets no 04.
    @MainActor
    private func captureRemote(_ look: StoreLook) {
        let app = launch(look, StoreLaunch.demoRemote)
        waitUntilConnected(in: app, language: look.language)
        keep(.remote, of: look, in: app)

        guard !element("remote.key.digit1", in: app).exists else { return }
        guard tap("remote.numberPadToggle", in: app), waitFor("remote.key.digit1", in: app).exists else { return }
        keep(.numberPad, of: look, in: app)
    }

    /// 02: the TV list of a signed-in user without a TV once it lists three TVs of different brands,
    /// with the Demo TV below them. 07: the troubleshooting center from the list's help link.
    @MainActor
    private func captureTVList(_ look: StoreLook) {
        let app = launch(look, StoreLaunch.tvList)
        let third = app.descendants(matching: .any).matching(identifier: "discovery.list.tv").element(boundBy: 2)
        XCTAssertTrue(third.waitForExistence(timeout: 15), "The TV list does not show three TVs")
        keep(.tvList, of: look, in: app)

        guard tap("discovery.list.help", in: app), waitFor("troubleshooting.done", in: app).exists else { return }
        keep(.troubleshooting, of: look, in: app)
    }

    /// 03: the pairing screen while the TV shows its Allow prompt: a signed-in user without a TV picks
    /// the stub TV, which asks to be allowed and waits (45 seconds, long enough for the shot).
    @MainActor
    private func capturePairingPrompt(_ look: StoreLook) {
        let app = launch(look, StoreLaunch.pairing)
        guard tap("discovery.list.tv", in: app), waitFor("pairing.countdown", in: app).exists else { return }
        keep(.pairing, of: look, in: app)
    }

    /// 05: the Source list over the Demo TV's remote. The TV input is chosen first, so the Demo TV
    /// shows a channel and the list marks the input on screen (an HDMI input would show "no signal").
    @MainActor
    private func captureSourceList(_ look: StoreLook) {
        let app = launch(look, StoreLaunch.demoRemote)
        waitUntilConnected(in: app, language: look.language)
        guard openSourceList(in: app) else { return }
        element("remote.source.input.tv", in: app).tap()
        XCTAssertTrue(waitUntilGone("remote.source.list", in: app), "The Source list stayed open after a choice")
        XCTAssertTrue(
            label(of: "demo.lastCommand", in: app, becomes: "switchInput.tv", timeout: 5),
            "The Demo TV did not switch to its TV input"
        )

        guard openSourceList(in: app) else { return }
        let marked = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "isSelected == true"),
            object: element("remote.source.input.tv", in: app)
        )
        XCTAssertEqual(XCTWaiter().wait(for: [marked], timeout: 10), .completed, "The TV input is not marked")
        keep(.source, of: look, in: app)
    }

    /// 06: the first run's value screen.
    @MainActor
    private func captureWelcome(_ look: StoreLook) {
        let app = launch(look, StoreLaunch.welcome)
        guard waitFor("onboarding.welcome.title", in: app).exists else { return }
        keep(.welcome, of: look, in: app)
    }

    @MainActor
    private func launch(_ look: StoreLook, _ arguments: [String]) -> XCUIApplication {
        let app = XCUIApplication.telemote(language: look.language, arguments: arguments + look.launchArguments)
        app.launch()
        return app
    }

    /// Keeps the whole screen at the device's resolution, status bar included, once no free-window
    /// banner shows (the account links a moment after launch) and the screen has settled.
    @MainActor
    private func keep(_ screen: StoreScreen, of look: StoreLook, in app: XCUIApplication) {
        let name = look.name(of: screen)
        XCTAssertTrue(waitUntilGone("paywall.banner", in: app), "The free-window banner shows on \(name)")
        // A sheet that just opened, the status chip and the Demo TV's picture settle first.
        Thread.sleep(forTimeInterval: 1)
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    /// Waits for the remote's status chip to say Connected: the Demo TV connects a moment after the
    /// remote appears.
    @MainActor
    private func waitUntilConnected(in app: XCUIApplication, language: TestLanguage) {
        let chip = waitFor("remote.status", in: app)
        let connected = NSPredicate(format: "label ==[cd] %@", language.connectedStatus)
        let expectation = XCTNSPredicateExpectation(predicate: connected, object: chip)
        if XCTWaiter().wait(for: [expectation], timeout: 15) != .completed {
            XCTFail("The status chip never said \(language.connectedStatus)")
        }
    }

    /// Opens the Source list and waits for its inputs. A press before the session connected finds no
    /// TV: the list then says it couldn't get the sources, and Try Again asks again.
    @MainActor
    private func openSourceList(in app: XCUIApplication) -> Bool {
        guard tap("remote.source", in: app) else { return false }
        let firstInput = element("remote.source.input.tv", in: app)
        var attempts = 0
        while !firstInput.waitForExistence(timeout: 5), attempts < 3 {
            let retry = element("remote.source.retry", in: app)
            if retry.exists {
                retry.tap()
            }
            attempts += 1
        }
        XCTAssertTrue(firstInput.exists, "The Source list shows no inputs")
        return firstInput.exists
    }

    /// Waits for the element and taps it; false, with a failure, when it never appears.
    @MainActor
    private func tap(_ identifier: String, in app: XCUIApplication) -> Bool {
        let target = waitFor(identifier, in: app)
        guard target.exists else { return false }
        target.tap()
        return true
    }
}

/// The store screens, named by their place in the listing.
private enum StoreScreen: String {
    case remote = "01-remote"
    case tvList = "02-tv-list"
    case pairing = "03-pairing"
    case numberPad = "04-numberpad"
    case source = "05-source"
    case welcome = "06-welcome"
    case troubleshooting = "07-troubleshooting"
}

/// One look of the store screenshots: a language, dark or light, at the default text size.
private struct StoreLook {
    let language: TestLanguage
    let isDark: Bool

    /// Dark, then light.
    static func all(in language: TestLanguage) -> [StoreLook] {
        [true, false].map { StoreLook(language: language, isDark: $0) }
    }

    /// Passed to the app at launch: the app sets the look itself (`XCUIDevice.appearance` does not
    /// switch the CI simulator).
    var launchArguments: [String] {
        LaunchArgument.defaultTextSize + [LaunchArgument.appearancePrefix + appearance]
    }

    /// The attachment's name: `store-ar-01-remote-dark`.
    func name(of screen: StoreScreen) -> String {
        "store-\(language.rawValue)-\(screen.rawValue)-\(appearance)"
    }

    private var appearance: String {
        isDark ? "dark" : "light"
    }
}

/// What the store flows launch with: the stub backend and, once signed in, an account that already
/// subscribes.
private enum StoreLaunch {
    /// A returning user on the Demo TV's remote.
    static let demoRemote = LaunchArgument.returningDemoUser + [LaunchArgument.stubSubscribed]
    /// A user without a TV whose TV list finds three TVs of different brands.
    static let tvList = signedInWithoutTV + [LaunchArgument.stubTVLineup, LaunchArgument.stubSubscribed]
    /// A user without a TV whose TV list finds the stub TV that asks to be allowed.
    static let pairing = signedInWithoutTV + [LaunchArgument.stubTVAsksToPair, LaunchArgument.stubSubscribed]
    /// A fresh install: the first run starts with the value screen.
    static let welcome = LaunchArgument.freshInstall

    /// Signed in, with no TV saved: the app opens on the TV list.
    private static let signedInWithoutTV = LaunchArgument.freshInstall + [LaunchArgument.signedIn]
}

extension TestLanguage {
    /// The remote's status chip once the TV is connected: `remote.status.connected` in
    /// `shared/i18n/features/remote.json`.
    fileprivate var connectedStatus: String {
        switch self {
        case .english: "Connected"
        case .french: "Connecté"
        case .spanish: "Conectado"
        case .turkish: "Bağlı"
        case .arabic: "متصل"
        }
    }
}
