import Foundation
import Testing
import Transport

@testable import Telemote

/// The DEBUG stub follows docs/API.md closely enough for the real BackendClient to run against it.
@Suite("Stub backend")
struct StubBackendTests {
    private let email = "tester@example.com"

    // MARK: - Sign-in

    @Test func signsInWithTheFixedCode() async throws {
        let backend = StubBackend()
        let start = try await post(backend, "/v1/auth/email/start", ["email": email, "locale": "tr"])
        #expect(start.status == 202)
        #expect(try object(start)["codeLength"] as? Int == 6)

        let verify = try await post(backend, "/v1/auth/email/verify", ["email": email, "code": "123 456"])
        #expect(verify.status == 200)
        let session = try object(verify)
        #expect(session["isNewUser"] as? Bool == true)
        #expect(session["accessTokenExpiresIn"] as? Int == 900)
        let user = try #require(session["user"] as? [String: Any])
        #expect(user["email"] as? String == email)
        let createdAt = try #require(user["createdAt"] as? String)
        #expect(createdAt.hasSuffix("Z") && !createdAt.contains("."))
    }

    @Test func aReturningUserIsNotNew() async throws {
        let backend = StubBackend()
        _ = try await signIn(backend)
        _ = try await post(backend, "/v1/auth/email/start", ["email": email])
        let verify = try await post(backend, "/v1/auth/email/verify", ["email": email, "code": StubBackend.code])
        #expect(try object(verify)["isNewUser"] as? Bool == false)
    }

    @Test func countsWrongCodesAndBurnsTheCodeOnTheFifth() async throws {
        let backend = StubBackend()
        _ = try await post(backend, "/v1/auth/email/start", ["email": email])
        for remaining in [4, 3, 2, 1] {
            let wrong = try await post(backend, "/v1/auth/email/verify", ["email": email, "code": "000000"])
            #expect(wrong.status == 400)
            #expect(try errorCode(wrong) == "invalid_code")
            let details = try #require(try errorObject(wrong)["details"] as? [String: Any])
            #expect(details["attemptsRemaining"] as? Int == remaining)
        }
        let fifth = try await post(backend, "/v1/auth/email/verify", ["email": email, "code": "000000"])
        #expect(fifth.status == 429)
        #expect(try errorCode(fifth) == "too_many_attempts")
        let afterwards = try await post(backend, "/v1/auth/email/verify", ["email": email, "code": StubBackend.code])
        #expect(afterwards.status == 410)
    }

    @Test func needsAStartBeforeAVerify() async throws {
        let verify = try await post(StubBackend(), "/v1/auth/email/verify", ["email": email, "code": StubBackend.code])
        #expect(verify.status == 410)
        #expect(try errorCode(verify) == "code_expired")
    }

    @Test(arguments: ["", "no-at-sign", "a@b", "two@@example.com", "spa ce@example.com", "a@.example.com"])
    func rejectsInvalidEmail(_ address: String) async throws {
        let start = try await post(StubBackend(), "/v1/auth/email/start", ["email": address])
        #expect(start.status == 400)
        #expect(try errorCode(start) == "invalid_email")
    }

    @Test func canPretendEmailIsUnavailable() async throws {
        let backend = StubBackend(behavior: StubBackend.Behavior(emailUnavailable: true))
        let start = try await post(backend, "/v1/auth/email/start", ["email": email])
        #expect(start.status == 503)
        #expect(try errorCode(start) == "email_unavailable")
    }

    // MARK: - Session

    @Test func rotatesRefreshTokens() async throws {
        let backend = StubBackend()
        let first = try await signIn(backend)
        let refreshed = try await post(backend, "/v1/auth/refresh", ["refreshToken": first.refreshToken])
        #expect(refreshed.status == 200)
        let second = try #require(try object(refreshed)["refreshToken"] as? String)
        #expect(second != first.refreshToken)

        let reused = try await post(backend, "/v1/auth/refresh", ["refreshToken": first.refreshToken])
        #expect(reused.status == 401)
        #expect(try errorCode(reused) == "invalid_refresh_token")
    }

