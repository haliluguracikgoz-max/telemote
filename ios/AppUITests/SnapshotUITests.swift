import XCTest

/// Snapshot tests (#26): the key screens in 5 languages, light and dark, at the default text size
/// and at AX3, compared with the references in `Snapshots/<device>-<iOS version>/` (rules in
/// `SnapshotSettings`, how to record in `Snapshots/README.md`). They run only in snapshot runs,
/// which ios.yml starts for the snapshots commit tag or its dispatch input.
final class SnapshotUITests: XCTestCase {
    override func setUpWithError() throws {
        try super.setUpWithError()
        try XCTSkipUnless(SnapshotSettings.isEnabled, "Snapshot tests run only in snapshot runs (#26).")
        // One changed screen must not hide the others.
        continueAfterFailure = true
    }

    @MainActor
    func testEnglish() {
        verifyKeyScreens(in: .english)
    }

    @MainActor
    func testFrench() {
        verifyKeyScreens(in: .french)
    }

    @MainActor
    func testSpanish() {
        verifyKeyScreens(in: .spanish)
    }

    @MainActor
    func testTurkish() {
        verifyKeyScreens(in: .turkish)
    }

    @MainActor
    func testArabic() {
        verifyKeyScreens(in: .arabic)
    }

    /// Every key screen in `language`, in each of its four looks.
    @MainActor
    private func verifyKeyScreens(in language: TestLanguage) {
        for variant in SnapshotVariant.all(in: language) {
            verifyFirstRun(variant)
            verifyConsentAndDiscovery(variant)
            verifyUnresponsiveTVInList(variant)
            verifyPairingPrompt(variant)
            verifyRemote(variant)
            verifyUnresponsiveSavedTV(variant)
            verifyLockedPaywall(variant)
            verifyUpdateScreen(variant)
        }
    }

    /// A fresh install: welcome, then sign-in and the code screen, which open with the keyboard.
    @MainActor
    private func verifyFirstRun(_ variant: SnapshotVariant) {
        let app = launch(variant, LaunchArgument.freshInstall)
        let title = waitFor("onboarding.welcome.title", in: app)
        guard title.exists else { return }
        // The hero's radio waves pulse, so everything above the title is left out.
        let hero = CGRect(x: 0, y: 0, width: app.frame.width, height: max(title.frame.minY - 4, 0))
        verifySnapshot(named: "welcome-\(variant.name)", of: app, masking: [hero])

        guard tap("onboarding.welcome.continue", in: app) else { return }
        let email = waitFor("auth.email.field", in: app)
        waitFor("paywall.notice", in: app)
        bringUpKeyboard(for: "auth.email.field", in: app)
        // The keyboard is the system's, so it is left out.
        verifySnapshot(named: "sign-in-\(variant.name)", of: app, masking: snapshotMasks(in: app, keyboard: true))

        guard email.exists else { return }
        email.tap()
        email.typeText(StubAccount.email + "\n")
        guard waitFor("auth.code.field", in: app).exists else { return }
        bringUpKeyboard(for: "auth.code.field", in: app)
        // The resend button counts down every second.
        let masks = snapshotMasks(in: app, keyboard: true, identifiers: ["auth.code.resend"])
        verifySnapshot(named: "code-\(variant.name)", of: app, masking: masks)
    }

    /// The sign-in and code screens focus their field as they appear. If no keyboard has come up after
    /// five seconds, that focus did not take during the push (build 9: 3 of 20 code shots, since fixed
    /// in the code screen), and a tap on the field does what the screen meant to, so each shot shows
    /// the screen as it opens. CodeFieldFocusUITests checks the focus itself.
    @MainActor
    private func bringUpKeyboard(for field: String, in app: XCUIApplication) {
        guard !app.keyboards.firstMatch.waitForExistence(timeout: 5) else { return }
        element(field, in: app).tap()
    }

    /// Apple Ads measurement (asked in France), usage sharing (asked everywhere), the local network
    /// explainer, the TV list once the search has given up, and troubleshooting from the list.
    @MainActor
    private func verifyConsentAndDiscovery(_ variant: SnapshotVariant) {
        let app = launch(variant, LaunchArgument.firstRunInConsentRegion + [LaunchArgument.askUsageSharing])
        guard waitFor("onboarding.measurement.title", in: app).exists else { return }
        verifySnapshot(named: "measurement-\(variant.name)", of: app)

        guard tap("onboarding.measurement.decline", in: app) else { return }
        guard waitFor("onboarding.analytics.title", in: app).exists else { return }
        verifySnapshot(named: "analytics-\(variant.name)", of: app)

        guard tap("onboarding.analytics.decline", in: app) else { return }
        guard waitFor("onboarding.permission.continue", in: app).exists else { return }
        verifySnapshot(named: "local-network-\(variant.name)", of: app)

        guard tap("onboarding.permission.continue", in: app) else { return }
        // With no TV, the list stops pulsing after 15 seconds and shows its tips.
        guard waitFor("discovery.list.tips", in: app, timeout: 30).exists else { return }
        verifySnapshot(named: "tv-list-\(variant.name)", of: app)

        guard tap("discovery.list.help", in: app) else { return }
        guard waitFor("troubleshooting.done", in: app).exists else { return }
        verifySnapshot(named: "troubleshooting-\(variant.name)", of: app)
    }

