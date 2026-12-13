import Foundation

/// App identity and environment values that the build writes into Info.plist from
/// `ios/Config/Telemote.xcconfig` (the `TM*` keys). Read once at launch. It holds no secrets: the
/// RevenueCat key is the public SDK key that every copy of the app ships with.
struct AppConfiguration: Hashable, Sendable {
    /// The Railway backend (`docs/API.md`). nil when the build value is missing or not HTTPS.
    var apiBaseURL: URL?
    /// The App Group shared with widgets and intents (`group.app.telemote`).
    var appGroupID: String?
    /// The Keychain access group without the team prefix (`app.telemote.shared`).
    var keychainGroup: String?
    var supportEmail: String?
    var privacyURL: URL?
    var termsURL: URL?
    /// RevenueCat's public SDK key (`appl_...`). nil when the build has none: purchases are then
    /// unavailable and the paywall says so instead of crashing.
    var revenueCatAPIKey: String?
    /// The app's App Store id (App Store Connect's Apple ID, digits only), for the "Rate Telemote"
    /// link. nil when the build has none.
    var appStoreID: String?
    /// The name under the Home Screen icon.
    var appName: String
    /// `CFBundleShortVersionString`, for example "0.1.0".
    var appVersion: String
    /// `CFBundleVersion`, for example "1".
    var buildNumber: String
}

extension AppConfiguration {
    /// Reads an Info.plist dictionary. Empty values and build settings that were not expanded
    /// (`$(API_BASE_URL)`) count as missing; URLs must use HTTPS (plain HTTP only for loopback).
    init(infoDictionary info: [String: Any]) {
        func string(_ key: String) -> String? {
            guard let raw = info[key] as? String else { return nil }
            let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            return value.isEmpty || value.contains("$(") ? nil : value
        }
        func url(_ key: String) -> URL? {
            string(key).flatMap(Self.webURL)
        }
        self.init(
            apiBaseURL: url("TMAPIBaseURL"),
            appGroupID: string("TMAppGroupID"),
            keychainGroup: string("TMKeychainGroup"),
            supportEmail: string("TMSupportEmail"),
            privacyURL: url("TMPrivacyURL"),
            termsURL: url("TMTermsURL"),
            revenueCatAPIKey: string("TMRevenueCatAPIKey"),
            appStoreID: string("TMAppStoreID").flatMap(Self.validAppStoreID),
            appName: string("CFBundleDisplayName") ?? string("CFBundleName") ?? string("CFBundleExecutable") ?? "",
            appVersion: string("CFBundleShortVersionString") ?? "0",
            buildNumber: string("CFBundleVersion") ?? "0"
        )
    }

    /// The running app's configuration.
    static var main: AppConfiguration {
        AppConfiguration(infoDictionary: Bundle.main.infoDictionary ?? [:])
    }

    /// `mailto:` link to the support address (Settings and the paywall); nil when the address is
    /// missing or not a plain `name@domain.tld`.
    var supportMailURL: URL? {
        guard let address = supportEmail, Self.isPlainEmailAddress(address) else { return nil }
        return URL(string: "mailto:\(address)")
    }

    /// The App Store page that opens the review sheet ("Rate Telemote" in Settings); nil without an
    /// App Store id.
    var writeReviewURL: URL? {
        guard let appStoreID else { return nil }
        return URL(string: "https://apps.apple.com/app/id\(appStoreID)?action=write-review")
    }

    /// The app's App Store page, where an update installs (the update screen); nil without an App
    /// Store id.
    var appStorePageURL: URL? {
        guard let appStoreID else { return nil }
        return URL(string: "https://apps.apple.com/app/id\(appStoreID)")
    }

    /// `text` when it can be an App Store id: 1 to 15 ASCII digits.
    static func validAppStoreID(_ text: String) -> String? {
        let digits = Set("0123456789")
        return (1...15).contains(text.count) && text.allSatisfy(digits.contains) ? text : nil
    }

    /// One `@`, a non-empty name, a dotted domain, and only characters that need no escaping in a
    /// `mailto:` URL.
    static func isPlainEmailAddress(_ text: String) -> Bool {
        let allowed = Set("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.-_+@")
        let parts = text.split(separator: "@", omittingEmptySubsequences: false)
        guard text.count <= 254, text.allSatisfy(allowed.contains), parts.count == 2 else { return false }
        let domain = parts[1]
        return !parts[0].isEmpty && domain.contains(".") && !domain.hasPrefix(".") && !domain.hasSuffix(".")
    }

    /// `text` as an absolute HTTPS URL with a host, or HTTP for a loopback host (a backend on the
    /// developer's Mac); nil otherwise.
    static func webURL(_ text: String) -> URL? {
        guard let components = URLComponents(string: text), let host = components.host, !host.isEmpty,
            let url = components.url
        else { return nil }
        switch components.scheme?.lowercased() {
        case "https":
            return url
        case "http":
            return ["localhost", "127.0.0.1", "::1", "[::1]"].contains(host.lowercased()) ? url : nil
        default:
            return nil
        }
    }
}