    @Test func logoutEndsTheSession() async throws {
        let backend = StubBackend()
        let tokens = try await signIn(backend)
        #expect(try await backend.send(request(.get, "/v1/me", token: tokens.accessToken)).status == 200)
        #expect(try await backend.send(request(.post, "/v1/auth/logout", token: tokens.accessToken)).status == 204)
        #expect(try await backend.send(request(.get, "/v1/me", token: tokens.accessToken)).status == 401)
        #expect(try await backend.send(request(.post, "/v1/auth/logout", token: tokens.accessToken)).status == 401)
    }

    @Test func deletingTheAccountRevokesEverything() async throws {
        let backend = StubBackend()
        let tokens = try await signIn(backend)
        #expect(try await backend.send(request(.delete, "/v1/me", token: tokens.accessToken)).status == 204)
        #expect(try await backend.send(request(.get, "/v1/me", token: tokens.accessToken)).status == 401)
        let refresh = try await post(backend, "/v1/auth/refresh", ["refreshToken": tokens.refreshToken])
        #expect(refresh.status == 401)
    }

    @Test func seedsASignedInSession() async throws {
        let backend = StubBackend()
        let tokens = await backend.seedSession(email: email)
        let me = try await backend.send(request(.get, "/v1/me", token: tokens.accessToken))
        let user = try #require(try object(me)["user"] as? [String: Any])
        #expect(user["email"] as? String == email)
    }

    // MARK: - Config

    @Test func servesTheConfigWithAnETag() async throws {
        let backend = StubBackend(behavior: StubBackend.Behavior(killSwitches: ["samsung"]))
        let config = try await backend.send(request(.get, "/v1/config?platform=ios&appVersion=0.1.0"))
        #expect(config.status == 200)
        let killSwitches = try #require(try object(config)["killSwitches"] as? [String: Bool])
        #expect(killSwitches["samsung"] == true)
        #expect(killSwitches["lg"] == false)
        let etag = try #require(config.headers["etag"])

        let cached = try await backend.send(request(.get, "/v1/config?platform=ios", headers: ["If-None-Match": etag]))
        #expect(cached.status == 304)
        #expect(cached.body.isEmpty)
    }

    @Test func answersUnknownRoutesWithNotFound() async throws {
        let response = try await StubBackend().send(request(.get, "/v1/unknown"))
        #expect(response.status == 404)
        #expect(try errorCode(response) == "not_found")
    }

    // MARK: - Helpers

    private func request(
        _ method: HTTPRequest.Method,
        _ path: String,
        token: String? = nil,
        headers: [String: String] = [:],
        body: [String: Any]? = nil
    ) throws -> HTTPRequest {
        let url = try #require(URL(string: "https://stub.telemote.invalid" + path))
        var request = HTTPRequest(method: method, url: url, headers: headers)
        if let token {
            request.headers["Authorization"] = "Bearer \(token)"
        }
        if let body {
            request.body = try JSONSerialization.data(withJSONObject: body)
            request.headers["Content-Type"] = "application/json"
        }
        return request
    }

    private func post(_ backend: StubBackend, _ path: String, _ body: [String: Any]) async throws -> HTTPResponse {
        try await backend.send(request(.post, path, body: body))
    }

    private func signIn(_ backend: StubBackend) async throws -> StubBackend.Tokens {
        _ = try await post(backend, "/v1/auth/email/start", ["email": email])
        let verify = try await post(backend, "/v1/auth/email/verify", ["email": email, "code": StubBackend.code])
        let session = try object(verify)
        let access = try #require(session["accessToken"] as? String)
        let refresh = try #require(session["refreshToken"] as? String)
        return (access, refresh)
    }

    private func object(_ response: HTTPResponse) throws -> [String: Any] {
        try #require(try JSONSerialization.jsonObject(with: response.body) as? [String: Any])
    }

    private func errorObject(_ response: HTTPResponse) throws -> [String: Any] {
        try #require(try object(response)["error"] as? [String: Any])
    }

    private func errorCode(_ response: HTTPResponse) throws -> String? {
        try errorObject(response)["code"] as? String
    }
}
