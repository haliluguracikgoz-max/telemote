import Foundation
import Testing
import Transport
import TransportTesting

@testable import BackendClient

@Suite struct RefreshTests {
    @Test func concurrentUnauthorizedCallsShareOneRefresh() async throws {
        let gate = Gate()
        let refreshes = Counter()
        let http = FakeHTTPClient { request in
            switch request.url.path {
            case "/v1/me":
                guard request.headers["Authorization"] == "Bearer access-2" else {
                    return Fixture.errorResponse(401, "unauthorized")
                }
                return Fixture.meResponse()
            case "/v1/auth/refresh":
                refreshes.increment()
                await gate.wait()
                return Fixture.sessionResponse(access: "access-2", refresh: "refresh-2")
            default:
                return HTTPResponse(status: 404)
            }
        }
        let store = InMemoryTokenStore(Fixture.session())
        let client = Fixture.client(http: http, store: store)

        let users = try await withThrowingTaskGroup(of: BackendUser.self) { group in
            for _ in 0..<5 {
                group.addTask { try await client.currentUser() }
            }
            // Hold the refresh until every call has seen its 401.
            let piledUp = await waitUntil { http.sentRequests(to: "/v1/me").count == 5 && refreshes.value == 1 }
            await gate.open()
            #expect(piledUp)
            var collected: [BackendUser] = []
            for try await user in group {
                collected.append(user)
            }
            return collected
        }

        #expect(users == Array(repeating: Fixture.user, count: 5))
        #expect(refreshes.value == 1)
        #expect(http.sentRequests(to: "/v1/me").count == 10)
        let stored = try #require(try store.load())
        #expect(stored.accessToken == "access-2")
        #expect(stored.refreshToken == "refresh-2")
        let refreshBody = try #require(http.sentRequests(to: "/v1/auth/refresh").first?.body)
        #expect(refreshBody == Data(#"{"refreshToken":"refresh-1"}"#.utf8))
    }

    @Test func anExpiredAccessTokenIsRefreshedBeforeTheCall() async throws {
        let http = FakeHTTPClient { request in
            switch request.url.path {
            case "/v1/auth/refresh":
                return Fixture.sessionResponse(access: "access-2", refresh: "refresh-2")
            case "/v1/me" where request.headers["Authorization"] == "Bearer access-2":
                return Fixture.meResponse()
            default:
                return Fixture.errorResponse(401, "unauthorized")
            }
        }
        let store = InMemoryTokenStore(Fixture.session(accessExpiresAt: Fixture.now.addingTimeInterval(-1)))
        let client = Fixture.client(http: http, store: store)

        let user = try await client.currentUser()

        #expect(user == Fixture.user)
        #expect(http.requests.map(\.url.path) == ["/v1/auth/refresh", "/v1/me"])
        #expect(try store.load()?.refreshToken == "refresh-2")
    }

    @Test func aRejectedRefreshSignsOut() async throws {
        let http = FakeHTTPClient { request in
            request.url.path == "/v1/auth/refresh"
                ? Fixture.errorResponse(401, "invalid_refresh_token")
                : Fixture.errorResponse(401, "unauthorized")
        }
        let store = InMemoryTokenStore(Fixture.session())
        let client = Fixture.client(http: http, store: store)
        let changes = await client.sessionChanges()

        await #expect(throws: BackendError.sessionExpired) {
            try await client.currentUser()
        }

        #expect(try store.load() == nil)
        #expect(client.storedUser() == nil)
        var iterator = changes.makeAsyncIterator()
        let change = await iterator.next()
        #expect(change == .signedOut(.sessionExpired))
        await #expect(throws: BackendError.notSignedIn) {
            try await client.currentUser()
        }
    }

    @Test func anOfflineRefreshKeepsTheSession() async throws {
        let http = FakeHTTPClient { request in
            guard request.url.path == "/v1/me" else { throw TransportError.connectionFailed }
            return Fixture.errorResponse(401, "unauthorized")
        }
        let store = InMemoryTokenStore(Fixture.session())
        let client = Fixture.client(http: http, store: store)

        await #expect(throws: BackendError.offline) {
            try await client.currentUser()
        }

        #expect(try store.load() == Fixture.session())
    }

    @Test func aSecondUnauthorizedAnswerEndsTheSession() async throws {
        let http = FakeHTTPClient { request in
            request.url.path == "/v1/auth/refresh"
                ? Fixture.sessionResponse(access: "access-2", refresh: "refresh-2")
                : Fixture.errorResponse(401, "unauthorized")
        }
        let store = InMemoryTokenStore(Fixture.session())
        let client = Fixture.client(http: http, store: store)

        await #expect(throws: BackendError.sessionExpired) {
            try await client.currentUser()
        }

        #expect(try store.load() == nil)
    }

    @Test func refreshSessionRotatesTheStoredTokens() async throws {
        let http = FakeHTTPClient { _ in Fixture.sessionResponse(access: "access-2", refresh: "refresh-2") }
        let store = InMemoryTokenStore(Fixture.session())
        let client = Fixture.client(http: http, store: store)

        let changes = await client.sessionChanges()

        let user = try await client.refreshSession()

        #expect(user == Fixture.user)
        let stored = try #require(try store.load())
        #expect(stored.refreshToken == "refresh-2")
        #expect(stored.serverTime == Fixture.observation)
        #expect(http.requests.first?.headers["Authorization"] == nil)
        var iterator = changes.makeAsyncIterator()
        let change = await iterator.next()
        #expect(change == .synced(Fixture.user, Fixture.observation))
    }

    @Test func aRefreshWithoutServerTimeKeepsTheLastObservation() async throws {
        let json = """
            {"accessToken":"access-2","accessTokenExpiresIn":900,"refreshToken":"refresh-2",\
            "refreshTokenExpiresIn":60,"user":\(Fixture.userJSON)}
            """
        let http = FakeHTTPClient { _ in HTTPResponse(status: 200, body: Data(json.utf8)) }
        let earlier = ServerTimeObservation(serverTime: Fixture.now, receivedAt: Fixture.now.addingTimeInterval(-60))
        let store = InMemoryTokenStore(Fixture.session(serverTime: earlier))
        let client = Fixture.client(http: http, store: store)

        _ = try await client.refreshSession()

        let stored = try #require(try store.load())
        #expect(stored.refreshToken == "refresh-2")
        #expect(stored.serverTime == earlier)
    }

    @Test func aRefreshThatFinishesAfterSignOutIsDropped() async throws {
        let gate = Gate()
        let http = FakeHTTPClient { request in
            switch request.url.path {
            case "/v1/auth/refresh":
                await gate.wait()
                return Fixture.sessionResponse(access: "access-2", refresh: "refresh-2")
            default:
                return HTTPResponse(status: 204)
            }
        }
        let store = InMemoryTokenStore(Fixture.session())
        let client = Fixture.client(http: http, store: store)

        let refresh = Task { try await client.refreshSession() }
        let started = await waitUntil { !http.sentRequests(to: "/v1/auth/refresh").isEmpty }
        await client.signOut()
        await gate.open()
        let outcome = await refresh.result

        #expect(started)
        #expect(throws: BackendError.notSignedIn) { try outcome.get() }
        #expect(try store.load() == nil)
        #expect(client.storedUser() == nil)
    }
}
