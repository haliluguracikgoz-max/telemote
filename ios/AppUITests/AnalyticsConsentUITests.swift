import XCTest

/// "Share usage and diagnostics" (ADR 0004, #25). The first run asks right after sign-in, in every
/// storefront and every language, with two equal answers, and a decline shows in Settings.
/// Screenshots `analytics-<language>` go to the ios-screenshots artifact.
final class AnalyticsConsentUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testEnglish() {
        verifyTheConsentStep(in: .english)
    }

    @MainActor
    func testFrench() {
        verifyTheConsentStep(in: .french)
    }

    @MainActor
    func testSpanish() {
        verifyTheConsentStep(in: .spanish)
    }

    @MainActor
    func testTurkish() {
        verifyTheConsentStep(in: .turkish)
    }

    @MainActor
    func testArabic() {
        verifyTheConsentStep(in: .arabic)
    }

    @MainActor
    func testADeclineShowsOffInSettings() {
        let app = XCUIApplication.telemote(arguments: LaunchArgument.firstRunAskingUsageSharing)
        app.launch()
        waitFor("onboarding.analytics.decline", in: app).tap()
        waitFor("onboarding.permission.continue", in: app).tap()
        waitFor("discovery.list.demo", in: app).tap()
        waitFor("remote.settings", in: app).tap()
        waitFor("settings.toolbar.done", in: app)

        let sharing = scrollTo("settings.privacy.usageSharing", in: app)
        XCTAssertEqual(sharing.value as? String, "0", "Usage sharing is on after the user declined")
    }

    /// The step comes right after sign-in with both answers on screen; Share goes on to the local
    /// network explainer.
    @MainActor
    private func verifyTheConsentStep(in language: TestLanguage) {
        let app = XCUIApplication.telemote(language: language, arguments: LaunchArgument.firstRunAskingUsageSharing)
        app.launch()
        waitFor("onboarding.analytics.title", in: app)
        let share = element("onboarding.analytics.allow", in: app)
        let decline = element("onboarding.analytics.decline", in: app)
        XCTAssertTrue(share.isHittable, "Share is not on screen in \(language.rawValue)")
        XCTAssertTrue(decline.isHittable, "Don't Share is not on screen in \(language.rawValue)")
        keepScreenshot(of: app, named: "analytics-\(language.rawValue)")

        share.tap()
        waitFor("onboarding.permission.continue", in: app)
    }
}
