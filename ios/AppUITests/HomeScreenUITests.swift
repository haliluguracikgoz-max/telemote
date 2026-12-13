import XCTest

/// The app icon on the simulator's home screen in light and dark appearance, for the design
/// review of the icon. Screenshots `home-icon-light` and `home-icon-dark` go to the
/// ios-screenshots artifact. The test fails only when the home screen has no Telemote icon.
final class HomeScreenUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testTheIconOnTheHomeScreen() {
        // Launched once, so the app is installed and has its icon on the home screen.
        let app = XCUIApplication.telemote(arguments: LaunchArgument.freshInstall)
        app.launch()
        XCUIDevice.shared.press(.home)

        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let icon = springboard.icons["Telemote"].firstMatch
        XCTAssertTrue(icon.waitForExistence(timeout: 10), "The home screen has no Telemote icon")

        // A new app lands on a later page: swipe across the pages until the icon shows.
        var pages = 0
        while !icon.isHittable, pages < 8 {
            springboard.swipeLeft()
            pages += 1
        }

        let looks: [(appearance: XCUIDevice.Appearance, screenshot: String)] = [
            (.light, "home-icon-light"),
            (.dark, "home-icon-dark"),
        ]
        for look in looks {
            XCUIDevice.shared.appearance = look.appearance
            // The home screen redraws its icons in the new appearance.
            pause(seconds: 2)
            keepScreenshot(of: springboard, named: look.screenshot)
        }
        XCUIDevice.shared.appearance = .light
    }

    /// Waits without a condition to wait for: a redraw the element tree does not show.
    @MainActor
    private func pause(seconds: TimeInterval) {
        _ = XCTWaiter.wait(for: [XCTestExpectation(description: "Redraw")], timeout: seconds)
    }
}
