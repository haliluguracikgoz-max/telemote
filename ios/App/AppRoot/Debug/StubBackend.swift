#if DEBUG
import Foundation
import Transport

/// An in-process stand-in for the Telemote backend (`docs/API.md`) for UI tests and previews.
/// It exists only in DEBUG builds and only runs when a launch argument selects it
/// (`LaunchOptions.usesStubBackend`); Release builds do not contain this type. Any address signs in
/// with `StubBackend.code`; no email is sent and nothing leaves the device.
actor StubBackend: HTTPClient {
    /// The sign-in code the stub accepts for every address. Not a secret: test data.
    static let code = "123456"
    /// A base URL that can never resolve (`.invalid` is reserved), so nothing reaches a network.
    static let baseURL = URL(string: "https://stub.telemote.invalid")

    struct Behavior: Hashable, Sendable {
        /// Delay before each response, so screens show their progress state.
        var latency: Duration = .zero
        /// `POST /v1/auth/email/start` answers `503 email_unavailable`.
        var emailUnavailable = false
        /// Kill switches turned on in `GET /v1/config` (`TVProtocol` raw values).
        var killSwitches: Set<String> = []
    }

    typealias Tokens = (accessToken: String, refreshToken: String)

    fileprivate struct User {
        var id: String
        var email: String
        var createdAt: Date
    }

    private let behavior: Behavior
    private let now: @Sendable () -> Date
    private var users: [String: User] = [:]
    /// Failed attempts of the pending code, by email.
    private var pendingCodes: [String: Int] = [:]
    /// Live tokens, mapped to the user's email.
    private var accessTokens: [String: String] = [:]
    private var refreshTokens: [String: String] = [:]
    private var tokenCounter = 0

    init(behavior: Behavior = Behavior(), now: @escaping @Sendable () -> Date = { Date() }) {
        self.behavior = behavior
        self.now = now
    }

    /// Signs `email` in without the email round trip (the `--signed-in` launch argument seeds the
    /// token store with the result).
    func seedSession(email: String) -> Tokens {
        let user = account(for: email)
        return issueTokens(for: user.email)
    }

    func send(_ request: HTTPRequest) async throws -> HTTPResponse {
        if behavior.latency > .zero {
            try await Task.sleep(for: behavior.latency)
        }
        switch (request.method, request.url.path(percentEncoded: false)) {
        case (.post, "/v1/auth/email/start"):
            return start(request)
        case (.post, "/v1/auth/email/verify"):
            return verify(request)
        case (.post, "/v1/auth/refresh"):
            return refresh(request)
        case (.post, "/v1/auth/logout"):
            return logout(request)
        case (.get, "/v1/me"):
            return me(request)
        case (.delete, "/v1/me"):
            return deleteMe(request)
        case (.get, "/v1/config"):
            return config(request)
        case (.get, "/health"):
            return Self.json(200, ["status": "ok", "version": "stub"])
        default:
            return Self.failure(404, "not_found")
        }
    }

    // MARK: - Auth

    private func start(_ request: HTTPRequest) -> HTTPResponse {
        guard let body = Self.object(request.body) else { return Self.failure(400, "invalid_request") }
        guard let email = Self.normalizedEmail(body["email"]) else { return Self.failure(400, "invalid_email") }
        if behavior.emailUnavailable {
            return Self.failure(503, "email_unavailable")
        }
        pendingCodes[email] = 0
        return Self.json(202, ["resendAfterSeconds": 60, "expiresInSeconds": 600, "codeLength": 6])
    }

    private func verify(_ request: HTTPRequest) -> HTTPResponse {
        guard let body = Self.object(request.body) else { return Self.failure(400, "invalid_request") }
        guard let email = Self.normalizedEmail(body["email"]) else { return Self.failure(400, "invalid_email") }
        guard let rawCode = body["code"] as? String else { return Self.failure(400, "invalid_request") }
        guard let failedAttempts = pendingCodes[email] else { return Self.failure(410, "code_expired") }
        guard rawCode.filter({ $0 != " " && $0 != "-" }) == Self.code else {
            let failed = failedAttempts + 1
            if failed >= 5 {
                pendingCodes[email] = nil
                return Self.failure(429, "too_many_attempts")
            }
            pendingCodes[email] = failed
            return Self.failure(400, "invalid_code", details: ["attemptsRemaining": 5 - failed])
        }
        pendingCodes[email] = nil
        let isNewUser = users[email] == nil
        let user = account(for: email)
        return Self.session(user, tokens: issueTokens(for: email), isNewUser: isNewUser)
    }

    private func refresh(_ request: HTTPRequest) -> HTTPResponse {
        guard let token = Self.object(request.body)?["refreshToken"] as? String else {
            return Self.failure(400, "invalid_request")
        }
        guard let email = refreshTokens.removeValue(forKey: token), let account = users[email] else {
            return Self.failure(401, "invalid_refresh_token")
        }
        return Self.session(account, tokens: issueTokens(for: email), isNewUser: false)
    }

    private func logout(_ request: HTTPRequest) -> HTTPResponse {
        guard let email = authenticatedEmail(request) else { return Self.failure(401, "unauthorized") }
        revokeTokens(of: email)
        return HTTPResponse(status: 204)
    }

    private func me(_ request: HTTPRequest) -> HTTPResponse {
        guard let email = authenticatedEmail(request), let account = users[email] else {
            return Self.failure(401, "unauthorized")
        }
        return Self.json(200, ["user": Self.userObject(account)])
    }

    private func deleteMe(_ request: HTTPRequest) -> HTTPResponse {
        guard let email = authenticatedEmail(request) else { return Self.failure(401, "unauthorized") }
        revokeTokens(of: email)
        users[email] = nil
        pendingCodes[email] = nil
        return HTTPResponse(status: 204)
    }

    // MARK: - Config

    private func config(_ request: HTTPRequest) -> HTTPResponse {
        var killSwitches: [String: Bool] = [:]
        for name in ["samsung", "lg", "roku", "androidtv", "firetv", "vizio", "sony", "philips", "dlna"] {
            killSwitches[name] = behavior.killSwitches.contains(name)
        }
        let document: [String: Any] = [
            "minimumAppVersion": "0.1.0",
            "freeTier": ["maxTVs": 1],
            "paywall": ["placement": "after_first_session", "variant": "default"],
            "killSwitches": killSwitches,
            "features": ["aiAssistant": true, "casting": true, "mirroring": true],
        ]
        let body = Self.encode(document)
        let etag = "\"stub-\(behavior.killSwitches.sorted().joined(separator: "-"))\""
        if Self.header("if-none-match", in: request) == etag {
            return HTTPResponse(status: 304, headers: ["etag": etag, "cache-control": "no-cache"])
        }
        let headers = ["content-type": "application/json", "etag": etag, "cache-control": "no-cache"]
        return HTTPResponse(status: 200, headers: headers, body: body)
    }

    // MARK: - State

    private func account(for email: String) -> User {
        if let existing = users[email] {
            return existing
        }
        let created = User(id: UUID().uuidString.lowercased(), email: email, createdAt: now())
        users[email] = created
        return created
    }

    private func issueTokens(for email: String) -> Tokens {
        tokenCounter += 1
        let access = "stub-access-\(tokenCounter)"
        let refresh = "stub-refresh-\(tokenCounter)"
        accessTokens[access] = email
        refreshTokens[refresh] = email
        return (access, refresh)
    }

    private func revokeTokens(of email: String) {
        accessTokens = accessTokens.filter { $0.value != email }
        refreshTokens = refreshTokens.filter { $0.value != email }
    }

    private func authenticatedEmail(_ request: HTTPRequest) -> String? {
        guard let authorization = Self.header("authorization", in: request), authorization.hasPrefix("Bearer ")
        else { return nil }
        return accessTokens[String(authorization.dropFirst("Bearer ".count))]
    }
}

