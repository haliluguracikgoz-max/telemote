import Foundation
import Synchronization
import Transport
import TransportTesting

@testable import BackendClient

/// Shared values and builders for the BackendClient tests.
enum Fixture {
    /// The client's clock in every test.
    static let now = Date(timeIntervalSince1970: 1_800_000_000)
    /// `2026-12-13T10:00:00Z`: the account was created at its first sign-in.
    static let createdAt = Date(timeIntervalSince1970: 1_797_156_000)
    /// `2026-12-14T10:00:00Z`: the free window ends 24 hours later.
    static let trialEndsAt = createdAt.addingTimeInterval(86_400)
    /// `2027-01-15T08:00:05Z`: the server clock in fake responses runs 5 s ahead of `now`.
    static let serverTime = now.addingTimeInterval(5)
    /// What the client records from a fake response's `serverTime`.
    static let observation = ServerTimeObservation(serverTime: serverTime, receivedAt: now)
    static let user = BackendUser(
        id: "user-1",
        email: "user@example.com",
        createdAt: createdAt,
        firstLoginAt: createdAt,
        trialEndsAt: trialEndsAt
    )
    /// `user` as the server sends it, with a field the client does not know.
    static let userJSON = """
        {"id":"user-1","email":"user@example.com","createdAt":"2026-12-13T10:00:00Z",\
        "firstLoginAt":"2026-12-13T10:00:00Z","trialEndsAt":"2026-12-14T10:00:00Z","plan":"ignored"}
        """

    static func url(_ text: String) -> URL {
        guard let url = URL(string: text) else { preconditionFailure("invalid test URL") }
        return url
    }

    static func client(
        http: FakeHTTPClient,
        store: InMemoryTokenStore = InMemoryTokenStore(),
        baseURL: String = "https://api.example.test"
    ) -> BackendClient {
        BackendClient(
            configuration: BackendConfiguration(baseURL: url(baseURL), appVersion: "1.2.3", build: "45"),
            http: http,
            tokenStore: store,
            now: { Fixture.now }
        )
    }

    /// A stored session whose access token is still valid for ten minutes.
    static func session(
        access: String = "access-1",
        refresh: String = "refresh-1",
        accessExpiresAt: Date = now.addingTimeInterval(600),
        refreshExpiresAt: Date = now.addingTimeInterval(86_400),
        user: BackendUser = Fixture.user,
        serverTime: ServerTimeObservation? = nil
    ) -> StoredSession {
        StoredSession(
            accessToken: access,
            refreshToken: refresh,
            accessTokenExpiresAt: accessExpiresAt,
            refreshTokenExpiresAt: refreshExpiresAt,
            user: user,
            serverTime: serverTime
        )
    }

    /// A `200` session response (`/verify`, `/refresh`).
    static func sessionResponse(access: String, refresh: String, isNewUser: Bool = false) -> HTTPResponse {
        let json = """
            {"accessToken":"\(access)","accessTokenExpiresIn":900,"refreshToken":"\(refresh)",\
            "refreshTokenExpiresIn":7776000,"user":\(userJSON),"isNewUser":\(isNewUser),\
            "serverTime":"2027-01-15T08:00:05Z"}
            """
        return HTTPResponse(status: 200, headers: ["content-type": "application/json"], body: Data(json.utf8))
    }

    /// A `200` `GET /v1/me` response.
    static func meResponse() -> HTTPResponse {
        let json = #"{"user":"# + userJSON + #","serverTime":"2027-01-15T08:00:05Z"}"#
        return HTTPResponse(status: 200, body: Data(json.utf8))
    }

    /// An error response in the documented envelope.
    static func errorResponse(
        _ status: Int,
        _ code: String,
        details: String? = nil,
        headers: [String: String] = [:]
    ) -> HTTPResponse {
        var json = #"{"error":{"code":""# + code + #"","message":"English text for logs""#
        if let details {
            json += #","details":"# + details
        }
        json += "}}"
        return HTTPResponse(status: status, headers: headers, body: Data(json.utf8))
    }
}

/// Requests a fake server saw, by path.
extension FakeHTTPClient {
    func sentRequests(to path: String) -> [HTTPRequest] {
        requests.filter { $0.url.path == path }
    }
}

/// A thread-safe counter for fake handlers.
final class Counter: Sendable {
    private let storage = Mutex(0)

    var value: Int { storage.withLock { $0 } }

    func increment() {
        storage.withLock { $0 += 1 }
    }
}

/// Holds fake responses until the test opens it.
actor Gate {
    private var isOpen = false
    private var waiters: [CheckedContinuation<Void, Never>] = []

    func wait() async {
        guard !isOpen else { return }
        await withCheckedContinuation { continuation in
            waiters.append(continuation)
        }
    }

    func open() {
        isOpen = true
        for waiter in waiters {
            waiter.resume()
        }
        waiters.removeAll()
    }
}

/// Polls `condition` until it holds or `timeout` passes; returns whether it held.
func waitUntil(timeout: Duration = .seconds(5), _ condition: @Sendable () -> Bool) async -> Bool {
    let clock = ContinuousClock()
    let deadline = clock.now.advanced(by: timeout)
    while !condition() {
        guard clock.now < deadline else { return false }
        try? await Task.sleep(for: .milliseconds(2))
    }
    return true
}
