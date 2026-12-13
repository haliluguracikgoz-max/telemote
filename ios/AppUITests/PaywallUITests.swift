import XCTest

/// ADR 0002 "done when": an account whose free window ended sees only the hard paywall, in every
/// language, with no network and no StoreKit (the stub backend ends the window; purchases use a
/// fixed offer). Screenshots `paywall-<language>` go to the ios-screenshots artifact.
final class PaywallUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testEnglish() {
        verifyLockedPaywall(in: .english)
    }

    @MainActor
    func testFrench() {
        verifyLockedPaywall(in: .french)
    }

    @MainActor
    func testSpanish() {
        verifyLockedPaywall(in: .spanish)
    }

    @MainActor
    func testTurkish() {
        verifyLockedPaywall(in: .turkish)
    }

    @MainActor
    func testArabic() {
        verifyLockedPaywall(in: .arabic)
    }

    @MainActor
    private func verifyLockedPaywall(in language: TestLanguage) {
        let app = XCUIApplication.telemote(language: language, arguments: LaunchArgument.lockedUser)
        app.launch()
        waitFor("paywall.screen", in: app)
        // The stub store answers with its fixed offer a moment after the paywall appears.
        waitFor("paywall.screen.price", in: app)

        let reachable = [
            "paywall.screen.price",
            "paywall.screen.subscribe",
            "paywall.screen.restore",
            "paywall.screen.terms",
            "paywall.screen.privacy",
            "paywall.screen.support",
            "paywall.screen.signOut",
            "paywall.screen.deleteAccount",
        ]
        for identifier in reachable {
            XCTAssertTrue(element(identifier, in: app).exists, "\(identifier) is missing in \(language.rawValue)")
        }
        XCTAssertFalse(element("paywall.screen.close", in: app).exists, "The hard paywall must not close")
        XCTAssertFalse(element("remote.status", in: app).exists, "The remote must stay behind the paywall")
        keepScreenshot(of: app, named: "paywall-\(language.rawValue)")
    }
}
