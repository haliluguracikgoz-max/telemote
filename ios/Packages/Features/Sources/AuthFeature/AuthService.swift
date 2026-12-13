import BackendClient
import Foundation

/// What the sign-in and session models need from the backend. `BackendClient` is the real one;
/// tests use a fake. Errors are `BackendError`.
public protocol AuthService: Sendable {
    /// The stored session's user, read without network access (cold start).
    func storedUser() -> BackendUser?
    /// Emails a sign-in code to `email`, in the language `locale` (`en|fr|es|tr|ar`).
    func startEmailSignIn(email: String, locale: String?) async throws -> EmailCodeDelivery
    /// Trades the code for a session, which is stored before this returns.
    func verifyEmailCode(email: String, code: String) async throws -> SignInResult
    /// Refreshes the stored session and returns its user.
    func refreshSession() async throws -> BackendUser
    /// Clears the local session, then revokes it on the server when reachable.
    func signOut() async
    /// Deletes the account on the server, then clears the local session.
    func deleteAccount() async throws
    /// Session starts and ends, including the server ending a session (`.sessionExpired`).
    func sessionChanges() async -> AsyncStream<SessionChange>
}

extension BackendClient: AuthService {}
