import Foundation
import Transport

/// The Telemote backend (docs/API.md) over an injected `HTTPClient`, always with system trust.
///
/// - Sign-in: `startEmailSignIn` emails a code; `verifyEmailCode` trades it for a session.
/// - The session (both tokens and the user) is kept by a `TokenStore` (the Keychain in the app)
///   and cached in memory. `storedUser()` reads it synchronously, for a fast cold start.
/// - Authenticated calls refresh the access token first when it is (nearly) expired, and once
///   more when the server answers 401. Concurrent calls share one refresh, and the rotated
///   refresh token is stored before the new access token is used.
/// - When the server rejects the refresh token, the session is cleared and `sessionChanges()`
///   reports `.signedOut(.sessionExpired)`. Offline and server errors keep the session.
/// - Every response that carries the user (verify, refresh, `GET /v1/me`) updates the stored user,
///   free window included, and the server clock observation, and is reported as `.synced`.
/// - Emails, codes and tokens are never logged and never persisted outside the token store.
public actor BackendClient {
    /// Larger responses are rejected (defensive parsing).
    static let maximumResponseBytes = 256 * 1024
    /// An access token closer than this to its expiry is refreshed before it is used.
    static let expiryLeeway: TimeInterval = 30

    public nonisolated let configuration: BackendConfiguration
    private nonisolated let http: any HTTPClient
    private nonisolated let tokenStore: any TokenStore
    private nonisolated let now: @Sendable () -> Date

    /// The session in memory, loaded lazily from `tokenStore`.
    private var session: StoredSession?
    private var hasLoadedSession = false
    /// Bumped whenever a session starts or ends, so a refresh that finishes after a sign-out (or
    /// a new sign-in) is dropped instead of reviving the old session.
    private var sessionGeneration = 0
    /// The one refresh in flight; concurrent callers await it.
    private var refreshTask: Task<StoredSession, any Error>?
    private var observers: [UUID: AsyncStream<SessionChange>.Continuation] = [:]

    public init(
        configuration: BackendConfiguration,
        http: any HTTPClient,
        tokenStore: any TokenStore,
        now: @escaping @Sendable () -> Date = { Date() }
    ) {
        self.configuration = configuration
        self.http = http
        self.tokenStore = tokenStore
        self.now = now
    }

    // MARK: - Sign-in

    /// Emails a sign-in code (`POST /v1/auth/email/start`). `locale` picks the email's language
    /// (`en|fr|es|tr|ar`; regional tags such as `tr-TR` work; anything else gets English).
    public func startEmailSignIn(email: String, locale: String?) async throws -> EmailCodeDelivery {
        let body = try WireCoding.encode(Wire.EmailStartRequest(email: Self.trimmed(email), locale: locale))
        let response = try await send(.post, "/v1/auth/email/start", body: body)
        guard Self.isSuccess(response) else { throw Self.error(for: response) }
        let wire = try WireCoding.decode(Wire.EmailStartResponse.self, from: response.body)
        return EmailCodeDelivery(wire)
    }

    /// Trades the emailed code for a session (`POST /v1/auth/email/verify`). The session is
    /// stored, and `.signedIn` reported, before this returns.
    public func verifyEmailCode(email: String, code: String) async throws -> SignInResult {
        let client = Wire.ClientInfo(
            platform: configuration.platform,
            appVersion: configuration.appVersion,
            build: configuration.build
        )
        let body = try WireCoding.encode(Wire.VerifyRequest(email: Self.trimmed(email), code: code, client: client))
        let response = try await send(.post, "/v1/auth/email/verify", body: body)
        guard Self.isSuccess(response) else { throw Self.error(for: response) }
        let wire = try WireCoding.decode(Wire.SessionResponse.self, from: response.body)
        let newSession = try StoredSession(wire, receivedAt: now())
        begin(newSession)
        return SignInResult(user: newSession.user, isNewUser: wire.isNewUser ?? false)
    }

    // MARK: - Session

    /// The stored session's user, read synchronously from the token store without network
    /// access, so the app can open signed in at launch. Nil when there is no session or its
    /// refresh token has expired.
    public nonisolated func storedUser() -> BackendUser? {
        guard let stored = try? tokenStore.load(), stored.refreshTokenExpiresAt > now() else { return nil }
        return stored.user
    }

    /// The server clock as the last response for the stored session reported it, read
    /// synchronously like `storedUser()` (for the free window at launch, offline). Nil when there
    /// is no session or no observation yet.
    public nonisolated func storedServerTime() -> ServerTimeObservation? {
        (try? tokenStore.load())?.serverTime
    }

    /// Refreshes the session now and returns its user (at launch, in the background). When the
    /// server rejects the session it is cleared and `.sessionExpired` is thrown.
    public func refreshSession() async throws -> BackendUser {
        let current = try loadedSession()
        return try await refreshed(replacing: current.accessToken).user
    }

    /// The signed-in user as the server knows it (`GET /v1/me`); also updates the stored user and
    /// the server clock observation (`.synced`).
    public func currentUser() async throws -> BackendUser {
        let generation = sessionGeneration
        let response = try await sendAuthorized(.get, "/v1/me")
        guard Self.isSuccess(response) else { throw Self.error(for: response) }
        let wire = try WireCoding.decode(Wire.MeResponse.self, from: response.body)
        let user = BackendUser(wire.user)
        // A sign-out or another sign-in while the request was in flight makes it stale.
        if generation == sessionGeneration {
            recordSync(user, ServerTimeObservation(wire.serverTime, receivedAt: now()))
        }
        return user
    }

    /// Signs out. The local session is cleared first (`.signedOut(.userInitiated)`), then the
    /// server session is revoked when the server is reachable; failures there are ignored.
    public func signOut() async {
        guard let ended = try? loadedSession() else { return }
        end(.userInitiated)
        await revokeOnServer(ended)
    }

    /// Deletes the account and all its server data (`DELETE /v1/me`), then clears the local
    /// session (`.signedOut(.accountDeleted)`). When this throws, the session is kept (except
    /// for `.sessionExpired`).
    public func deleteAccount() async throws {
        let response = try await sendAuthorized(.delete, "/v1/me")
        guard Self.isSuccess(response) else { throw Self.error(for: response) }
        end(.accountDeleted)
    }

    /// Session starts and ends as they happen. Every call returns an independent stream.
    public func sessionChanges() -> AsyncStream<SessionChange> {
        let (stream, continuation) = AsyncStream.makeStream(
            of: SessionChange.self,
            bufferingPolicy: .bufferingNewest(16)
        )
        let id = UUID()
        observers[id] = continuation
        continuation.onTermination = { [weak self] _ in
            guard let self else { return }
            Task { await self.removeObserver(id) }
        }
        return stream
    }

    // MARK: - Remote config

    /// The remote configuration (`GET /v1/config`, unauthenticated). Pass the last snapshot to
    /// revalidate it by its ETag: when it is unchanged (`304`), `previous` is returned.
    public func remoteConfig(previous: RemoteConfigSnapshot? = nil) async throws -> RemoteConfigSnapshot {
        var headers: [String: String] = [:]
        if let etag = previous?.etag {
            headers["If-None-Match"] = etag
        }
        let query = [
            URLQueryItem(name: "platform", value: configuration.platform),
            URLQueryItem(name: "appVersion", value: configuration.appVersion),
        ]
        let response = try await send(.get, "/v1/config", query: query, headers: headers)
        if response.status == 304, let previous {
            return previous
        }
        guard response.status == 200 else { throw Self.error(for: response) }
        let config = try WireCoding.decode(RemoteConfig.self, from: response.body)
        return RemoteConfigSnapshot(config: config, etag: Self.header("etag", in: response))
    }
}

