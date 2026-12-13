import XCTest

/// RTL QA in Arabic (CLAUDE.md, Localization): the app mirrors, but the controls with a physical
/// or temporal direction stay left to right: the D-pad, the media transport, the number pad and
/// the Demo TV's playback bar. Screenshots `numberpad-ar` and `playback-ar` go to the
/// ios-screenshots artifact next to `remote-ar`.
final class RightToLeftUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testTheRemoteKeepsItsPhysicalDirectionsInArabic() {
        let app = XCUIApplication.telemote(language: .arabic, arguments: LaunchArgument.returningDemoUser)
        app.launch()
        waitFor("demo.screen", in: app)

        // The screen mirrors: Settings sits at the leading edge, which is the left in Arabic.
        let settings = waitFor("remote.settings", in: app)
        XCTAssertLessThan(settings.frame.midX, app.frame.midX, "The toolbar is not mirrored")

        // The D-pad and the media transport keep left on the left.
        assertLeftToRight("remote.key.left", "remote.key.right", in: app)
        assertLeftToRight("remote.key.rewind", "remote.key.fastForward", in: app)

        // The number pad reads 1 2 3 from left to right.
        waitFor("remote.numberPadToggle", in: app).tap()
        waitFor("remote.key.digit1", in: app)
        assertLeftToRight("remote.key.digit1", "remote.key.digit2", in: app)
        assertLeftToRight("remote.key.digit2", "remote.key.digit3", in: app)
        keepScreenshot(of: app, named: "numberpad-ar")
        element("remote.numberPadToggle", in: app).tap()

        // A movie on the Demo TV, paused, shows its playback bar.
        press("remote.key.right", expecting: "key.right", in: app)
        press("remote.key.select", expecting: "key.select", in: app)
        XCTAssertTrue(label(of: "demo.foregroundApp", in: app, becomes: "movies", timeout: 5), "Movies did not open")
        press("remote.key.playPause", expecting: "key.playPause", in: app)
        keepScreenshot(of: app, named: "playback-ar")
    }

    /// The element `left` is entirely to the left of `right` on screen.
    @MainActor
    private func assertLeftToRight(_ left: String, _ right: String, in app: XCUIApplication, line: UInt = #line) {
        let leftFrame = waitFor(left, in: app, line: line).frame
        let rightFrame = waitFor(right, in: app, line: line).frame
        XCTAssertLessThanOrEqual(leftFrame.maxX, rightFrame.minX, "\(left) is not left of \(right)", line: line)
    }

    /// Presses a key until the Demo TV reports it (the first press can come before the session
    /// connected; a failed press only shows a toast).
    @MainActor
    private func press(_ identifier: String, expecting command: String, in app: XCUIApplication, line: UInt = #line) {
        let key = waitFor(identifier, in: app, line: line)
        var attempts = 0
        repeat {
            key.tap()
            attempts += 1
        } while !label(of: "demo.lastCommand", in: app, becomes: command, timeout: 5) && attempts < 3
        XCTAssertEqual(element("demo.lastCommand", in: app).label, command, line: line)
    }
}
