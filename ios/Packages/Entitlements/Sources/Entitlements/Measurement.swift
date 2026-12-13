import Foundation

/// The user's answer about Apple Ads measurement (#23): whether the App Store's attribution token may
/// go to RevenueCat, so that an install can be traced to an Apple Ads campaign. The answer is kept on
/// this device only.
public enum MeasurementChoice: String, Codable, Hashable, Sendable, CaseIterable {
    /// No answer yet.
    case notAsked
    /// Allowed, in the onboarding consent step or with the Settings toggle.
    case granted
    /// Refused, in the onboarding consent step or with the Settings toggle.
    case declined
}

/// Whether the Apple Ads attribution token may be collected (#23). It depends on the user's choice and
/// on the App Store storefront's country, as StoreKit reports it (ISO 3166-1 alpha-3, for example
/// "FRA"):
/// - the EEA (the 27 EU member states, Iceland, Liechtenstein and Norway), the United Kingdom and
///   Switzerland need consent: the token is collected only after the user allowed it;
/// - elsewhere it is collected unless the user turned it off;
/// - an unknown storefront counts as one that needs consent.
public struct MeasurementPolicy: Hashable, Sendable {
    /// The storefront countries that need consent (ISO 3166-1 alpha-3): the 27 EU member states, the
    /// rest of the EEA, then the United Kingdom and Switzerland.
    public static let consentCountries: Set<String> = [
        "AUT", "BEL", "BGR", "CYP", "CZE", "DEU", "DNK", "ESP", "EST", "FIN", "FRA", "GRC", "HRV", "HUN",
        "IRL", "ITA", "LTU", "LUX", "LVA", "MLT", "NLD", "POL", "PRT", "ROU", "SVK", "SVN", "SWE",
        "ISL", "LIE", "NOR",
        "GBR", "CHE",
    ]

    public init() {}

    /// True when collecting in `storefrontCountry` needs the user's consent first. An unknown
    /// storefront (nil, or not a three-letter code) needs it too.
    public func requiresConsent(storefrontCountry: String?) -> Bool {
        guard let country = Self.normalizedCountry(storefrontCountry) else { return true }
        return Self.consentCountries.contains(country)
    }

    /// True when the token may be collected: after consent where it is needed, otherwise unless the
    /// user declined.
    public func mayCollect(storefrontCountry: String?, choice: MeasurementChoice) -> Bool {
        if requiresConsent(storefrontCountry: storefrontCountry) {
            return choice == .granted
        }
        return choice != .declined
    }

    /// True when the onboarding consent step should ask: consent is needed and the user has not
    /// answered yet.
    public func needsPrompt(storefrontCountry: String?, choice: MeasurementChoice) -> Bool {
        requiresConsent(storefrontCountry: storefrontCountry) && choice == .notAsked
    }

    /// `country` as three upper-case letters A to Z, or nil when it is not such a code.
    static func normalizedCountry(_ country: String?) -> String? {
        let letters: ClosedRange<Unicode.Scalar> = "A"..."Z"
        guard let code = country?.trimmingCharacters(in: .whitespacesAndNewlines).uppercased(),
            code.unicodeScalars.count == 3,
            code.unicodeScalars.allSatisfy({ letters.contains($0) })
        else { return nil }
        return code
    }
}