    /// The TV list when the only TV on the network does not respond (#28): how to restart it.
    @MainActor
    private func verifyUnresponsiveTVInList(_ variant: SnapshotVariant) {
        let app = launch(variant, LaunchArgument.unresponsiveTVInList)
        // A spinner turns under the steps until the search gives up after 15 seconds. Then the list
        // keeps the TV and offers to search again.
        guard waitFor("discovery.list.searchAgain", in: app, timeout: 30).exists else { return }
        waitFor("paywall.banner.timeLeft", in: app)
        verifySnapshot(named: "tv-list-not-responding-\(variant.name)", of: app)
    }

    /// The pairing screen while the TV shows its Allow prompt: a signed-in user without a TV opens
    /// on the TV list and picks the stub TV, which asks to be allowed and waits.
    @MainActor
    private func verifyPairingPrompt(_ variant: SnapshotVariant) {
        let arguments = LaunchArgument.freshInstall + [LaunchArgument.signedIn, LaunchArgument.stubTVAsksToPair]
        let app = launch(variant, arguments)
        guard tap("discovery.list.tv", in: app) else { return }
        guard waitFor("pairing.countdown", in: app).exists else { return }
        waitFor("paywall.banner", in: app)
        verifySnapshot(named: "pairing-\(variant.name)", of: app, masking: pairingPromptMasks(in: app))
    }

    /// The drawn TV's remote pulses, and the countdown's ring and the seconds under it change every
    /// second, so the drawing (between the navigation bar and the title) and everything from the
    /// ring down are left out. The prompt stays for its 30-second countdown and 15 seconds more,
    /// long enough for the shot.
    @MainActor
    private func pairingPromptMasks(in app: XCUIApplication) -> [CGRect] {
        let screen = app.frame
        var masks: [CGRect] = []
        let close = element("pairing.close", in: app)
        let title = element("pairing.title", in: app)
        if close.exists, title.exists {
            let top = close.frame.maxY + 2
            masks.append(CGRect(x: 0, y: top, width: screen.width, height: max(title.frame.minY - 4 - top, 0)))
        }
        let ring = element("pairing.countdown", in: app)
        if ring.exists {
            let top = max(ring.frame.minY - 4, 0)
            masks.append(CGRect(x: 0, y: top, width: screen.width, height: max(screen.maxY - top, 0)))
        }
        return masks
    }

    /// A returning user's remote with the Demo TV and the free-window banner, the number pad, and
    /// Settings.
    @MainActor
    private func verifyRemote(_ variant: SnapshotVariant) {
        let app = launch(variant, LaunchArgument.returningDemoUser)
        guard waitFor("demo.screen", in: app).exists else { return }
        waitFor("paywall.banner.timeLeft", in: app)
        // The Demo TV connects a moment after the remote appears; the status chip then settles.
        Thread.sleep(forTimeInterval: 1)
        verifySnapshot(named: "remote-\(variant.name)", of: app)

        // At AX3 the key is below the visible part of the remote; the tap scrolls it into view.
        if tap("remote.numberPadToggle", in: app), waitFor("remote.key.digit1", in: app).exists {
            if variant.usesLargeText {
                scrollRemoteToTop(in: app)
            }
            verifySnapshot(named: "numberpad-\(variant.name)", of: app)
        }

        // Settings is in the navigation bar, over the number pad too.
        guard tap("remote.settings", in: app) else { return }
        guard waitFor("settings.toolbar.done", in: app).exists else { return }
        // Subscribe shows once the plan is known, after a moment of "checking".
        waitFor("settings.plan.subscribe", in: app)
        verifySnapshot(named: "settings-\(variant.name)", of: app)
    }

