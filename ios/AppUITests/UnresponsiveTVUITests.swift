import XCTest

/// A TV that is on the network but does not respond (#28), at the largest text size (AX5). The TV list
/// and the remote of a saved TV both say how to restart it, in texts much longer than the screen at that
/// size: every button can be scrolled to, ends above the free-window banner and can be tapped, and the
/// help button opens the help center. French has the longest texts, and Arabic is mirrored and written
/// in another alphabet.
///
/// Every part of both screens is kept as `not-responding-list-<language>-<n>` and
/// `not-responding-remote-<language>-<n>` in the ios-screenshots artifact, where a cut text would show.
/// `SnapshotUITests` compares the two looks in every language, at the default text size and at AX3.
final class UnresponsiveTVUITests: XCTestCase {
    /// More parts than the longest of these screens has: about ten in French.
    private static let maximumShots = 20
    /// How many parts of the screen this test has kept.
    private var shots = 0

    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testTheTVListInFrench() {
        verifyTVList(in: .french)
    }

    @MainActor
    func testTheTVListInArabic() {
        verifyTVList(in: .arabic)
    }

    @MainActor
    func testTheRemoteInFrench() {
        verifyRemote(in: .french)
    }

    @MainActor
    func testTheRemoteInArabic() {
        verifyRemote(in: .arabic)
    }

    /// The steps, then the links below them and the Demo TV card, which ends the list.
    @MainActor
    private func verifyTVList(in language: TestLanguage) {
        let app = launch(LaunchArgument.unresponsiveTVInList, in: language)
        // The search gives up after 15 seconds. From then on the list does not change by itself.
        waitFor("discovery.list.searchAgain", in: app, timeout: 30)
        let name = "not-responding-list-\(language.rawValue)"
        keepShot(of: app, name: name)
        reach("discovery.list.manualIP", in: app, name: name)
        reach("discovery.list.help", in: app, name: name).tap()
        waitFor("troubleshooting.done", in: app).tap()
        XCTAssertTrue(waitUntilGone("troubleshooting.done", in: app), "The help center did not close")
        reach("discovery.list.searchAgain", in: app, name: name)
        reach("discovery.list.demo", in: app, name: name)
    }

    /// The panel's text with Try Again and Get Help, once the session has tried to connect for about ten
    /// seconds.
    @MainActor
    private func verifyRemote(in language: TestLanguage) {
        let app = launch(LaunchArgument.unresponsiveSavedTV, in: language)
        waitFor("remote.panel.action", in: app, timeout: 30)
        let name = "not-responding-remote-\(language.rawValue)"
        keepShot(of: app, name: name)
        reach("remote.panel.action", in: app, name: name)
        reach("remote.panel.help", in: app, name: name).tap()
        waitFor("troubleshooting.done", in: app)
    }

    @MainActor
    private func launch(_ arguments: [String], in language: TestLanguage) -> XCUIApplication {
        XCUIDevice.shared.orientation = .portrait
        let app = XCUIApplication.telemote(language: language, arguments: arguments + LaunchArgument.largestTextSize)
        app.launch()
        waitFor("paywall.banner", in: app)
        return app
    }

    /// Scrolls down, as a user does, until the whole button shows above the banner and can be tapped, and
    /// returns it. Keeps every part of the screen on the way.
    @MainActor
    @discardableResult
    private func reach(
        _ identifier: String,
        in app: XCUIApplication,
        name: String,
        line: UInt = #line
    ) -> XCUIElement {
        let button = waitFor(identifier, in: app, line: line)
        while !isReachable(button, in: app), shots < Self.maximumShots {
            scrollDown(in: app)
            keepShot(of: app, name: name)
        }
        XCTAssertTrue(isReachable(button, in: app), "\(identifier) cannot be reached", line: line)
        return button
    }

    @MainActor
    private func isReachable(_ button: XCUIElement, in app: XCUIApplication) -> Bool {
        button.isHittable && button.frame.maxY <= element("paywall.banner", in: app).frame.minY + 0.5
    }

    /// Drags the content up by about half of what shows above the banner. The finger rests before it
    /// lifts, so the content does not slide on past a part that no screenshot shows.
    @MainActor
    private func scrollDown(in app: XCUIApplication) {
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.6))
        let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.2))
        start.press(forDuration: 0.05, thenDragTo: end, withVelocity: .default, thenHoldForDuration: 0.2)
    }

    @MainActor
    private func keepShot(of app: XCUIApplication, name: String) {
        shots += 1
        keepScreenshot(of: app, named: "\(name)-\(shots)")
    }
}
