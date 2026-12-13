import XCTest

/// The free-window banner never covers a control (#14). At the default text size, in portrait,
/// with the banner showing: the remote's transport rows (its lowest) and the number pad key end
/// above the banner without scrolling, and so do the last control of the TV list (scrolled to its
/// end) and the pairing screen's actions.
///
/// Build 5 laid the remote out under the banner: on larger iPhones the banner covered the
/// transport row. On the CI's iPhone 18 Pro the remote happened to end above it, so here the
/// remote's check guards against the remote growing under the banner; the pairing actions sat
/// under it on every iPhone.
final class BannerClearanceUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    /// The Demo TV's remote: both transport rows and the number pad key.
    @MainActor
    func testTheRemoteEndsAboveTheBanner() {
        let app = launchDuringTheFreeWindow()
        waitFor("demo.screen", in: app)
        let banner = waitFor("paywall.banner", in: app)
        let transport = ["rewind", "playPause", "fastForward", "skipBackward", "stop", "skipForward"]
        for identifier in transport.map({ "remote.key.\($0)" }) + ["remote.numberPadToggle"] {
            verify(waitFor(identifier, in: app), isAbove: banner)
        }
    }

    /// Adding a TV: the TV list's last control, then the pairing actions once the TV did not answer.
    @MainActor
    func testAddingAndPairingATVEndAboveTheBanner() {
        let app = launchDuringTheFreeWindow()
        waitFor("demo.screen", in: app)
        waitFor("remote.tvMenu", in: app).tap()
        addTVItem(in: app).tap()

        waitFor("discovery.list.tv", in: app)
        let banner = waitFor("paywall.banner", in: app)
        // The list's last control: the Demo TV card where it is offered, else Need Help.
        let demo = element("discovery.list.demo", in: app)
        let last = demo.waitForExistence(timeout: 2) ? demo : waitFor("discovery.list.help", in: app)
        scrollToEnd(watching: last, in: app)
        verify(last, isAbove: banner)

        // The stub TV never answers: the failure's actions are pinned at the bottom.
        waitFor("discovery.list.tv", in: app).tap()
        let troubleshoot = waitFor("pairing.action.troubleshoot", in: app, timeout: 20)
        waitFor("paywall.banner", in: app)
        verify(waitFor("pairing.action.tryAgain", in: app), isAbove: banner)
        verify(troubleshoot, isAbove: banner)
    }

    @MainActor
    private func launchDuringTheFreeWindow() -> XCUIApplication {
        XCUIDevice.shared.orientation = .portrait
        let arguments = LaunchArgument.returningDemoUser + [LaunchArgument.stubTV] + LaunchArgument.defaultTextSize
        let app = XCUIApplication.telemote(arguments: arguments)
        app.launch()
        return app
    }

    /// `control` can be tapped and ends above the banner's top.
    @MainActor
    private func verify(
        _ control: XCUIElement,
        isAbove banner: XCUIElement,
        file: StaticString = #filePath,
        line: UInt = #line
    ) {
        XCTAssertTrue(control.isHittable, "\(control.identifier) cannot be tapped", file: file, line: line)
        let overlap = control.frame.maxY - banner.frame.minY
        XCTAssertLessThanOrEqual(
            overlap,
            0.5,
            "\(control.identifier) ends \(overlap) pt under the banner's top",
            file: file,
            line: line
        )
    }

    /// The TV menu's Add a TV item: by its identifier, or by its English title where the menu does
    /// not pass the identifier on.
    @MainActor
    private func addTVItem(in app: XCUIApplication) -> XCUIElement {
        let item = element("remote.tvMenu.add", in: app)
        return item.waitForExistence(timeout: 5) ? item : waitFor("Add a TV", in: app)
    }

    /// Swipes the list up until `marker` stops moving (at most four swipes): the list's end shows.
    @MainActor
    private func scrollToEnd(watching marker: XCUIElement, in app: XCUIApplication) {
        var position = marker.frame.minY
        for _ in 0..<4 {
            app.swipeUp()
            let moved = marker.frame.minY
            guard abs(moved - position) >= 1 else { return }
            position = moved
        }
    }
}
