import XCTest

/// The app icon on the simulator's home screen, for the design review of the icon (#20). The test
/// keeps `home-icon-light` in the ios-screenshots artifact; ios.yml takes `home-icon-dark` with
/// `simctl` after the tests, because `XCUIDevice.appearance` never reaches the home screen. The test
/// fails only when the home screen has no Telemote icon.
final class HomeScreenUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testTheIconOnTheHomeScreen() {
        // Launched once, so the app is installed and has its icon on the home screen.
        let app = XCUIApplication.telemote(arguments: LaunchArgument.freshInstall)
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        app.launch()
        XCUIDevice.shared.press(.home)
        let icon = springboard.icons["Telemote"].firstMatch
        XCTAssertTrue(icon.waitForExistence(timeout: 10), "The home screen has no Telemote icon")

        // A new app lands on a later page: swipe across the pages until the icon shows.
        var pages = 0
        while !icon.isHittable, pages < 8 {
            springboard.swipeLeft()
            pages += 1
        }
        // The icons draw one by one, which the element tree does not show.
        _ = XCTWaiter.wait(for: [XCTestExpectation(description: "Redraw")], timeout: 2)
        keepScreenshot(of: springboard, named: "home-icon-light")
    }
}
