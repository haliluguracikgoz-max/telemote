import Foundation

/// The remote configuration (`GET /v1/config`): the minimum app version, the free window new
/// accounts get, per-brand kill switches and feature flags. Keys the app does not know are
/// ignored; values of the wrong type are skipped, so a server-side typo never breaks the app.
public struct RemoteConfig: Codable, Hashable, Sendable {
    /// The longest free window the server hands out (`freeWindowHours`, 0 to 720 hours).
    public static let freeWindowHoursRange = 0...720

    /// `major[.minor[.patch]]`; older apps must update (enforced from Phase 2).
    public var minimumAppVersion: String
    /// Whole hours of free use a new account gets (ADR 0002), for display such as "24 hours free".
    /// Each account's own end is `BackendUser.trialEndsAt`; never derive it from this value. Nil
    /// when missing or out of range.
    public var freeWindowHours: Int?
    /// `true` hides that brand's adapter (keys: `samsung`, `lg`, `roku`, `androidtv`, ...).
    public var killSwitches: [String: Bool]
    /// Feature flags, e.g. `aiAssistant`, `casting`, `mirroring`.
    public var features: [String: Bool]

    public init(
        minimumAppVersion: String = "0",
        freeWindowHours: Int? = nil,
        killSwitches: [String: Bool] = [:],
        features: [String: Bool] = [:]
    ) {
        self.minimumAppVersion = minimumAppVersion
        self.freeWindowHours = freeWindowHours
        self.killSwitches = killSwitches
        self.features = features
    }

    private enum CodingKeys: String, CodingKey {
        case minimumAppVersion
        case freeWindowHours
        case killSwitches
        case features
    }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        minimumAppVersion = (try? container.decode(String.self, forKey: .minimumAppVersion)) ?? "0"
        let hours = try? container.decodeIfPresent(Int.self, forKey: .freeWindowHours)
        freeWindowHours = hours.flatMap { Self.freeWindowHoursRange.contains($0) ? $0 : nil }
        killSwitches = Self.lenientMap(container, .killSwitches)
        features = Self.lenientMap(container, .features)
    }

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
