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
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        XCUIDevice.shared.appearance = .light
        app.launch()
        let light = showTheIcon(of: app, on: springboard)
        keepScreenshot(of: springboard, named: "home-icon-light")

        // The home screen keeps the icons it shows when the appearance changes: switch while the
        // app is in front, so the home screen draws them anew when it comes back.
        app.activate()
        XCUIDevice.shared.appearance = .dark
        showTheIcon(of: app, on: springboard)
        waitForTheScreen(toChangeFrom: light)
        keepScreenshot(of: springboard, named: "home-icon-dark")
        XCUIDevice.shared.appearance = .light
    }

    /// Brings the app to the front, goes home and shows the page with the Telemote icon. Returns
    /// the screen as it then looks.
    @MainActor
    @discardableResult
    private func showTheIcon(of app: XCUIApplication, on springboard: XCUIApplication) -> Data {
        app.activate()
        XCUIDevice.shared.press(.home)
        let icon = springboard.icons["Telemote"].firstMatch
        XCTAssertTrue(icon.waitForExistence(timeout: 10), "The home screen has no Telemote icon")

        // A new app lands on a later page: swipe across the pages until the icon shows.
        var pages = 0
        while !icon.isHittable, pages < 8 {
            springboard.swipeLeft()
            pages += 1
        }
        pause(seconds: 2)
        return XCUIScreen.main.screenshot().pngRepresentation
    }

    /// Waits up to 10 seconds for the screen to look different from `screen`, then gives the
    /// icons, which redraw one by one, time to finish.
    @MainActor
    private func waitForTheScreen(toChangeFrom screen: Data) {
        var checks = 0
        while XCUIScreen.main.screenshot().pngRepresentation == screen, checks < 20 {
            pause(seconds: 0.5)
            checks += 1
        }
        pause(seconds: 2)
    }

    /// Waits without a condition to wait for: a redraw the element tree does not show.
    @MainActor
    private func pause(seconds: TimeInterval) {
        _ = XCTWaiter.wait(for: [XCTestExpectation(description: "Redraw")], timeout: seconds)
    }
}