// MARK: - JSON

extension StubBackend {
    fileprivate static func session(_ user: User, tokens: Tokens, isNewUser: Bool) -> HTTPResponse {
        let object: [String: Any] = [
            "accessToken": tokens.accessToken,
            "accessTokenExpiresIn": 900,
            "refreshToken": tokens.refreshToken,
            "refreshTokenExpiresIn": 7_776_000,
            "user": userObject(user),
            "isNewUser": isNewUser,
        ]
        return json(200, object)
    }

    fileprivate static func userObject(_ user: User) -> [String: Any] {
        ["id": user.id, "email": user.email, "createdAt": user.createdAt.formatted(.iso8601)]
    }

    /// The address trimmed and lower-cased, or nil when it is not plausibly an email address.
    static func normalizedEmail(_ value: Any?) -> String? {
        guard let text = value as? String else { return nil }
        let email = text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let parts = email.split(separator: "@", omittingEmptySubsequences: false)
        guard email.count <= 254, parts.count == 2, !parts[0].isEmpty, parts[1].contains("."),
            !parts[1].hasPrefix("."), !parts[1].hasSuffix("."), !email.contains(where: \.isWhitespace)
        else { return nil }
        return email
    }

    fileprivate static func header(_ name: String, in request: HTTPRequest) -> String? {
        request.headers.first { $0.key.lowercased() == name }?.value
    }

    fileprivate static func object(_ body: Data?) -> [String: Any]? {
        guard let body, let value = try? JSONSerialization.jsonObject(with: body) else { return nil }
        return value as? [String: Any]
    }

    fileprivate static func encode(_ object: [String: Any]) -> Data {
        (try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys])) ?? Data()
    }

    fileprivate static func json(_ status: Int, _ object: [String: Any]) -> HTTPResponse {
        HTTPResponse(status: status, headers: ["content-type": "application/json"], body: encode(object))
    }

    fileprivate static func failure(_ status: Int, _ code: String, details: [String: Any]? = nil) -> HTTPResponse {
        var payload: [String: Any] = ["code": code, "message": "stub: \(code)"]
        if let details {
            payload["details"] = details
        }
        var headers = ["content-type": "application/json"]
        if status == 429 {
            headers["retry-after"] = "60"
        }
        return HTTPResponse(status: status, headers: headers, body: encode(["error": payload]))
    }
}
#endif
