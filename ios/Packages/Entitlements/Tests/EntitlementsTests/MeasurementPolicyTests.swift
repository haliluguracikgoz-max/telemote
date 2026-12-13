import Testing

@testable import Entitlements

struct MeasurementPolicyTests {
    /// The EEA (the 27 EU member states, Iceland, Liechtenstein and Norway), the United Kingdom and
    /// Switzerland, as StoreKit writes their storefronts.
    static let consentCountries = [
        "AUT", "BEL", "BGR", "CYP", "CZE", "DEU", "DNK", "ESP", "EST", "FIN", "FRA", "GRC", "HRV", "HUN",
        "IRL", "ITA", "LTU", "LUX", "LVA", "MLT", "NLD", "POL", "PRT", "ROU", "SVK", "SVN", "SWE",
        "ISL", "LIE", "NOR", "GBR", "CHE",
    ]
    /// Storefronts outside those regions, among them the markets of the app's other languages.
    static let otherCountries = ["USA", "CAN", "MEX", "BRA", "TUR", "SAU", "ARE", "EGY", "MAR", "JPN", "KOR", "AUS"]
    /// Values that are not a storefront country code.
    static let unknownCountries: [String?] = [nil, "", "   ", "FR", "FRANCE", "F1A", "ÉSP"]

    let policy = MeasurementPolicy()

    @Test func consentCountriesAreTheEEAPlusUKAndSwitzerland() {
        #expect(Self.consentCountries.count == 32)
        #expect(MeasurementPolicy.consentCountries == Set(Self.consentCountries))
    }

    @Test(arguments: MeasurementPolicyTests.consentCountries)
    func consentCountryCollectsOnlyAfterConsent(country: String) {
        #expect(policy.requiresConsent(storefrontCountry: country))
        #expect(!policy.mayCollect(storefrontCountry: country, choice: .notAsked))
        #expect(policy.mayCollect(storefrontCountry: country, choice: .granted))
        #expect(!policy.mayCollect(storefrontCountry: country, choice: .declined))
        #expect(policy.needsPrompt(storefrontCountry: country, choice: .notAsked))
        #expect(!policy.needsPrompt(storefrontCountry: country, choice: .granted))
        #expect(!policy.needsPrompt(storefrontCountry: country, choice: .declined))
    }

    @Test(arguments: MeasurementPolicyTests.otherCountries)
    func otherCountryCollectsUnlessDeclined(country: String) {
        #expect(!policy.requiresConsent(storefrontCountry: country))
        #expect(policy.mayCollect(storefrontCountry: country, choice: .notAsked))
        #expect(policy.mayCollect(storefrontCountry: country, choice: .granted))
        #expect(!policy.mayCollect(storefrontCountry: country, choice: .declined))
        for choice in MeasurementChoice.allCases {
            #expect(!policy.needsPrompt(storefrontCountry: country, choice: choice))
        }
    }

    @Test(arguments: MeasurementPolicyTests.unknownCountries)
    func unknownStorefrontCountsAsAConsentRegion(country: String?) {
        #expect(MeasurementPolicy.normalizedCountry(country) == nil)
        #expect(policy.requiresConsent(storefrontCountry: country))
        #expect(!policy.mayCollect(storefrontCountry: country, choice: .notAsked))
        #expect(policy.mayCollect(storefrontCountry: country, choice: .granted))
        #expect(!policy.mayCollect(storefrontCountry: country, choice: .declined))
        #expect(policy.needsPrompt(storefrontCountry: country, choice: .notAsked))
    }

    @Test func storefrontCodesAreReadInAnyCase() {
        #expect(MeasurementPolicy.normalizedCountry(" deu\n") == "DEU")
        #expect(MeasurementPolicy.normalizedCountry("Usa") == "USA")
        #expect(policy.requiresConsent(storefrontCountry: "fra"))
        #expect(policy.mayCollect(storefrontCountry: "usa", choice: .notAsked))
    }
}
