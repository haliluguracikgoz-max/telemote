import Foundation
import Testing
import Transport
import TransportTesting

@testable import BackendClient

@Suite struct SessionTests {
    @Test func storedUserReadsTheStoreWithoutNetwork() throws {
        let http = FakeHTTPClient { _ in HTTPResponse(status: 500) }
        #expect(Fixture.client(http: http, store: InMemoryTokenStore(Fixture.session())).storedUser() == Fixture.user)
        #expect(Fixture.client(http: http).storedUser() == nil)
        let stale = Fixture.session(refreshExpiresAt: Fixture.now.addingTimeInterval(-1))
        #expect(Fixture.client(http: http, store: InMemoryTokenStore(stale)).storedUser() == nil)
        #expect(http.requests.isEmpty)
    }

    @Test func callsWithoutASessionThrowNotSignedIn() async throws {
        let http = FakeHTTPClient { _ in HTTPResponse(status: 204) }
        let client = Fixture.client(http: http)
        await #expect(throws: BackendError.notSignedIn) {
            try await client.currentUser()
        }
        await #expect(throws: BackendError.notSignedIn) {
            try await client.deleteAccount()
        }
        await #expect(throws: BackendError.notSignedIn) {
            try await client.refreshSession()
        }
        #expect(http.requests.isEmpty)
    }

    @Test func currentUserSendsTheAccessToken() async throws {
        let http = FakeHTTPClient { _ in Fixture.meResponse() }
        let client = Fixture.client(http: http, store: InMemoryTokenStore(Fixture.session()))

        let user = try await client.currentUser()

        #expect(user == Fixture.user)
        let request = try #require(http.requests.first)
        #expect(request.method == .get)
        #expect(request.url.absoluteString == "https://api.example.test/v1/me")
        #expect(request.headers["Authorization"] == "Bearer access-1")
        #expect(request.body == nil)
    }

    @Test func currentUserRecordsTheUserAndTheServerClock() async throws {
        let http = FakeHTTPClient { _ in Fixture.meResponse() }
        let olderUser = BackendUser(id: "user-1", email: "user@example.com")
        let store = InMemoryTokenStore(Fixture.session(user: olderUser))
        let client = Fixture.client(http: http, store: store)
        let changes = await client.sessionChanges()

        _ = try await client.currentUser()

        let stored = try #require(try store.load())
        #expect(stored.user == Fixture.user)
        #expect(stored.serverTime == Fixture.observation)
        #expect(stored.accessToken == "access-1")
        #expect(client.storedServerTime() == Fixture.observation)
        var iterator = changes.makeAsyncIterator()
        let change = await iterator.next()
        #expect(change == .synced(Fixture.user, Fixture.observation))
    }

    @Test func signOutClearsTheSessionAndRevokesItOnTheServer() async throws {
        let http = FakeHTTPClient { _ in HTTPResponse(status: 204) }
        let store = InMemoryTokenStore(Fixture.session())
        let client = Fixture.client(http: http, store: store)
        let changes = await client.sessionChanges()

        await client.signOut()

        #expect(try store.load() == nil)
        let request = try #require(http.requests.first)
        #expect(request.method == .post)
        #expect(request.url.path == "/v1/auth/logout")
        #expect(request.headers["Authorization"] == "Bearer access-1")
        var iterator = changes.makeAsyncIterator()
        let change = await iterator.next()
        #expect(change == .signedOut(.userInitiated))
    }

    @Test func signOutWithAnExpiredAccessTokenRefreshesOnceToRevoke() async throws {
        let http = FakeHTTPClient { request in
            let authorization = request.headers["Authorization"] ?? ""
            switch (request.url.path, authorization) {
            case ("/v1/auth/refresh", _):
                return Fixture.sessionResponse(access: "access-2", refresh: "refresh-2")
            case ("/v1/auth/logout", "Bearer access-2"):
                return HTTPResponse(status: 204)
            default:
                return Fixture.errorResponse(401, "unauthorized")
            }
        }
        let store = InMemoryTokenStore(Fixture.session())
        let client = Fixture.client(http: http, store: store)

        await client.signOut()

        #expect(http.requests.map(\.url.path) == ["/v1/auth/logout", "/v1/auth/refresh", "/v1/auth/logout"])
        #expect(http.requests.last?.headers["Authorization"] == "Bearer access-2")
        #expect(try store.load() == nil)
    }

    @Test func signOutOfflineStillClearsTheSession() async throws {
        let http = FakeHTTPClient { _ in throw TransportError.connectionFailed }
        let store = InMemoryTokenStore(Fixture.session())
        let client = Fixture.client(http: http, store: store)

        await client.signOut()

        #expect(try store.load() == nil)
        #expect(client.storedUser() == nil)
    }

    @Test func deleteAccountClearsTheSession() async throws {
        let http = FakeHTTPClient { _ in HTTPResponse(status: 204) }
        let store = InMemoryTokenStore(Fixture.session())
        let client = Fixture.client(http: http, store: store)
        let changes = await client.sessionChanges()

        try await client.deleteAccount()

        let request = try #require(http.requests.first)
        #expect(request.method == .delete)
        #expect(request.url.path == "/v1/me")
        #expect(request.headers["Authorization"] == "Bearer access-1")
        #expect(try store.load() == nil)
        var iterator = changes.makeAsyncIterator()
        let change = await iterator.next()
        #expect(change == .signedOut(.accountDeleted))
    }

    @Test func aFailedDeletionKeepsTheSession() async throws {
        let http = FakeHTTPClient { _ in Fixture.errorResponse(500, "internal_error") }
        let store = InMemoryTokenStore(Fixture.session())
        let client = Fixture.client(http: http, store: store)

        await #expect(throws: BackendError.server(status: 500)) {
            try await client.deleteAccount()
        }

        #expect(try store.load() == Fixture.session())
    }

    @Test func endpointsKeepTheBasePath() async throws {
        let http = FakeHTTPClient { _ in Fixture.meResponse() }
        let store = InMemoryTokenStore(Fixture.session())
        let client = Fixture.client(http: http, store: store, baseURL: "https://api.example.test/prefix/")

        _ = try await client.currentUser()

        #expect(http.requests.first?.url.absoluteString == "https://api.example.test/prefix/v1/me")
    }

    @Test func descriptionsNeverContainSecrets() {
        let session = Fixture.session(access: "secret-access", refresh: "secret-refresh")
        var dumped = ""
        dump(session, to: &dumped)
        for text in [String(describing: session), String(reflecting: session), dumped, "\(session.user)"] {
            #expect(!text.contains("secret-access"))
            #expect(!text.contains("secret-refresh"))
            #expect(!text.contains("user@example.com"))
        }
    }

    @Test func storedSessionsRoundTripThroughTheirCoding() throws {
        let session = Fixture.session(serverTime: Fixture.observation)
        #expect(try StoredSessionCoding.decode(StoredSessionCoding.encode(session)) == session)
    }

    @Test func sessionsStoredBeforeTheFreeWindowStillDecode() throws {
        let json = """
            {"accessToken":"a","accessTokenExpiresAt":1800000600,"refreshToken":"r",\
            "refreshTokenExpiresAt":1800086400,\
            "user":{"createdAt":1797156000,"email":"user@example.com","id":"user-1"}}
            """
        let session = try StoredSessionCoding.decode(Data(json.utf8))
        #expect(session.user == BackendUser(id: "user-1", email: "user@example.com", createdAt: Fixture.createdAt))
        #expect(session.serverTime == nil)
    }
}
