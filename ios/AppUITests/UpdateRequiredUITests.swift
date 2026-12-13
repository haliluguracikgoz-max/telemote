import XCTest

/// A build older than the server's minimum version: after the first configuration check, the update
/// screen replaces the remote, in every language, with the button to the App Store page.
/// Screenshots `update-<language>` go to the ios-screenshots artifact.
final class UpdateRequiredUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testEnglish() {
        verifyUpdateScreen(in: .english)
    }

    @MainActor
    func testFrench() {
        verifyUpdateScreen(in: .french)
    }

    @MainActor
    func testSpanish() {
        verifyUpdateScreen(in: .spanish)
    }

    @MainActor
    func testTurkish() {
        verifyUpdateScreen(in: .turkish)
    }

    @MainActor
    func testArabic() {
        verifyUpdateScreen(in: .arabic)
    }

    @MainActor
    private func verifyUpdateScreen(in language: TestLanguage) {
        let arguments = LaunchArgument.returningDemoUser + [LaunchArgument.stubMinimumVersionPrefix + "99.0"]
        let app = XCUIApplication.telemote(language: language, arguments: arguments)
        app.launch()
        waitFor("update.title", in: app)
        XCTAssertTrue(element("update.open", in: app).exists, "No Update button in \(language.rawValue)")
        XCTAssertFalse(element("demo.screen", in: app).exists, "The remote shows behind the update screen")
        XCTAssertFalse(element("remote.settings", in: app).exists, "Settings are reachable past the update screen")
        keepScreenshot(of: app, named: "update-\(language.rawValue)")
    }
}
