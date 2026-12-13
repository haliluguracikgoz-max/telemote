import XCTest

/// A returning user whose last TV is the Demo TV lands on its remote at once, in every language,
/// and the remote drives the virtual TV through the session (reaching every key over the
/// free-window banner: `RemoteReachabilityUITests`). In every language the TV menu's last row has
/// a title VoiceOver can read (#14). Screenshots `remote-<language>` go to the ios-screenshots
/// artifact.
final class ReturningUserUITests: XCTestCase {
    /// The TV menu's last row in `language` (`app.tv_menu.add` in shared/i18n/features/app.json).
    private static func addATV(in language: TestLanguage) -> String {
        switch language {
        case .english: "Add a TV"
        case .french: "Ajouter un téléviseur"
        case .spanish: "Agregar un televisor"
        case .turkish: "Televizyon Ekle"
        case .arabic: "إضافة تلفاز"
        }
    }

    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    @MainActor
    func testEnglish() {
        verifyRemote(in: .english)
    }

    @MainActor
    func testFrench() {
        verifyRemote(in: .french)
    }

    @MainActor
    func testSpanish() {
        verifyRemote(in: .spanish)
    }

    @MainActor
    func testTurkish() {
        verifyRemote(in: .turkish)
    }

    @MainActor
    func testArabic() {
        verifyRemote(in: .arabic)
    }

    @MainActor
    func testTheRemoteDrivesTheDemoTV() {
        let app = XCUIApplication.telemote(arguments: LaunchArgument.returningDemoUser)
        app.launch()
        waitFor("demo.screen", in: app)
        let volumeBefore = waitFor("demo.volume", in: app).label
        let volumeUp = waitFor("remote.key.volumeUp", in: app)

        // The first press can come before the session connected; a failed press only shows a toast.
        var attempts = 0
        repeat {
            volumeUp.tap()
            attempts += 1
        } while !label(of: "demo.lastCommand", in: app, becomes: "key.volumeUp", timeout: 5) && attempts < 3

        XCTAssertEqual(element("demo.lastCommand", in: app).label, "key.volumeUp")
        XCTAssertNotEqual(element("demo.volume", in: app).label, volumeBefore, "The volume did not change")
    }

    @MainActor
    private func verifyRemote(in language: TestLanguage) {
        let app = XCUIApplication.telemote(language: language, arguments: LaunchArgument.returningDemoUser)
        app.launch()
        waitFor("demo.screen", in: app)
        XCTAssertTrue(element("remote.tvMenu", in: app).exists, "The remote has no TV menu in \(language.rawValue)")
        XCTAssertTrue(element("remote.settings", in: app).exists, "Settings are not reachable in \(language.rawValue)")
        XCTAssertFalse(element("onboarding.welcome.title", in: app).exists, "A returning user saw onboarding")
        keepScreenshot(of: app, named: "remote-\(language.rawValue)")

        // Last, as the menu stays open: its Add a TV row is found by its title, as VoiceOver reads it.
        element("remote.tvMenu", in: app).tap()
        let title = Self.addATV(in: language)
        XCTAssertTrue(element(title, in: app).waitForExistence(timeout: 5), "The TV menu has no row titled \(title)")
    }
}
