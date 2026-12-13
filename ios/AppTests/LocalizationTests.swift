import Foundation
import Testing

@testable import Telemote

/// The compiled String Catalogs ship every language and resolve CLDR plural forms at run time.
@Suite("Localization")
struct LocalizationTests {
    @Test(arguments: ["en", "fr", "es", "tr", "ar"])
    func appBundleContainsLanguage(_ code: String) {
        #expect(Bundle.main.localizations.contains(code))
    }

    // Expected values are copied from shared/i18n/features/app.json; letters outside ASCII are
    // spelled with escapes so the exact code points are visible.
    @Test(arguments: [
        ("en", "Add a TV"),
        ("fr", "Ajouter un t\u{00E9}l\u{00E9}viseur"),
        ("es", "Agregar un televisor"),
        ("tr", "Televizyon Ekle"),
        ("ar", "\u{0625}\u{0636}\u{0627}\u{0641}\u{0629} \u{062A}\u{0644}\u{0641}\u{0627}\u{0632}"),
    ])
    func appStringIsTranslated(language: String, expected: String) {
        #expect(localized(L10n.App.TvMenu.add, in: language) == expected)
    }

    // The plural checks use discovery's "TVs found" announcement, copied from
    // shared/i18n/features/discovery.json.
    @Test func englishPluralForms() {
        #expect(localized(L10n.Discovery.Found.announcement(1), in: "en") == "One TV found")
        #expect(localized(L10n.Discovery.Found.announcement(5), in: "en") == "5 TVs found")
    }

    @Test func arabicUsesCLDRPluralCategories() {
        let wasFound = "\u{0639}\u{064F}\u{062B}\u{0631} \u{0639}\u{0644}\u{0649}"  // "was found"
        let television = "\u{062A}\u{0644}\u{0641}\u{0627}\u{0632}"
        let tvs = "\u{0623}\u{062C}\u{0647}\u{0632}\u{0629} " + television  // "TVs" (3 to 10)
        let tv = " \u{062C}\u{0647}\u{0627}\u{0632} " + television  // "TV" (11 and more)
        // zero: "no TV was found", one: "one TV", two: "two TVs" (dual), few: "{count} TVs",
        // many and other: "{count} TV".
        let nothing = "\u{0644}\u{0645} \u{064A}\u{064F}\u{0639}\u{062B}\u{0631} \u{0639}\u{0644}\u{0649}"
        #expect(announcement(0) == nothing + " \u{0623}\u{064A} " + television)
        #expect(announcement(1) == wasFound + " " + television + " \u{0648}\u{0627}\u{062D}\u{062F}")
        #expect(announcement(2) == wasFound + " \u{062C}\u{0647}\u{0627}\u{0632}\u{064A} " + television)
        #expect(announcement(3).hasPrefix(wasFound))
        #expect(announcement(3).hasSuffix(tvs))
        #expect(announcement(11).hasSuffix(tv))
        #expect(announcement(100).hasSuffix(tv))
    }

    /// Discovery's announcement for `count` TVs, in Arabic.
    private func announcement(_ count: Int) -> String {
        localized(L10n.Discovery.Found.announcement(count), in: "ar")
    }

    private func localized(_ resource: LocalizedStringResource, in language: String) -> String {
        var resource = resource
        resource.locale = Locale(identifier: language)
        return String(localized: resource)
    }
}
