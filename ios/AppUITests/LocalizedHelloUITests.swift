import XCTest

/// Phase 0 "done when": the Hello screen is correct in every language, the layout mirrors in
/// Arabic, and physical-direction controls never mirror. Screenshots are kept as attachments.
final class LocalizedHelloUITests: XCTestCase {
    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testEnglish() throws {
        try verifyHello(language: "en", locale: "en_US", greeting: "Hello!", rightToLeft: false)
    }

    @MainActor
    func testFrench() throws {
        try verifyHello(language: "fr", locale: "fr_FR", greeting: "Bonjour\u{202F}!", rightToLeft: false)
    }

    @MainActor
    func testSpanish() throws {
        try verifyHello(language: "es", locale: "es_ES", greeting: "\u{00A1}Hola!", rightToLeft: false)
    }

    @MainActor
    func testTurkish() throws {
        try verifyHello(language: "tr", locale: "tr_TR", greeting: "Merhaba!", rightToLeft: false)
    }

    @MainActor
    func testArabic() throws {
        try verifyHello(
            language: "ar",
            locale: "ar_SA",
            greeting: "\u{0645}\u{0631}\u{062D}\u{0628}\u{064B}\u{0627}!",
            rightToLeft: true
        )
    }

    @MainActor
    private func verifyHello(language: String, locale: String, greeting: String, rightToLeft: Bool) throws {
        let app = XCUIApplication()
        app.launchArguments += ["-AppleLanguages", "(\(language))", "-AppleLocale", locale]
        app.launch()

        let title = app.staticTexts["hello.title"]
        XCTAssertTrue(title.waitForExistence(timeout: 20), "Hello title missing for \(language)")
        XCTAssertEqual(title.label, greeting)

        // Label/value rows mirror in right-to-left languages.
        let label = app.staticTexts["hello.language.label"]
        let value = app.staticTexts["hello.language"]
        XCTAssertTrue(label.exists && value.exists, "Language row missing for \(language)")
        if rightToLeft {
            XCTAssertGreaterThan(label.frame.minX, value.frame.minX, "The row must mirror in \(language)")
        } else {
            XCTAssertLessThan(label.frame.minX, value.frame.minX, "The row must not mirror in \(language)")
        }

        // Arrow keys keep their physical direction in every language.
        let left = app.images["hello.arrow.left"]
        let right = app.images["hello.arrow.right"]
        XCTAssertTrue(left.exists && right.exists, "Arrows missing for \(language)")
        XCTAssertLessThan(left.frame.minX, right.frame.minX, "Arrows must not mirror in \(language)")

        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = "hello-\(language)"
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
