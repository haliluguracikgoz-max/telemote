import BackendClient
import Testing

@testable import AuthFeature

@Suite struct AuthIssueTests {
    static let mapping: [(BackendError, AuthIssue?)] = [
        (.invalidEmail, .invalidEmail),
        (.invalidCode(attemptsRemaining: 2), .invalidCode(attemptsRemaining: 2)),
        (.invalidCode(attemptsRemaining: nil), .invalidCode(attemptsRemaining: nil)),
        (.codeExpired, .codeExpired),
        (.tooManyAttempts, .tooManyAttempts),
        (.rateLimited(retryAfterSeconds: 42), .rateLimited(retryAfterSeconds: 42)),
        (.emailUnavailable, .emailUnavailable),
        (.offline, .offline),
        (.notSignedIn, .sessionExpired),
        (.sessionExpired, .sessionExpired),
        (.server(status: 500), .server),
        (.payloadTooLarge, .server),
        (.invalidResponse, .server),
        (.invalidConfiguration, .server),
        (.cancelled, nil),
    ]

    @Test(arguments: AuthIssueTests.mapping)
    func backendErrorsMapToIssues(error: BackendError, expected: AuthIssue?) {
        #expect(AuthIssue(error) == expected)
    }

    private struct Unexpected: Error {}

    @Test func otherErrorsAreServerIssuesAndCancellationIsSilent() {
        #expect(AuthIssue(Unexpected()) == .server)
        #expect(AuthIssue(CancellationError()) == nil)
    }
}
