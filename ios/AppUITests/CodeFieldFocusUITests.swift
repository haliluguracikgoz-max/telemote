import XCTest

/// The code screen opens with its field focused, so the keyboard and the code's autofill come up
/// without a tap (#28). Build 9's snapshots caught the screen opening without focus now and then,
/// so each test reaches it through the email step, checks the focus before anything touches the
/// field, then types the code where the focus is. The languages and text sizes are two of the
/// shots that showed it.
final class CodeFieldFocusUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testSpanishAtTheDefaultTextSize() {
        verifyTheCodeFieldIsFocused(in: .spanish, textSize: LaunchArgument.defaultTextSize)
    }

    @MainActor
    func testTurkishAtAX3() {
        verifyTheCodeFieldIsFocused(in: .turkish, textSize: LaunchArgument.accessibilityTextSize)
    }

    @MainActor
    private func verifyTheCodeFieldIsFocused(in language: TestLanguage, textSize: [String]) {
        let app = XCUIApplication.telemote(language: language, arguments: LaunchArgument.freshInstall + textSize)
        app.launch()
        waitFor("onboarding.welcome.continue", in: app).tap()

        let email = waitFor("auth.email.field", in: app)
        email.tap()
        // Return sends the code.
        email.typeText(StubAccount.email + "\n")

        let code = waitFor("auth.code.field", in: app)
        let focused = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "hasKeyboardFocus == true"),
            object: code
        )
        XCTAssertTrue(
            XCTWaiter().wait(for: [focused], timeout: 5) == .completed,
            "The code field has no focus in \(language.rawValue)"
        )
        // No tap: the code goes where the focus is, and a complete code is checked at once.
        app.typeText(StubAccount.code)
        XCTAssertTrue(waitUntilGone("auth.code.field", in: app), "The code was not accepted in \(language.rawValue)")
    }
}
