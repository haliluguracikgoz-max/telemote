import XCTest

/// The Source key on the Demo TV (#27): it lists the TV's inputs by the TV's own names, marks the
/// one on screen, and switches the TV to the one chosen. Screenshots `remote-source-<language>`
/// (the list, with HDMI 1 marked) go to the ios-screenshots artifact.
final class SourceKeyUITests: XCTestCase {
    /// The Demo TV's inputs, as `inputs()` lists them.
    private let inputs = ["tv", "hdmi1", "hdmi2", "hdmi3"]

    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testEnglish() {
        verifySourceList(in: .english)
    }

    @MainActor
    func testFrench() {
        verifySourceList(in: .french)
    }

    @MainActor
    func testSpanish() {
        verifySourceList(in: .spanish)
    }

    @MainActor
    func testTurkish() {
        verifySourceList(in: .turkish)
    }

    @MainActor
    func testArabic() {
        verifySourceList(in: .arabic)
    }

    @MainActor
    func testChoosingAnInputSwitchesTheDemoTV() {
        let app = XCUIApplication.telemote(arguments: LaunchArgument.returningDemoUser)
        app.launch()
        openSourceList(in: app)
        element("remote.source.input.hdmi2", in: app).tap()

        XCTAssertTrue(waitUntilGone("remote.source.list", in: app), "The list stayed open after a choice")
        XCTAssertTrue(
            label(of: "demo.lastCommand", in: app, becomes: "switchInput.hdmi2", timeout: 5),
            "The Demo TV was not asked to switch to HDMI 2"
        )
        XCTAssertEqual(element("demo.foregroundApp", in: app).label, "hdmi2")
        let screen = element("demo.screen", in: app).label
        XCTAssertTrue(screen.contains("HDMI 2"), "The Demo TV shows \(screen)")
    }

    /// Every input and the TV's own Source key are offered; after a choice, the list marks it.
    @MainActor
    private func verifySourceList(in language: TestLanguage) {
        let app = XCUIApplication.telemote(language: language, arguments: LaunchArgument.returningDemoUser)
        app.launch()
        openSourceList(in: app)
        for input in inputs {
            let row = element("remote.source.input.\(input)", in: app)
            XCTAssertTrue(row.exists, "No \(input) in \(language.rawValue)")
        }
        XCTAssertTrue(element("remote.source.menu", in: app).exists, "No TV Source key in \(language.rawValue)")

        // The Demo TV starts on its home screen, where no input is marked.
        element("remote.source.input.hdmi1", in: app).tap()
        XCTAssertTrue(waitUntilGone("remote.source.list", in: app), "The list stayed open after a choice")
        XCTAssertTrue(
            label(of: "demo.foregroundApp", in: app, becomes: "hdmi1", timeout: 5),
            "HDMI 1 was not chosen in \(language.rawValue)"
        )

        openSourceList(in: app)
        let marked = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "isSelected == true"),
            object: element("remote.source.input.hdmi1", in: app)
        )
        // On a busy runner one query about the list can take seconds (4 s in build 9's Arabic run, where
        // the recording shows the mark well before the check).
        XCTAssertEqual(XCTWaiter().wait(for: [marked], timeout: 10), .completed, "HDMI 1 is not marked")
        keepScreenshot(of: app, named: "remote-source-\(language.rawValue)")
    }

    /// Opens the Source list and waits for its inputs. A press before the session connected finds
    /// no TV: the list then says it couldn't get the sources, and Try Again asks again.
    @MainActor
    private func openSourceList(in app: XCUIApplication, line: UInt = #line) {
        waitFor("remote.source", in: app, line: line).tap()
        let firstInput = element("remote.source.input.tv", in: app)
        var attempts = 0
        while !firstInput.waitForExistence(timeout: 5), attempts < 3 {
            let retry = element("remote.source.retry", in: app)
            if retry.exists {
                retry.tap()
            }
            attempts += 1
        }
        XCTAssertTrue(firstInput.exists, "The Source list shows no inputs", line: line)
    }
}