    /// The remote of a saved TV that does not respond (#28). The session itself finds out: it tries
    /// for about ten seconds while the TV announces itself, then the panel says to restart the TV.
    @MainActor
    private func verifyUnresponsiveSavedTV(_ variant: SnapshotVariant) {
        let app = launch(variant, LaunchArgument.unresponsiveSavedTV)
        guard waitFor("remote.panel.action", in: app, timeout: 30).exists else { return }
        waitFor("paywall.banner.timeLeft", in: app)
        verifySnapshot(named: "remote-not-responding-\(variant.name)", of: app)
    }

    /// The hard paywall of an account whose free window ended.
    @MainActor
    private func verifyLockedPaywall(_ variant: SnapshotVariant) {
        let app = launch(variant, LaunchArgument.lockedUser)
        guard waitFor("paywall.screen.price", in: app).exists else { return }
        verifySnapshot(named: "paywall-\(variant.name)", of: app)
    }

    /// The update screen of a build older than the server's minimum version.
    @MainActor
    private func verifyUpdateScreen(_ variant: SnapshotVariant) {
        let tooOld = LaunchArgument.returningDemoUser + [LaunchArgument.stubMinimumVersionPrefix + "99.0"]
        let app = launch(variant, tooOld)
        guard waitFor("update.title", in: app).exists else { return }
        verifySnapshot(named: "update-\(variant.name)", of: app)
    }

    @MainActor
    private func launch(_ variant: SnapshotVariant, _ arguments: [String]) -> XCUIApplication {
        let app = XCUIApplication.telemote(language: variant.language, arguments: arguments + variant.launchArguments)
        app.launch()
        return app
    }

    /// Waits for the element and taps it (XCTest scrolls it into view); false, with a failure, when
    /// it never appears. Drags run only beside the keys (`scrollRemoteToTop`), never over them.
    @MainActor
    private func tap(_ identifier: String, in app: XCUIApplication) -> Bool {
        let target = waitFor(identifier, in: app)
        guard target.exists else { return false }
        target.tap()
        return true
    }

    /// Drags the remote back to its top along the screen's left edge, beside the keys, and checks
    /// that the drag only scrolled: the Demo TV got no command and the number pad is still open.
    ///
    /// The number pad that opened at AX3 had scrolled into view a fraction of a point higher or
    /// lower from run to run (run 49165052078), enough to fail the comparison; at the top every run
    /// shows the same picture. The shot need not show the pad where the user first sees it:
    /// `RemoteReachabilityUITests` opens the number pad at AX3 and checks that its 1 key, tapped
    /// there, reaches the Demo TV.
    @MainActor
    private func scrollRemoteToTop(in app: XCUIApplication) {
        let remote = app.scrollViews.containing(.any, identifier: "remote.key.digit1").firstMatch
        guard remote.exists else {
            XCTFail("The remote does not scroll at AX3")
            return
        }
        let lastCommand = waitFor("demo.lastCommand", in: app)
        let before = lastCommand.label
        let start = remote.coordinate(withNormalizedOffset: CGVector(dx: 0.08, dy: 0.15))
        let end = remote.coordinate(withNormalizedOffset: CGVector(dx: 0.08, dy: 0.75))
        start.press(forDuration: 0.1, thenDragTo: end)
        let changed = NSPredicate(format: "label != %@", before)
        let sent = XCTNSPredicateExpectation(predicate: changed, object: lastCommand)
        XCTAssertEqual(XCTWaiter().wait(for: [sent], timeout: 1), .timedOut, "The drag sent the Demo TV a command")
        XCTAssertTrue(element("remote.key.digit1", in: app).exists, "The drag closed the number pad")
    }
}

/// One look of the app: a language, light or dark, and a text size.
struct SnapshotVariant {
    let language: TestLanguage
    /// Dark mode in place of light.
    let isDark: Bool
    /// AX3 (accessibility extra large) in place of the default Large.
    let usesLargeText: Bool

    /// The four looks of `language`.
    static func all(in language: TestLanguage) -> [SnapshotVariant] {
        [false, true].flatMap { isDark in
            [false, true].map { SnapshotVariant(language: language, isDark: isDark, usesLargeText: $0) }
        }
    }

    /// Part of the reference names: "en-light-large", "ar-dark-ax3".
    var name: String {
        "\(language.rawValue)-\(look)-\(usesLargeText ? "ax3" : "large")"
    }

    /// The look and the text size, passed to the app at launch. The app sets the look itself:
    /// `XCUIDevice.appearance` does not switch the CI simulator.
    var launchArguments: [String] {
        let size = usesLargeText ? "UICTContentSizeCategoryAccessibilityXL" : "UICTContentSizeCategoryL"
        return ["-UIPreferredContentSizeCategoryName", size, LaunchArgument.appearancePrefix + look]
    }

    private var look: String {
        isDark ? "dark" : "light"
    }
}