// MARK: - Session state, refresh and requests

extension BackendClient {
    private func loadedSession() throws -> StoredSession {
        if !hasLoadedSession {
            do {
                session = try tokenStore.load()
                hasLoadedSession = true
            } catch {
                // The Keychain is unavailable (for example before the first unlock): retry later.
                throw BackendError.notSignedIn
            }
        }
        guard let session else { throw BackendError.notSignedIn }
        return session
    }

    private func begin(_ newSession: StoredSession) {
        sessionGeneration += 1
        session = newSession
        hasLoadedSession = true
        try? tokenStore.save(newSession)
        broadcast(.signedIn(newSession.user))
        if let serverTime = newSession.serverTime {
            broadcast(.synced(newSession.user, serverTime))
        }
    }

    private func end(_ reason: SignOutReason) {
        let hadSession = (try? loadedSession()) != nil
        sessionGeneration += 1
        session = nil
        hasLoadedSession = true
        try? tokenStore.clear()
        if hadSession {
            broadcast(.signedOut(reason))
        }
    }

    /// Stores what a `GET /v1/me` response says about the current session and reports it.
    private func recordSync(_ user: BackendUser, _ serverTime: ServerTimeObservation?) {
        guard var current = session, current.user.id == user.id else { return }
        current.user = user
        current.serverTime = serverTime ?? current.serverTime
        if current != session {
            session = current
            try? tokenStore.save(current)
        }
        if let serverTime {
            broadcast(.synced(user, serverTime))
        }
    }

