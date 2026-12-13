import XCTest

/// A returning user whose last TV is the Demo TV lands on its remote at once, in every language,
/// the remote drives the virtual TV through the session, and all of it can be reached at the
/// largest text sizes. Screenshots `remote-<language>` go to the ios-screenshots artifact.
final class ReturningUserUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testEnglish() {
        verifyRemote(in: .english)
    }

    @MainActor
    func testFrench() {
        verifyRemote(in: .french)
    }

    @MainActor
    func testSpanish() {
        verifyRemote(in: .spanish)
    }

    @MainActor
    func testTurkish() {
        verifyRemote(in: .turkish)
    }

    @MainActor
    func testArabic() {
        verifyRemote(in: .arabic)
    }

    @MainActor
    func testTheRemoteDrivesTheDemoTV() {
        let app = XCUIApplication.telemote(arguments: LaunchArgument.returningDemoUser)
        app.launch()
        waitFor("demo.screen", in: app)
        let volumeBefore = waitFor("demo.volume", in: app).label
        let volumeUp = waitFor("remote.key.volumeUp", in: app)

        // The first press can come before the session connected; a failed press only shows a toast.
        var attempts = 0
        repeat {
            volumeUp.tap()
            attempts += 1
        } while !label(of: "demo.lastCommand", in: app, becomes: "key.volumeUp", timeout: 5) && attempts < 3

        XCTAssertEqual(element("demo.lastCommand", in: app).label, "key.volumeUp")
        XCTAssertNotEqual(element("demo.volume", in: app).label, volumeBefore, "The volume did not change")
    }

    /// At the largest text sizes the remote scrolls, and all of it stays above the free-window
    /// banner: a tap scrolls the lowest row into view and reaches it, and the number pad opens and
    /// works.
    @MainActor
    func testTheWholeRemoteIsReachableAtAccessibilitySizes() {
        let arguments = LaunchArgument.returningDemoUser + LaunchArgument.accessibilityTextSize
        let app = XCUIApplication.telemote(arguments: arguments)
        app.launch()
        waitFor("demo.screen", in: app)
        waitFor("paywall.banner", in: app)

        // Stop is in the lowest row. The first press can come before the session connected.
        XCTAssertTrue(press("stop", in: app, attempts: 3), "Stop, in the lowest row, is out of reach")
        waitFor("remote.numberPadToggle", in: app).tap()
        XCTAssertTrue(press("digit1", in: app), "The number pad is out of reach")
    }

    /// Taps `remote.key.<key>` until the Demo TV reports the key (a press before the session
    /// connected only shows a toast). False if it never does, or if a tap opened the paywall.
    @MainActor
    private func press(_ key: String, in app: XCUIApplication, attempts: Int = 1) -> Bool {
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

    @MainActor
    private func verifyRemote(in language: TestLanguage) {
        let app = XCUIApplication.telemote(language: language, arguments: LaunchArgument.returningDemoUser)
        app.launch()
        waitFor("demo.screen", in: app)
        XCTAssertTrue(element("remote.tvMenu", in: app).exists, "The remote has no TV menu in \(language.rawValue)")
        XCTAssertTrue(element("remote.settings", in: app).exists, "Settings are not reachable in \(language.rawValue)")
        XCTAssertFalse(element("onboarding.welcome.title", in: app).exists, "A returning user saw onboarding")
        keepScreenshot(of: app, named: "remote-\(language.rawValue)")
    }
}
