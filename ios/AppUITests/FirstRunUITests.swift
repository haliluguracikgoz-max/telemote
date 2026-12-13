import XCTest

/// The first run on a fresh install (spec §8.1): the value screen and the sign-in email step with
/// its free window notice (ADR 0002) in every language, and the whole path through sign-in (stub
/// backend), the usage-sharing question (ADR 0004) and the local network explainer to the Demo
/// TV's remote. Screenshots `welcome-<language>`, `sign-in-<language>` and `first-run-demo` go to
/// the ios-screenshots artifact.
final class FirstRunUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testEnglish() {
        verifyFirstScreens(in: .english)
    }

    @MainActor
    func testFrench() {
        verifyFirstScreens(in: .french)
    }

    @MainActor
    func testSpanish() {
        verifyFirstScreens(in: .spanish)
    }

    @MainActor
    func testTurkish() {
        verifyFirstScreens(in: .turkish)
    }

    @MainActor
    func testArabic() {
        verifyFirstScreens(in: .arabic)
    }

    @MainActor
    func testAFreshInstallReachesTheDemoTV() {
        // As on a real first run, usage sharing is still unanswered.
        let app = XCUIApplication.telemote(arguments: LaunchArgument.freshInstall + [LaunchArgument.askUsageSharing])
        app.launch()
        waitFor("onboarding.welcome.continue", in: app).tap()

        let email = waitFor("auth.email.field", in: app)
        email.tap()
        // Return sends the code.
        email.typeText(StubAccount.email + "\n")
        // The digit boxes let taps through to the field; a complete code is checked at once.
        let code = waitFor("auth.code.field", in: app)
        code.tap()
        code.typeText(StubAccount.code)

        // Sharing on: the events of the rest of the way go to the stub backend.
        waitFor("onboarding.analytics.allow", in: app).tap()
        waitFor("onboarding.permission.continue", in: app).tap()
        waitFor("discovery.list.demo", in: app).tap()

        waitFor("demo.screen", in: app)
        XCTAssertTrue(element("remote.tvMenu", in: app).exists, "The remote has no TV menu")
        keepScreenshot(of: app, named: "first-run-demo")
    }

    @MainActor
    private func verifyFirstScreens(in language: TestLanguage) {
        let app = XCUIApplication.telemote(language: language, arguments: LaunchArgument.freshInstall)
        app.launch()
        waitFor("onboarding.welcome.title", in: app)
        XCTAssertTrue(element("onboarding.welcome.continue", in: app).exists, "No way on in \(language.rawValue)")
        keepScreenshot(of: app, named: "welcome-\(language.rawValue)")

        // Before an account exists, the email step discloses the free window and the price.
        element("onboarding.welcome.continue", in: app).tap()
        waitFor("auth.email.field", in: app)
        waitFor("paywall.notice", in: app)
        keepScreenshot(of: app, named: "sign-in-\(language.rawValue)")
    }
}