    private func broadcast(_ change: SessionChange) {
        for continuation in observers.values {
            continuation.yield(change)
        }
    }

    private func removeObserver(_ id: UUID) {
        observers[id] = nil
    }

    // MARK: - Refresh

    /// A session whose access token is not about to expire, refreshed first when needed.
    private func usableSession() async throws -> StoredSession {
        let current = try loadedSession()
        guard current.accessTokenExpiresAt.timeIntervalSince(now()) <= Self.expiryLeeway else { return current }
        return try await refreshed(replacing: current.accessToken)
    }

    /// The session after a refresh that replaces `staleAccessToken`. Concurrent callers share one
    /// refresh; a caller whose token was already replaced gets the current session at once.
    private func refreshed(replacing staleAccessToken: String) async throws -> StoredSession {
        let current = try loadedSession()
        if current.accessToken != staleAccessToken {
            return current
        }
        if let refreshTask {
            return try await refreshTask.value
        }
        let generation = sessionGeneration
        let task = Task { try await self.performRefresh(current, generation: generation) }
        refreshTask = task
        defer { refreshTask = nil }
        return try await task.value
    }

    private func performRefresh(_ stale: StoredSession, generation: Int) async throws -> StoredSession {
        let body = try WireCoding.encode(Wire.RefreshRequest(refreshToken: stale.refreshToken))
        let response = try await send(.post, "/v1/auth/refresh", body: body)
        // Signed out, or signed in again, while the refresh was in flight: its result is stale.
        guard generation == sessionGeneration else { return try loadedSession() }
        guard Self.isSuccess(response) else {
            guard response.status == 401 else { throw Self.error(for: response) }
            end(.sessionExpired)
            throw BackendError.sessionExpired
        }
        let wire = try WireCoding.decode(Wire.SessionResponse.self, from: response.body)
        var next = try StoredSession(wire, receivedAt: now())
        next.serverTime = next.serverTime ?? stale.serverTime
        // Persist the rotated refresh token before the new access token is used (docs/API.md).
        try? tokenStore.save(next)
        session = next
        if let serverTime = next.serverTime, serverTime != stale.serverTime {
            broadcast(.synced(next.user, serverTime))
        }
        return next
    }

    /// Revokes an ended session on the server: logout with its access token; when that token has
    /// expired, one refresh with its refresh token (never stored) to log out with the new one.
    private func revokeOnServer(_ ended: StoredSession) async {
        let timeout = Duration.seconds(10)
        guard let first = try? await send(.post, "/v1/auth/logout", accessToken: ended.accessToken, timeout: timeout),
            first.status == 401,
            let body = try? WireCoding.encode(Wire.RefreshRequest(refreshToken: ended.refreshToken)),
            let refresh = try? await send(.post, "/v1/auth/refresh", body: body, timeout: timeout),
            Self.isSuccess(refresh),
            let wire = try? WireCoding.decode(Wire.SessionResponse.self, from: refresh.body)
        else { return }
        _ = try? await send(.post, "/v1/auth/logout", accessToken: wire.accessToken, timeout: timeout)
    }

    // MARK: - Requests

    /// Sends with the access token; on 401 refreshes once and retries. A second 401 means the
    /// server ended the session: it is cleared and `.sessionExpired` is thrown.
    func sendAuthorized(
        _ method: HTTPRequest.Method,
        _ path: String,
        body: Data? = nil
    ) async throws -> HTTPResponse {
        let current = try await usableSession()
        let first = try await send(method, path, body: body, accessToken: current.accessToken)
        guard first.status == 401 else { return first }
        let renewed = try await refreshed(replacing: current.accessToken)
        let second = try await send(method, path, body: body, accessToken: renewed.accessToken)
        guard second.status == 401 else { return second }
        if session?.accessToken == renewed.accessToken {
            end(.sessionExpired)
        }
        throw BackendError.sessionExpired
    }

