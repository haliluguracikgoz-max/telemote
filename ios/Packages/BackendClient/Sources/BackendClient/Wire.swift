import Foundation

/// Request and response bodies exactly as docs/API.md spells them. Responses are decoded
/// leniently: unknown fields are ignored and optional details that do not parse are dropped.
enum Wire {
    struct EmailStartRequest: Encodable {
        let email: String
        let locale: String?
    }

    struct EmailStartResponse: Decodable {
        let resendAfterSeconds: Int?
        let expiresInSeconds: Int?
        let codeLength: Int?
    }

    struct VerifyRequest: Encodable {
        let email: String
        let code: String
        let client: ClientInfo
    }

    struct ClientInfo: Encodable {
        let platform: String
        let appVersion: String
        let build: String
    }

    struct RefreshRequest: Encodable {
        let refreshToken: String
    }

    struct SessionResponse: Decodable {
        let accessToken: String
        let accessTokenExpiresIn: Int
        let refreshToken: String
        let refreshTokenExpiresIn: Int
        let user: UserResponse
        let isNewUser: Bool?
        let serverTime: LenientDate?
    }

    struct UserResponse: Decodable {
        let id: String
        let email: String
        let createdAt: LenientDate?
        let firstLoginAt: LenientDate?
        let trialEndsAt: LenientDate?
    }

    struct MeResponse: Decodable {
        let user: UserResponse
        let serverTime: LenientDate?
    }

    /// An ISO 8601 date that never fails its response: a malformed value decodes as nil (a missing
    /// or null one makes the optional property nil).
    struct LenientDate: Decodable {
        let value: Date?

        init(from decoder: any Decoder) throws {
            let text = try? decoder.singleValueContainer().decode(String.self)
            value = text.flatMap(WireCoding.date(from:))
        }
    }

    /// `{ "error": { "code", "message", "details"? } }`; `message` is for logs only and unused.
    struct ErrorEnvelope: Decodable {
        let error: ErrorBody
    }

    struct ErrorBody: Decodable {
        let code: String
        let details: ErrorDetails?

        private enum CodingKeys: String, CodingKey {
            case code
            case details
        }

        init(from decoder: any Decoder) throws {
            let container = try decoder.container(keyedBy: CodingKeys.self)
            code = try container.decode(String.self, forKey: .code)
            details = try? container.decodeIfPresent(ErrorDetails.self, forKey: .details)
        }
    }

    struct ErrorDetails: Decodable {
        let retryAfterSeconds: Int?
        let attemptsRemaining: Int?

        private enum CodingKeys: String, CodingKey {
            case retryAfterSeconds
            case attemptsRemaining
        }

        init(from decoder: any Decoder) throws {
            let container = try decoder.container(keyedBy: CodingKeys.self)
            retryAfterSeconds = try? container.decodeIfPresent(Int.self, forKey: .retryAfterSeconds)
            attemptsRemaining = try? container.decodeIfPresent(Int.self, forKey: .attemptsRemaining)
        }
    }
}

enum WireCoding {
    static func encode<Value: Encodable>(_ value: Value) throws -> Data {
        do {
            return try JSONEncoder().encode(value)
        } catch {
            throw BackendError.invalidConfiguration
        }
    }

    static func decode<Value: Decodable>(_ type: Value.Type, from data: Data) throws -> Value {
        do {
            return try JSONDecoder().decode(type, from: data)
        } catch {
            throw BackendError.invalidResponse
        }
    }

    /// ISO 8601 in UTC, with or without fractional seconds; nil when it does not parse.
    static func date(from text: String) -> Date? {
        if let date = try? Date(text, strategy: .iso8601) {
            return date
        }
        return try? Date(text, strategy: Date.ISO8601FormatStyle(includingFractionalSeconds: true))
    }
}

extension BackendUser {
    init(_ wire: Wire.UserResponse) {
        self.init(
            id: wire.id,
            email: wire.email,
            createdAt: wire.createdAt?.value,
            firstLoginAt: wire.firstLoginAt?.value,
            trialEndsAt: wire.trialEndsAt?.value
        )
    }
}

extension ServerTimeObservation {
    /// The observation for a response that arrived at `receivedAt`; nil without a usable `serverTime`.
    init?(_ serverTime: Wire.LenientDate?, receivedAt: Date) {
        guard let value = serverTime?.value else { return nil }
        self.init(serverTime: value, receivedAt: receivedAt)
    }
}

extension EmailCodeDelivery {
    /// Missing or out-of-range values fall back to the documented defaults.
    init(_ wire: Wire.EmailStartResponse) {
        self.init(
            resendAfterSeconds: wire.resendAfterSeconds.map { min(max($0, 0), 3_600) } ?? 60,
            expiresInSeconds: wire.expiresInSeconds.map { min(max($0, 0), 86_400) } ?? 600,
            codeLength: wire.codeLength.flatMap { (4...10).contains($0) ? $0 : nil } ?? 6
        )
    }
}

extension StoredSession {
    /// Expiry times are computed from `receivedAt`, the local time the response arrived.
    init(_ wire: Wire.SessionResponse, receivedAt: Date) throws {
        guard !wire.accessToken.isEmpty, !wire.refreshToken.isEmpty, !wire.user.id.isEmpty else {
            throw BackendError.invalidResponse
        }
        self.init(
            accessToken: wire.accessToken,
            refreshToken: wire.refreshToken,
            accessTokenExpiresAt: receivedAt.addingTimeInterval(TimeInterval(max(wire.accessTokenExpiresIn, 0))),
            refreshTokenExpiresAt: receivedAt.addingTimeInterval(TimeInterval(max(wire.refreshTokenExpiresIn, 0))),
            user: BackendUser(wire.user),
            serverTime: ServerTimeObservation(wire.serverTime, receivedAt: receivedAt)
        )
    }
}
