import XCTest

/// The free-window banner never covers a control (#14). At the default text size, in portrait,
/// with the banner showing: every remote key ends above the banner without scrolling and is at
/// least 44 x 44 points, and the last control of the TV list (scrolled to its end) and the pairing
/// screen's actions end above the banner too.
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

    /// The Demo TV's remote at rest: every key, Stop in the lowest row included, can be tapped,
    /// ends above the banner and is at least 44 x 44 points (the smallest touch target).
    @MainActor
    func testTheRemoteEndsAboveTheBanner() {
        let app = launchDuringTheFreeWindow()
        waitFor("demo.screen", in: app)
        let banner = waitFor("paywall.banner", in: app)
        waitFor("remote.key.stop", in: app)
        let keys = app.descendants(matching: .any)
            .matching(NSPredicate(format: "identifier BEGINSWITH %@", "remote.key."))
            .allElementsBoundByIndex
            .map { $0.identifier }
        XCTAssertTrue(keys.contains("remote.key.stop"), "The remote has no Stop key")
        for identifier in Set(keys).sorted() + ["remote.power", "remote.source", "remote.numberPadToggle"] {
            let key = element(identifier, in: app)
            verify(key, isAbove: banner)
            // Frames can come back a hair under a whole point.
            XCTAssertGreaterThanOrEqual(key.frame.width, 43.5, "\(identifier) is narrower than 44 pt")
            XCTAssertGreaterThanOrEqual(key.frame.height, 43.5, "\(identifier) is shorter than 44 pt")
        }
    }

    /// Adding a TV: the TV list's last control, then the pairing actions once the TV did not answer.
    @MainActor
    func testAddingAndPairingATVEndAboveTheBanner() {
        let app = launchDuringTheFreeWindow()
        waitFor("demo.screen", in: app)
        waitFor("remote.tvMenu", in: app).tap()
        tapAddATV(in: app)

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

    /// Taps the TV menu's Add a TV row: by its identifier or its English title where UI tests get
    /// them. The menu lists the saved TVs, then Add a TV. On the iOS 27.2 simulator the row shows
    /// its title but gives UI tests neither (run 49154760755), so then the tap goes to the middle
    /// of the menu's last row.
    @MainActor
    private func tapAddATV(in app: XCUIApplication) {
        let rows = app.collectionViews.firstMatch.cells
        XCTAssertTrue(rows.firstMatch.waitForExistence(timeout: 5), "The TV menu did not open")
        let named = ["remote.tvMenu.add", "Add a TV"].map { element($0, in: app) }
        if let item = named.first(where: { $0.exists }) {
            item.tap()
            return
        }
        let lastRow = rows.element(boundBy: max(rows.count - 1, 0))
        lastRow.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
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
