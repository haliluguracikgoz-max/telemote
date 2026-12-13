import Foundation
import Testing

@testable import Telemote

/// The compiled String Catalog ships every language and resolves CLDR plural forms correctly.
@Suite("Localization")
struct LocalizationTests {
    @Test(arguments: ["en", "fr", "es", "tr", "ar"])
    func appBundleContainsLanguage(_ code: String) {
        #expect(Bundle.main.localizations.contains(code))
    }

    // Expected values are copied from shared/i18n/strings.json; Arabic is spelled with escapes so
    // the exact code points are visible.
    @Test(arguments: [
        ("en", "Hello!"),
        ("fr", "Bonjour\u{202F}!"),
        ("es", "\u{00A1}Hola!"),
        ("tr", "Merhaba!"),
        ("ar", "\u{0645}\u{0631}\u{062D}\u{0628}\u{064B}\u{0627}!"),
    ])
    func greetingIsTranslated(language: String, expected: String) {
        #expect(localized(L10n.Hello.title, in: language) == expected)
    }

    @Test func englishPluralForms() {
        #expect(localized(L10n.Hello.tvCount(1), in: "en") == "1 TV")
        #expect(localized(L10n.Hello.tvCount(5), in: "en") == "5 TVs")
    }

    @Test func arabicUsesCLDRPluralCategories() {
        let tv = "\u{062C}\u{0647}\u{0627}\u{0632} \u{062A}\u{0644}\u{0641}\u{0627}\u{0632}"  // "TV" (singular)
        let tvs = "\u{0623}\u{062C}\u{0647}\u{0632}\u{0629} \u{062A}\u{0644}\u{0641}\u{0627}\u{0632}"  // "TVs" (3-10)
        // zero: "no TVs", one: "one TV", two: "two TVs" (dual), few: "{count} TVs", many: "{count} TV".
        let none = "\u{0644}\u{0627} \u{062A}\u{0648}\u{062C}\u{062F}"  // "there are no"
        #expect(localized(L10n.Hello.tvCount(0), in: "ar") == none + " " + tvs)
        #expect(localized(L10n.Hello.tvCount(1), in: "ar") == tv + " \u{0648}\u{0627}\u{062D}\u{062F}")
        #expect(
            localized(L10n.Hello.tvCount(2), in: "ar")
                == "\u{062C}\u{0647}\u{0627}\u{0632}\u{0627} \u{062A}\u{0644}\u{0641}\u{0627}\u{0632}"
        )
        #expect(localized(L10n.Hello.tvCount(3), in: "ar").hasSuffix(tvs))
        #expect(localized(L10n.Hello.tvCount(11), in: "ar").hasSuffix(tv))
        #expect(localized(L10n.Hello.tvCount(100), in: "ar").hasSuffix(tv))
    }

    private func localized(_ resource: LocalizedStringResource, in language: String) -> String {
        var resource = resource
        resource.locale = Locale(identifier: language)
        return String(localized: resource)
    }
}
