import Foundation
import SettingsFeature
import Testing

/// The open-source licenses screen (Settings, About) reads THIRD_PARTY_NOTICES.md from the app
/// bundle, which only a test hosted in the app can see. SettingsFeature's own tests check the
/// repository copy's parsing.
@Suite("Third-party notices in the app bundle")
struct ThirdPartyNoticesBundleTests {
    @Test func theAppShipsTheNoticesWithEverySection() throws {
        let url = try #require(Bundle.main.url(forResource: "THIRD_PARTY_NOTICES", withExtension: "md"))
        let notices = try #require(ThirdPartyNotices.load(from: url))
        #expect(!notices.sections.isEmpty)
        #expect(notices.sections.allSatisfy { !$0.blocks.isEmpty })
    }
}
