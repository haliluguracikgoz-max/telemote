import Foundation
import Testing
import Transport
import TransportTesting

@testable import BackendClient

@Suite struct ErrorMappingTests {
    @Test func responsesMapToTypedErrors() {
        let zeroWait = #"{"retryAfterSeconds":0}"#
        let retryHeader = ["retry-after": "17"]
        let cases: [(HTTPResponse, BackendError)] = [
            (Fixture.errorResponse(400, "invalid_email"), .invalidEmail),
            (Fixture.errorResponse(400, "invalid_code"), .invalidCode(attemptsRemaining: nil)),
            (Fixture.errorResponse(410, "code_expired"), .codeExpired),
            (HTTPResponse(status: 410), .codeExpired),
            (Fixture.errorResponse(429, "too_many_attempts"), .tooManyAttempts),
            (Fixture.errorResponse(429, "rate_limited", headers: retryHeader), .rateLimited(retryAfterSeconds: 17)),
            (Fixture.errorResponse(429, "rate_limited", details: zeroWait), .rateLimited(retryAfterSeconds: 60)),
            (HTTPResponse(status: 429), .rateLimited(retryAfterSeconds: 60)),
            (Fixture.errorResponse(503, "email_unavailable"), .emailUnavailable),
            (Fixture.errorResponse(503, "service_unavailable"), .server(status: 503)),
            (Fixture.errorResponse(401, "invalid_refresh_token"), .sessionExpired),
            (Fixture.errorResponse(413, "invalid_request"), .payloadTooLarge),
            (HTTPResponse(status: 413), .payloadTooLarge),
            (Fixture.errorResponse(400, "invalid_request", details: #"{"issues":["code"]}"#), .server(status: 400)),
            (HTTPResponse(status: 500, body: Data("<html>oops</html>".utf8)), .server(status: 500)),
        ]
        for (response, expected) in cases {
            #expect(BackendClient.error(for: response) == expected)
        }
    }

    static let retryability: [(BackendError, Bool)] = [
        (.offline, true),
        (.cancelled, true),
        (.rateLimited(retryAfterSeconds: 30), true),
        (.emailUnavailable, true),
        (.server(status: 500), true),
        (.server(status: 503), true),
        (.server(status: 400), false),
        (.server(status: 404), false),
        (.payloadTooLarge, false),
        (.invalidResponse, false),
        (.invalidConfiguration, false),
        (.notSignedIn, false),
        (.sessionExpired, false),
        (.invalidEmail, false),
        (.invalidCode(attemptsRemaining: 2), false),
        (.codeExpired, false),
        (.tooManyAttempts, false),
    ]

    /// Queued uploads keep their data only for failures that may pass later as they are.
    @Test(arguments: ErrorMappingTests.retryability)
    func onlyPassingFailuresAreRetryable(error: BackendError, isRetryable: Bool) {
        #expect(error.isRetryable == isRetryable)
    }

    @Test func transportFailuresMapToOfflineAndCancelled() async throws {
        let failures: [(any Error, BackendError)] = [
            (TransportError.timedOut, .offline),
            (TransportError.connectionFailed, .offline),
            (TransportError.tlsHandshakeFailed, .offline),
            (TransportError.responseTooLarge, .invalidResponse),
            (CancellationError(), .cancelled),
        ]
        for (failure, expected) in failures {
            let client = Fixture.client(http: FakeHTTPClient { _ in throw failure })
            await #expect(throws: expected) {
                try await client.startEmailSignIn(email: "a@b.co", locale: nil)
            }
        }
    }

    @Test func oversizedResponsesAreRejected() async throws {
        let huge = Data(repeating: 0x20, count: 300_000)
        let client = Fixture.client(http: FakeHTTPClient { _ in HTTPResponse(status: 202, body: huge) })
        await #expect(throws: BackendError.invalidResponse) {
            try await client.startEmailSignIn(email: "a@b.co", locale: nil)
        }
    }

    @Test func malformedBodiesAreInvalidResponses() async throws {
        let client = Fixture.client(http: FakeHTTPClient { _ in HTTPResponse(status: 200, body: Data("{".utf8)) })
        await #expect(throws: BackendError.invalidResponse) {
            try await client.verifyEmailCode(email: "a@b.co", code: "123456")
        }
    }
}
