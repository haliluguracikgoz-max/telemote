import UIKit
import XCTest

/// Verify branch only (never for main): signs in the way an App Review tester does, key by key on the
/// on-screen keyboard and by pasting the code, with a picture of each step.
final class ReviewerSignInUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testTheCodeKeyByKey() {
        let app = openTheCodeScreen(named: "keys")
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 10), "No keyboard on the code screen")
        keepScreenshot(of: app, named: "keys-2-code")
        for (index, digit) in StubAccount.code.enumerated() {
            let key = app.keyboards.keys[String(digit)].firstMatch
            XCTAssertTrue(key.waitForExistence(timeout: 5), "No key \(digit)")
            key.tap()
            if index == 2 {
                keepScreenshot(of: app, named: "keys-3-half")
            }
        }
        XCTAssertTrue(waitUntilGone("auth.code.field", in: app), "The code was not accepted")
        keepScreenshot(of: app, named: "keys-4-signed-in")
    }

    @MainActor
    func testThePastedCode() {
        UIPasteboard.general.string = StubAccount.code
        let app = openTheCodeScreen(named: "paste")
        waitFor("auth.code.field", in: app).press(forDuration: 1.5)
        let paste = app.menuItems["Paste"].firstMatch
        let isOffered = paste.waitForExistence(timeout: 5)
        keepScreenshot(of: app, named: "paste-2-menu")
        XCTAssertTrue(isOffered, "No Paste in the menu")
        paste.tap()
        XCTAssertTrue(waitUntilGone("auth.code.field", in: app), "The pasted code was not accepted")
        keepScreenshot(of: app, named: "paste-3-signed-in")
    }

    @MainActor
    private func openTheCodeScreen(named name: String) -> XCUIApplication {
        let app = XCUIApplication.telemote(arguments: LaunchArgument.freshInstall)
        app.launch()
        waitFor("onboarding.welcome.continue", in: app).tap()
        let email = waitFor("auth.email.field", in: app)
        email.tap()
        email.typeText(StubAccount.email)
        keepScreenshot(of: app, named: "\(name)-1-email")
        let send = waitFor("auth.email.send", in: app)
        if send.isHittable {
            send.tap()
        } else {
            email.typeText("\n")
        }
        waitFor("auth.code.field", in: app)
        return app
    }
}
