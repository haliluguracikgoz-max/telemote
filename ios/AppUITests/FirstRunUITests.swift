import XCTest

/// The first run on a fresh install (spec §8.1): the value screen in every language, and the whole
/// path from it through sign-in (stub backend) and the local network explainer to the Demo TV's
/// remote. Screenshots `welcome-<language>` and `first-run-demo` go to the ios-screenshots artifact.
final class FirstRunUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testEnglish() {
        verifyWelcome(in: .english)
    }

    @MainActor
    func testFrench() {
        verifyWelcome(in: .french)
    }

    @MainActor
    func testSpanish() {
        verifyWelcome(in: .spanish)
    }

    @MainActor
    func testTurkish() {
        verifyWelcome(in: .turkish)
    }

    @MainActor
    func testArabic() {
        verifyWelcome(in: .arabic)
    }

    @MainActor
    func testAFreshInstallReachesTheDemoTV() {
        let app = XCUIApplication.telemote(arguments: LaunchArgument.freshInstall)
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

        waitFor("onboarding.permission.continue", in: app).tap()
        waitFor("discovery.list.demo", in: app).tap()

        waitFor("demo.screen", in: app)
        XCTAssertTrue(element("remote.tvMenu", in: app).exists, "The remote has no TV menu")
        keepScreenshot(of: app, named: "first-run-demo")
    }

    @MainActor
    private func verifyWelcome(in language: TestLanguage) {
        let app = XCUIApplication.telemote(language: language, arguments: LaunchArgument.freshInstall)
        app.launch()
        waitFor("onboarding.welcome.title", in: app)
        XCTAssertTrue(element("onboarding.welcome.continue", in: app).exists, "No way on in \(language.rawValue)")
        keepScreenshot(of: app, named: "welcome-\(language.rawValue)")
    }
}
