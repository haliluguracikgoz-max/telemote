import XCTest

/// ADR 0002's free window: a signed-in account inside its window uses the remote with a banner that
/// shows the time left. Subscribe opens the closable paywall with the offer's name, price and
/// renewal terms; closing it brings the remote back with the banner. Screenshots
/// `paywall-banner-<language>` go to the ios-screenshots artifact.
final class FreeWindowBannerUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testEnglish() {
        verifyBanner(in: .english)
    }

    @MainActor
    func testFrench() {
        verifyBanner(in: .french)
    }

    @MainActor
    func testSpanish() {
        verifyBanner(in: .spanish)
    }

    @MainActor
    func testTurkish() {
        verifyBanner(in: .turkish)
    }

    @MainActor
    func testArabic() {
        verifyBanner(in: .arabic)
    }

    @MainActor
    private func verifyBanner(in language: TestLanguage) {
        let name = language.rawValue
        // The stub's account signed in for the first time at launch: its window has just begun.
        let app = XCUIApplication.telemote(language: language, arguments: LaunchArgument.returningDemoUser)
        app.launch()
        waitFor("demo.screen", in: app)
        waitFor("paywall.banner.timeLeft", in: app)
        keepScreenshot(of: app, named: "paywall-banner-\(name)")

        waitFor("paywall.banner.subscribe", in: app).tap()
        waitFor("paywall.screen.close", in: app)
        // The stub store answers with its fixed offer a moment after the paywall appears.
        waitFor("paywall.screen.price", in: app)
        for identifier in ["paywall.screen.offerName", "paywall.screen.renewalTerms"] {
            XCTAssertTrue(element(identifier, in: app).exists, "\(identifier) is missing in \(name)")
        }

        element("paywall.screen.close", in: app).tap()
        XCTAssertTrue(waitUntilGone("paywall.screen.close", in: app), "The paywall did not close in \(name)")
        XCTAssertTrue(waitFor("paywall.banner.timeLeft", in: app).isHittable, "The banner is gone in \(name)")
        XCTAssertTrue(element("demo.screen", in: app).exists, "The remote is gone in \(name)")
    }

    /// Waits until the element with `identifier` no longer exists; false on timeout.
    @MainActor
    private func waitUntilGone(_ identifier: String, in app: XCUIApplication, timeout: TimeInterval = 10) -> Bool {
        let gone = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "exists == false"),
            object: element(identifier, in: app)
        )
        return XCTWaiter().wait(for: [gone], timeout: timeout) == .completed
    }
}
