import XCTest

/// Apple Ads measurement (#23). In a consent region (the stub storefront `FRA`) the first run asks
/// right after sign-in, in every language, and a decline shows in Settings. Elsewhere (the stub's
/// default, `USA`) the Settings switch starts on, and About offers the App Store review page.
/// Screenshots `measurement-<language>` and `settings-measurement` (the switch and the rate row) go
/// to the ios-screenshots artifact.
final class MeasurementUITests: XCTestCase {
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
        let app = XCUIApplication.telemote(arguments: LaunchArgument.firstRunInConsentRegion)
        app.launch()
        waitFor("onboarding.measurement.decline", in: app).tap()
        waitFor("onboarding.permission.continue", in: app).tap()
        waitFor("discovery.list.demo", in: app).tap()
        waitFor("remote.settings", in: app).tap()
        waitFor("settings.toolbar.done", in: app)

        let measurement = scrollTo("settings.privacy.appleAds", in: app)
        XCTAssertEqual(measurement.value as? String, "0", "Measurement is on after the user declined")
    }

    @MainActor
    func testSettingsOutsideTheConsentRegions() {
        let app = XCUIApplication.telemote(arguments: LaunchArgument.returningDemoUser)
        app.launch()
        waitFor("remote.settings", in: app).tap()
        waitFor("settings.toolbar.done", in: app)

        let measurement = scrollTo("settings.privacy.appleAds", in: app)
        XCTAssertEqual(measurement.value as? String, "1", "Measurement is off without a decline")
        // The build has an App Store id, so About links to the review page.
        XCTAssertTrue(scrollTo("settings.about.rate", in: app).exists, "Settings has no rate row")
        // One swipe shows both rows, so one screenshot covers them.
        keepScreenshot(of: app, named: "settings-measurement")
    }

    /// The consent step comes right after sign-in with both choices on screen; Allow goes on to the
    /// local network explainer.
    @MainActor
    private func verifyTheConsentStep(in language: TestLanguage) {
        let app = XCUIApplication.telemote(language: language, arguments: LaunchArgument.firstRunInConsentRegion)
        app.launch()
        waitFor("onboarding.measurement.title", in: app)
        let allow = element("onboarding.measurement.allow", in: app)
        let decline = element("onboarding.measurement.decline", in: app)
        XCTAssertTrue(allow.isHittable, "Allow is not on screen in \(language.rawValue)")
        XCTAssertTrue(decline.isHittable, "Don't Allow is not on screen in \(language.rawValue)")
        keepScreenshot(of: app, named: "measurement-\(language.rawValue)")

        allow.tap()
        waitFor("onboarding.permission.continue", in: app)
    }
}
