import XCTest

/// ADR 0002 "done when": an account whose free window ended sees only the hard paywall, in every
/// language, with no network and no StoreKit (the stub backend ends the window; purchases use a
/// fixed offer). The offer shows the subscription's App Store name, and the renewal terms and the
/// Terms and Privacy links need no scrolling. Screenshots `paywall-<language>` go to the
/// ios-screenshots artifact.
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
            "paywall.screen.offerName",
            "paywall.screen.price",
            "paywall.screen.subscribe",
            "paywall.screen.renewalTerms",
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
        verifyLegalLinksArePinned(in: app, language: language)
        XCTAssertFalse(element("paywall.screen.close", in: app).exists, "The hard paywall must not close")
        XCTAssertFalse(element("remote.status", in: app).exists, "The remote must stay behind the paywall")
        keepScreenshot(of: app, named: "paywall-\(language.rawValue)")
    }

    /// App Review guideline 3.1.2: the renewal terms, Terms of Use and the Privacy Policy sit in the
    /// pinned purchase bar under Subscribe, readable and tappable without scrolling. Terms reads
    /// first: on the leading side when the links share a row (the right in Arabic), on top when
    /// larger text stacks them.
    @MainActor
    private func verifyLegalLinksArePinned(in app: XCUIApplication, language: TestLanguage) {
        let name = language.rawValue
        let terms = element("paywall.screen.terms", in: app)
        let privacy = element("paywall.screen.privacy", in: app)
        XCTAssertTrue(terms.isHittable, "Terms needs scrolling in \(name)")
        XCTAssertTrue(privacy.isHittable, "Privacy needs scrolling in \(name)")
        let renewalTerms = element("paywall.screen.renewalTerms", in: app)
        XCTAssertTrue(renewalTerms.isHittable, "The renewal terms need scrolling in \(name)")

        let shareARow = abs(terms.frame.midY - privacy.frame.midY) < 1
        if !shareARow {
            XCTAssertLessThan(terms.frame.minY, privacy.frame.minY, "Terms is not above Privacy in \(name)")
        } else if language.isRightToLeft {
            XCTAssertGreaterThan(terms.frame.minX, privacy.frame.minX, "Terms is not on the right in \(name)")
        } else {
            XCTAssertLessThan(terms.frame.minX, privacy.frame.minX, "Terms is not on the left in \(name)")
        }
    }
}
