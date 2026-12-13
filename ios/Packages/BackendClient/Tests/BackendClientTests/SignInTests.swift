import Foundation
import Testing
import Transport
import TransportTesting

@testable import BackendClient

@Suite struct SignInTests {
    private struct StartBody: Decodable, Equatable {
        let email: String
        let locale: String?
    }

    private struct VerifyBody: Decodable {
        let email: String
        let code: String
        let client: [String: String]
    }

    @Test func startSendsTheDocumentedRequest() async throws {
        let json = #"{"resendAfterSeconds":45,"expiresInSeconds":600,"codeLength":6}"#
        let http = FakeHTTPClient { _ in HTTPResponse(status: 202, body: Data(json.utf8)) }
        let client = Fixture.client(http: http)

        let delivery = try await client.startEmailSignIn(email: "  User@Example.com \n", locale: "tr-TR")

        #expect(delivery == EmailCodeDelivery(resendAfterSeconds: 45, expiresInSeconds: 600, codeLength: 6))
        let request = try #require(http.requests.first)
        #expect(request.method == .post)
        #expect(request.url.absoluteString == "https://api.example.test/v1/auth/email/start")
        #expect(request.headers["Content-Type"] == "application/json")
        #expect(request.headers["Authorization"] == nil)
        #expect(request.trust == .system)
        let data = try #require(request.body)
        let body = try JSONDecoder().decode(StartBody.self, from: data)
        #expect(body == StartBody(email: "User@Example.com", locale: "tr-TR"))
    }

    @Test func startFallsBackToDocumentedDefaults() async throws {
        let http = FakeHTTPClient { _ in HTTPResponse(status: 202, body: Data(#"{"codeLength":99}"#.utf8)) }
        let delivery = try await Fixture.client(http: http).startEmailSignIn(email: "a@b.co", locale: nil)
        #expect(delivery == EmailCodeDelivery(resendAfterSeconds: 60, expiresInSeconds: 600, codeLength: 6))
    }

    @Test func startThrowsTypedErrors() async throws {
        let limited = Fixture.errorResponse(
            429,
            "rate_limited",
            details: #"{"retryAfterSeconds":42}"#,
            headers: ["retry-after": "42"]
        )
        let http = FakeHTTPClient { _ in limited }
        let client = Fixture.client(http: http)
        await #expect(throws: BackendError.rateLimited(retryAfterSeconds: 42)) {
            try await client.startEmailSignIn(email: "a@b.co", locale: "en")
        }
    }

    @Test func verifyStoresTheSessionAndReportsSignedIn() async throws {
        let store = InMemoryTokenStore()
        let response = Fixture.sessionResponse(access: "access-1", refresh: "refresh-1", isNewUser: true)
        let http = FakeHTTPClient { _ in response }
        let client = Fixture.client(http: http, store: store)
        let changes = await client.sessionChanges()

        let result = try await client.verifyEmailCode(email: "user@example.com", code: "123456")

        #expect(result == SignInResult(user: Fixture.user, isNewUser: true))
        let stored = try #require(try store.load())
        #expect(stored.accessToken == "access-1")
        #expect(stored.refreshToken == "refresh-1")
        #expect(stored.accessTokenExpiresAt == Fixture.now.addingTimeInterval(900))
        #expect(stored.refreshTokenExpiresAt == Fixture.now.addingTimeInterval(7_776_000))
        #expect(stored.serverTime == Fixture.observation)
        #expect(client.storedUser() == Fixture.user)
        #expect(client.storedServerTime()?.offset == 5)

        var iterator = changes.makeAsyncIterator()
        let change = await iterator.next()
        #expect(change == .signedIn(Fixture.user))
        let sync = await iterator.next()
        #expect(sync == .synced(Fixture.user, Fixture.observation))

        let request = try #require(http.requests.first)
        #expect(request.url.path == "/v1/auth/email/verify")
        let data = try #require(request.body)
        let body = try JSONDecoder().decode(VerifyBody.self, from: data)
        #expect(body.email == "user@example.com")
        #expect(body.code == "123456")
        #expect(body.client == ["platform": "ios", "appVersion": "1.2.3", "build": "45"])
    }

    @Test func malformedDatesAreDroppedWithoutFailingTheSignIn() async throws {
        let json = """
            {"accessToken":"a","accessTokenExpiresIn":900,"refreshToken":"r","refreshTokenExpiresIn":60,\
            "user":{"id":"user-1","email":"user@example.com","createdAt":null,"firstLoginAt":12,\
            "trialEndsAt":"tomorrow"},"serverTime":"2027-01-15 08:00"}
            """
        let http = FakeHTTPClient { _ in HTTPResponse(status: 200, body: Data(json.utf8)) }
        let client = Fixture.client(http: http)
        let changes = await client.sessionChanges()

        let result = try await client.verifyEmailCode(email: "user@example.com", code: "123456")

        #expect(result.user == BackendUser(id: "user-1", email: "user@example.com"))
        #expect(client.storedServerTime() == nil)
        await client.signOut()
        var iterator = changes.makeAsyncIterator()
        let first = await iterator.next()
        let second = await iterator.next()
        #expect(first == .signedIn(result.user))
        #expect(second == .signedOut(.userInitiated))
    }

    @Test func isoDatesParseWithAndWithoutFractionalSeconds() {
        #expect(WireCoding.date(from: "2026-12-14T10:00:00Z") == Fixture.trialEndsAt)
        #expect(WireCoding.date(from: "2026-12-14T10:00:00.000Z") == Fixture.trialEndsAt)
        #expect(WireCoding.date(from: "2026-12-14") == nil)
        #expect(WireCoding.date(from: "") == nil)
    }

    @Test func verifyRejectsASessionWithoutTokens() async throws {
        let store = InMemoryTokenStore()
        let http = FakeHTTPClient { _ in Fixture.sessionResponse(access: "", refresh: "refresh-1") }
        let client = Fixture.client(http: http, store: store)
        await #expect(throws: BackendError.invalidResponse) {
            try await client.verifyEmailCode(email: "user@example.com", code: "123456")
        }
        #expect(try store.load() == nil)
    }

    private static let threeLeft = #"{"attemptsRemaining":3}"#
    private static let malformed = #"{"attemptsRemaining":"x"}"#

    static let verifyFailures: [(HTTPResponse, BackendError)] = [
        (Fixture.errorResponse(400, "invalid_code", details: Self.threeLeft), .invalidCode(attemptsRemaining: 3)),
        (Fixture.errorResponse(400, "invalid_code", details: Self.malformed), .invalidCode(attemptsRemaining: nil)),
        (Fixture.errorResponse(410, "code_expired"), .codeExpired),
        (Fixture.errorResponse(429, "too_many_attempts"), .tooManyAttempts),
        (Fixture.errorResponse(400, "invalid_email"), .invalidEmail),
    ]

    @Test(arguments: SignInTests.verifyFailures)
    func verifyThrowsTypedErrors(response: HTTPResponse, expected: BackendError) async throws {
        let store = InMemoryTokenStore()
        let client = Fixture.client(http: FakeHTTPClient { _ in response }, store: store)
        await #expect(throws: expected) {
            try await client.verifyEmailCode(email: "user@example.com", code: "000000")
        }
        #expect(try store.load() == nil)
    }
}
