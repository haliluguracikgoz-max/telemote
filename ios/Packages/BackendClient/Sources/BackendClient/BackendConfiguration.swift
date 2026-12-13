import Foundation

/// Where the backend lives and who is calling it.
public struct BackendConfiguration: Hashable, Sendable {
    /// `https://<railway-domain>`; endpoint paths are appended to it.
    public var baseURL: URL
    /// `CFBundleShortVersionString`, sent with the session (support) and the config request.
    public var appVersion: String
    /// `CFBundleVersion`.
    public var build: String
    /// `ios`.
    public var platform: String
    /// Timeout of one request.
    public var requestTimeout: Duration

    public init(
        baseURL: URL,
        appVersion: String,
        build: String,
        platform: String = "ios",
        requestTimeout: Duration = .seconds(15)
    ) {
        self.baseURL = baseURL
        self.appVersion = appVersion
        self.build = build
        self.platform = platform
        self.requestTimeout = requestTimeout
    }

    /// Reads `TMAPIBaseURL`, `CFBundleShortVersionString` and `CFBundleVersion` from an
    /// Info.plist dictionary (`Bundle.main.infoDictionary`). Nil when the base URL is missing,
    /// an unexpanded build setting, or not acceptable (see `isAcceptableBaseURL`).
    public init?(infoDictionary: [String: Any]) {
        guard let text = infoDictionary["TMAPIBaseURL"] as? String,
            let url = URL(string: text.trimmingCharacters(in: .whitespacesAndNewlines)),
            Self.isAcceptableBaseURL(url)
        else { return nil }
        self.init(
            baseURL: url,
            appVersion: infoDictionary["CFBundleShortVersionString"] as? String ?? "0",
            build: infoDictionary["CFBundleVersion"] as? String ?? "0"
        )
    }

    /// HTTPS with a host, or plain HTTP to the local machine (a backend on the developer's Mac).
    public static func isAcceptableBaseURL(_ url: URL) -> Bool {
        guard let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
            let scheme = components.scheme?.lowercased(),
            let host = components.host, !host.isEmpty,
            components.query == nil, components.fragment == nil
        else { return false }
        switch scheme {
        case "https":
            return true
        case "http":
            return ["localhost", "127.0.0.1", "::1", "[::1]"].contains(host.lowercased())
        default:
            return false
        }
    }
}
