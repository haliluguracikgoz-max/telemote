import Foundation

/// The remote configuration (`GET /v1/config`): free-tier limits, paywall placement, per-brand
/// kill switches and feature flags. Keys the app does not know are kept but unused; values of the
/// wrong type are skipped, so a server-side typo never breaks the app.
public struct RemoteConfig: Codable, Hashable, Sendable {
    /// `major[.minor[.patch]]`; older apps must update (enforced from Phase 2).
    public var minimumAppVersion: String
    /// Integer limits, e.g. `maxTVs`.
    public var freeTier: [String: Int]
    /// Paywall settings, e.g. `placement` and `variant`.
    public var paywall: [String: String]
    /// `true` hides that brand's adapter (keys: `samsung`, `lg`, `roku`, `androidtv`, ...).
    public var killSwitches: [String: Bool]
    /// Feature flags, e.g. `aiAssistant`, `casting`, `mirroring`.
    public var features: [String: Bool]

    public init(
        minimumAppVersion: String = "0",
        freeTier: [String: Int] = [:],
        paywall: [String: String] = [:],
        killSwitches: [String: Bool] = [:],
        features: [String: Bool] = [:]
    ) {
        self.minimumAppVersion = minimumAppVersion
        self.freeTier = freeTier
        self.paywall = paywall
        self.killSwitches = killSwitches
        self.features = features
    }

    private enum CodingKeys: String, CodingKey {
        case minimumAppVersion
        case freeTier
        case paywall
        case killSwitches
        case features
    }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        minimumAppVersion = (try? container.decode(String.self, forKey: .minimumAppVersion)) ?? "0"
        freeTier = Self.lenientMap(container, .freeTier)
        paywall = Self.lenientMap(container, .paywall)
        killSwitches = Self.lenientMap(container, .killSwitches)
        features = Self.lenientMap(container, .features)
    }

    /// The free tier's TV limit (`freeTier.maxTVs`).
    public var maxFreeTVs: Int? { freeTier["maxTVs"] }

    /// When the paywall appears (`paywall.placement`, e.g. `after_first_session`).
    public var paywallPlacement: String? { paywall["placement"] }

    /// Which paywall design to show (`paywall.variant`).
    public var paywallVariant: String? { paywall["variant"] }

    /// True when the server disabled the brand `key` (missing keys are enabled).
    public func isKillSwitchOn(_ key: String) -> Bool {
        killSwitches[key] ?? false
    }

    /// True when the server enabled the feature `key` (missing keys are disabled).
    public func isFeatureEnabled(_ key: String) -> Bool {
        features[key] ?? false
    }

    /// True when `appVersion` is older than `minimumAppVersion`. Unparsable versions never block.
    public func requiresUpdate(appVersion: String) -> Bool {
        guard let minimum = AppVersion(minimumAppVersion), let current = AppVersion(appVersion) else { return false }
        return current < minimum
    }

    private struct AnyKey: CodingKey {
        var stringValue: String
        var intValue: Int? { nil }

        init(stringValue: String) {
            self.stringValue = stringValue
        }

        init?(intValue: Int) {
            return nil
        }
    }

    private static func lenientMap<Value: Decodable>(
        _ container: KeyedDecodingContainer<CodingKeys>,
        _ key: CodingKeys
    ) -> [String: Value] {
        guard let nested = try? container.nestedContainer(keyedBy: AnyKey.self, forKey: key) else { return [:] }
        var result: [String: Value] = [:]
        for entry in nested.allKeys {
            if let value = try? nested.decode(Value.self, forKey: entry) {
                result[entry.stringValue] = value
            }
        }
        return result
    }
}

/// A remote configuration with the `ETag` it came with. Persist it (it holds no personal data)
/// and pass it back to `BackendClient.remoteConfig(previous:)` so an unchanged document costs a
/// `304 Not Modified`.
public struct RemoteConfigSnapshot: Codable, Hashable, Sendable {
    public var config: RemoteConfig
    public var etag: String?

    public init(config: RemoteConfig, etag: String?) {
        self.config = config
        self.etag = etag
    }
}

/// An app version `major[.minor[.patch]]` with numeric parts; missing parts count as 0.
public struct AppVersion: Comparable, Hashable, Sendable {
    /// Always three parts: major, minor, patch.
    public let parts: [Int]

    public init?(_ text: String) {
        let pieces = text.trimmingCharacters(in: .whitespaces).split(separator: ".", omittingEmptySubsequences: false)
        guard (1...3).contains(pieces.count) else { return nil }
        var parts: [Int] = []
        for piece in pieces {
            guard (1...9).contains(piece.count), piece.allSatisfy({ $0.isASCII && $0.isNumber }),
                let value = Int(piece)
            else { return nil }
            parts.append(value)
        }
        while parts.count < 3 {
            parts.append(0)
        }
        self.parts = parts
    }

    public static func < (lhs: AppVersion, rhs: AppVersion) -> Bool {
        lhs.parts.lexicographicallyPrecedes(rhs.parts)
    }
}
