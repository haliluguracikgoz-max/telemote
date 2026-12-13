import Foundation

/// App identity and environment values that the build writes into Info.plist from
/// `ios/Config/Telemote.xcconfig` (the `TM*` keys). Read once at launch; never holds secrets.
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
            appName: string("CFBundleDisplayName") ?? string("CFBundleName") ?? string("CFBundleExecutable") ?? "",
            appVersion: string("CFBundleShortVersionString") ?? "0",
            buildNumber: string("CFBundleVersion") ?? "0"
        )
    }

    /// The running app's configuration.
    static var main: AppConfiguration {
        AppConfiguration(infoDictionary: Bundle.main.infoDictionary ?? [:])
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
