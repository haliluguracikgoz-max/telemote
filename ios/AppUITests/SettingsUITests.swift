import XCTest

/// Settings opened from the remote: the open-source licenses (Settings, About) load from the app
/// bundle. Screenshot `licenses` goes to the ios-screenshots artifact.
final class SettingsUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testTheLicensesOpenFromSettings() {
        let app = XCUIApplication.telemote(arguments: LaunchArgument.returningDemoUser)
        app.launch()
        waitFor("remote.settings", in: app).tap()
        waitFor("settings.toolbar.done", in: app)

        // About is the last section of the list: scroll until its licenses row can be tapped.
        let licenses = element("settings.about.licenses", in: app)
        var swipes = 0
        while !(licenses.exists && licenses.isHittable), swipes < 6 {
            app.swipeUp()
            swipes += 1
        }
        licenses.tap()

        waitFor("settings.licenses.content", in: app)
        // One heading per notice section, once the file is read.
        waitFor("settings.licenses.section", in: app)
        XCTAssertFalse(element("settings.licenses.error", in: app).exists, "The licenses did not load")
        keepScreenshot(of: app, named: "licenses")
    }
}