    private func send(
        _ method: HTTPRequest.Method,
        _ path: String,
        query: [URLQueryItem] = [],
        headers extraHeaders: [String: String] = [:],
        body: Data? = nil,
        accessToken: String? = nil,
        timeout: Duration? = nil
    ) async throws -> HTTPResponse {
        var headers = ["Accept": "application/json"]
        if body != nil {
            headers["Content-Type"] = "application/json"
        }
        if let accessToken {
            headers["Authorization"] = "Bearer \(accessToken)"
        }
        headers.merge(extraHeaders) { _, new in new }
        let url = try endpoint(path, query: query)
        let request = HTTPRequest(
            method: method,
            url: url,
            headers: headers,
            body: body,
            timeout: timeout ?? configuration.requestTimeout,
            trust: .system,
            maximumResponseBytes: Self.maximumResponseBytes
        )
        do {
            return try await http.send(request)
        } catch let error as BackendError {
            throw error
        } catch is CancellationError {
            throw BackendError.cancelled
        } catch TransportError.responseTooLarge {
            throw BackendError.invalidResponse
        } catch TransportError.invalidURL {
            throw BackendError.invalidConfiguration
        } catch {
            throw Task.isCancelled ? BackendError.cancelled : BackendError.offline
        }
    }

    private func endpoint(_ path: String, query: [URLQueryItem]) throws -> URL {
        guard var components = URLComponents(url: configuration.baseURL, resolvingAgainstBaseURL: false) else {
            throw BackendError.invalidConfiguration
        }
        var basePath = components.path
        while basePath.hasSuffix("/") {
            basePath.removeLast()
        }
        components.path = basePath + path
        components.queryItems = query.isEmpty ? nil : query
        guard let url = components.url else { throw BackendError.invalidConfiguration }
        return url
    }
}

// MARK: - Responses

extension BackendClient {
    static func isSuccess(_ response: HTTPResponse) -> Bool {
        (200..<300).contains(response.status)
    }

    /// A response header by lower-cased name (`HTTPResponse` lower-cases them; checked anyway).
    static func header(_ name: String, in response: HTTPResponse) -> String? {
        if let value = response.headers[name] {
            return value
        }
        return response.headers.first { $0.key.lowercased() == name }?.value
    }

    /// The typed error for a failed response, chosen by the error `code`, then by the status.
    static func error(for response: HTTPResponse) -> BackendError {
        let envelope = try? JSONDecoder().decode(Wire.ErrorEnvelope.self, from: response.body)
        let details = envelope?.error.details
        switch envelope?.error.code ?? "" {
        case "invalid_email":
            return .invalidEmail
        case "invalid_code":
            return .invalidCode(attemptsRemaining: details?.attemptsRemaining)
        case "code_expired":
            return .codeExpired
        case "too_many_attempts":
            return .tooManyAttempts
        case "email_unavailable":
            return .emailUnavailable
        case "rate_limited":
            return .rateLimited(retryAfterSeconds: retryAfterSeconds(details, response))
        case "invalid_refresh_token", "unauthorized":
            return .sessionExpired
        default:
            break
        }
        switch response.status {
        case 401:
            return .sessionExpired
        case 410:
            return .codeExpired
        case 413:
            return .payloadTooLarge
        case 429:
            return .rateLimited(retryAfterSeconds: retryAfterSeconds(details, response))
        default:
            return .server(status: response.status)
        }
    }

    /// `details.retryAfterSeconds`, else the `Retry-After` header (seconds), else 60; at most a day.
    static func retryAfterSeconds(_ details: Wire.ErrorDetails?, _ response: HTTPResponse) -> Int {
        if let seconds = details?.retryAfterSeconds, seconds >= 1 {
            return min(seconds, 86_400)
        }
        let headerSeconds = header("retry-after", in: response).flatMap { Int($0.trimmingCharacters(in: .whitespaces)) }
        if let seconds = headerSeconds, seconds >= 1 {
            return min(seconds, 86_400)
        }
        return 60
    }

    private static func trimmed(_ email: String) -> String {
        email.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
