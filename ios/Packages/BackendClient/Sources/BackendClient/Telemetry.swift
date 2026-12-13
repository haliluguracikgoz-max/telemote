import Foundation

/// The app build that sends usage events or diagnostics: the `client` object of `POST /v1/events`
/// and `POST /v1/diagnostics` (docs/API.md, "Analytics and diagnostics"). It names the build, never
/// the user, the device or the network. `BackendClient.telemetryClient(osVersion:environment:locale:)`
/// fills in this build's platform, version and build.
public struct TelemetryClient: Hashable, Sendable {
    /// Where the build comes from.
    public enum Environment: String, Hashable, Sendable, CaseIterable {
        /// The App Store.
        case production
        /// TestFlight.
        case beta
        /// A build from Xcode.
        case development
    }

    /// `ios`.
    public var platform: String
    /// `CFBundleShortVersionString`, e.g. `0.1.0`.
    public var appVersion: String
    /// `CFBundleVersion`, e.g. `5`.
    public var build: String?
    /// The system version, e.g. `26.1`.
    public var osVersion: String?
    public var environment: Environment?
    /// The app's language: `en`, `fr`, `es`, `tr` or `ar` (a regional tag such as `tr-TR` works).
    /// Sent with events only.
    public var locale: String?

    public init(
        platform: String,
        appVersion: String,
        build: String? = nil,
        osVersion: String? = nil,
        environment: Environment? = nil,
        locale: String? = nil
    ) {
        self.platform = platform
        self.appVersion = appVersion
        self.build = build
        self.osVersion = osVersion
        self.environment = environment
        self.locale = locale
    }
}

/// One usage event, as `POST /v1/events` takes it (ADR 0004 lists the names and properties). Its
/// `Codable` form is that wire form, so the app's queue can keep events in the same JSON.
public struct AnalyticsEvent: Hashable, Sendable {
    /// A property value. Strings come only from closed enums in code (adapter ids, error cases):
    /// never free text, error messages, TV names or addresses.
    public enum Value: Hashable, Sendable {
        case bool(Bool)
        case int(Int)
        /// A finite number; NaN and infinity are sent as `null`, so the server refuses that event
        /// alone.
        case double(Double)
        /// 1 to 64 letters, digits, `.`, `_` or `-`.
        case string(String)
    }

    /// snake_case, e.g. `pairing_succeeded`.
    public var name: String
    /// When it happened, by the server clock (the device clock corrected with the server clock
    /// offset). Sent and stored in whole seconds.
    public var at: Date
    /// At most 20 entries with snake_case keys.
    public var properties: [String: Value]

    public init(name: String, at: Date, properties: [String: Value] = [:]) {
        self.name = name
        self.at = at
        self.properties = properties
    }
}

extension AnalyticsEvent: Codable {
    private enum CodingKeys: String, CodingKey {
        case name
        case at
        case properties
    }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        name = try container.decode(String.self, forKey: .name)
        let time = try container.decode(String.self, forKey: .at)
        guard let date = WireCoding.date(from: time) else {
            throw DecodingError.dataCorruptedError(forKey: .at, in: container, debugDescription: "Not ISO 8601")
        }
        at = date
        properties = try container.decodeIfPresent([String: Value].self, forKey: .properties) ?? [:]
    }

    public func encode(to encoder: any Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(name, forKey: .name)
        try container.encode(at.formatted(.iso8601), forKey: .at)
        if !properties.isEmpty {
            try container.encode(properties, forKey: .properties)
        }
    }
}

extension AnalyticsEvent.Value: Codable {
    /// A whole number reads back as `.int`, so a `.double` with a whole value may come back as one.
    public init(from decoder: any Decoder) throws {
        let container = try decoder.singleValueContainer()
        if let value = try? container.decode(Bool.self) {
            self = .bool(value)
        } else if let value = try? container.decode(Int.self) {
            self = .int(value)
        } else if let value = try? container.decode(Double.self) {
            self = .double(value)
        } else {
            self = .string(try container.decode(String.self))
        }
    }

    public func encode(to encoder: any Encoder) throws {
        var container = encoder.singleValueContainer()
        switch self {
        case .bool(let value):
            try container.encode(value)
        case .int(let value):
            try container.encode(value)
        case .double(let value) where value.isFinite:
            try container.encode(value)
        case .double:
            try container.encodeNil()
        case .string(let value):
            try container.encode(value)
        }
    }
}

/// What the server did with a batch of events. The batch is done either way: the app deletes it.
public struct EventBatchResult: Hashable, Sendable {
    /// Events stored.
    public var accepted: Int
    /// Events refused and dropped, never stored: an unknown name, a property that breaks the rules
    /// or a time out of range, or every event of a malformed batch.
    public var rejected: Int

    public init(accepted: Int, rejected: Int) {
        self.accepted = accepted
        self.rejected = rejected
    }
}

/// The kind of a MetricKit payload.
public enum DiagnosticKind: String, Hashable, Sendable, CaseIterable {
    /// An `MXDiagnosticPayload`: crashes, hangs, CPU and disk-write exceptions, launch diagnostics.
    case metricKitDiagnostic = "metrickit_diagnostic"
    /// An `MXMetricPayload`: daily metrics.
    case metricKitMetric = "metrickit_metric"
}

/// What the server did with a MetricKit payload. The payload is done either way: the app deletes
/// it.
public enum DiagnosticDelivery: Hashable, Sendable {
    /// Stored (`204`).
    case stored
    /// Refused (`400`, or not a JSON object with at least one member, which is not sent at all):
    /// it will never be stored.
    case refused
}
