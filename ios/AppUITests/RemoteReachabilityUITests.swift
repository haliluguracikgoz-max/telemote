import XCTest

/// Every key of the Demo TV remote can be reached while the free-window banner shows (#14). Taps on
/// the lowest row's keys and on the number pad key reach the Demo TV, end above the banner and
/// never open the paywall. Where the remote scrolls (an iPhone SE at the default text size, every
/// iPhone at AX3), the tap scrolls the key into view first; where it fits, nothing scrolls.
///
/// CI runs it with every UI test on the iPhone 18 Pro, and again on an iPhone SE where the runtime
/// has one (`-only-testing:TelemoteUITests/RemoteReachabilityUITests`).
final class RemoteReachabilityUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testTheLowestKeysAreReachableAtTheDefaultSize() {
        verifyLowestKeys(textSize: LaunchArgument.defaultTextSize)
    }

    @MainActor
    func testTheLowestKeysAreReachableAtAccessibilitySizes() {
        verifyLowestKeys(textSize: LaunchArgument.accessibilityTextSize)
    }

    /// Presses the lowest row's keys (skip back, Stop, skip forward), then opens the number pad and
    /// presses 1.
    @MainActor
    private func verifyLowestKeys(textSize: [String]) {
        XCUIDevice.shared.orientation = .portrait
        let app = XCUIApplication.telemote(arguments: LaunchArgument.returningDemoUser + textSize)
        app.launch()
        waitFor("demo.screen", in: app)
        let banner = waitFor("paywall.banner", in: app)

        // A press before the session connected only shows a toast, so each key gets three tries.
        for key in ["skipBackward", "stop", "skipForward"] {
            XCTAssertTrue(pressDemoKey(key, in: app, attempts: 3), "\(key) never reached the Demo TV")
            verify("remote.key.\(key)", isAbove: banner, in: app)
        }

        // Where the number pad key is in view, it ends above the banner; otherwise the tap scrolls it
        // into view first.
        let toggle = waitFor("remote.numberPadToggle", in: app)
        if toggle.isHittable {
            verify("remote.numberPadToggle", isAbove: banner, in: app)
        }
        toggle.tap()
        let paywallOpened = element("paywall.screen", in: app).exists
        XCTAssertFalse(paywallOpened, "A tap meant for the number pad key opened the paywall")
        XCTAssertTrue(pressDemoKey("digit1", in: app, attempts: 3), "1 never reached the Demo TV")
        verify("remote.key.digit1", isAbove: banner, in: app)
    }

    @MainActor
    private func verify(_ identifier: String, isAbove banner: XCUIElement, in app: XCUIApplication) {
        let overlap = element(identifier, in: app).frame.maxY - banner.frame.minY
        XCTAssertLessThanOrEqual(overlap, 0.5, "\(identifier) ends \(overlap) pt under the banner's top")
    }
}
