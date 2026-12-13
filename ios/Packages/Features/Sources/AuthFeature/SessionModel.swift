import BackendClient
import Foundation
import Observation

/// Who is signed in, for the whole app (one instance, owned by the composition root).
///
/// - Launch: `init` restores the session from the token store without network access, so a cold
///   start reaches the remote at once; `run()` (the root view's `.task`) then refreshes it in the
///   background and follows session changes. Offline, the user stays signed in.
/// - The server ending the session (`.sessionExpired`) signs the user out; a fresher copy of the
///   user from the server (`.synced`, e.g. its free window) replaces the one shown.
/// - `signOut()` and account deletion (confirm, server call, then the injected `wipeLocalData`).
@MainActor
@Observable
public final class SessionModel {
    public enum State: Hashable, Sendable {
        /// Nobody is signed in; the reason the last session ended, if one did in this run.
        case signedOut(SignOutReason?)
        case signedIn(BackendUser)
    }

    /// Account deletion, as the settings screen shows it.
    public enum DeletionState: Hashable, Sendable {
        case idle
        /// The confirmation is showing.
        case confirming
        /// The server call (then the local wipe) is running.
        case deleting
        /// The deletion failed; the account and the session are unchanged.
        case failed(AuthIssue)
    }

    public private(set) var state: State
    public private(set) var deletion: DeletionState = .idle

    let auth: any AuthService
    private let wipeLocalData: @MainActor () async -> Void

    /// - Parameters:
    ///   - auth: the backend (`BackendClient`).
    ///   - wipeLocalData: removes everything the app keeps on this phone (saved TVs, their
    ///     credentials, preferences) after the account was deleted on the server.
    public init(auth: any AuthService, wipeLocalData: @escaping @MainActor () async -> Void = {}) {
        self.auth = auth
        self.wipeLocalData = wipeLocalData
        state = auth.storedUser().map(State.signedIn) ?? .signedOut(nil)
    }

    /// The signed-in user (the account email for settings).
    public var user: BackendUser? {
        if case .signedIn(let user) = state {
            return user
        }
        return nil
    }

    public var isSignedIn: Bool { user != nil }

    /// Why the last session ended, while signed out.
    public var signOutReason: SignOutReason? {
        if case .signedOut(let reason) = state {
            return reason
        }
        return nil
    }

    // MARK: - Launch

    /// Refreshes the restored session, then follows session changes, for as long as the calling
    /// task runs. Call it from the root view's `.task`.
    public func run() async {
        async let refresh: Void = refreshRestoredSession()
        await observeSessionChanges()
        await refresh
    }

    /// Validates the restored session in the background. Offline, rate-limited or server errors
    /// keep the user signed in (the next call retries); a session the server ended signs out.
    public func refreshRestoredSession() async {
        guard isSignedIn else { return }
        do {
            let user = try await auth.refreshSession()
            if isSignedIn {
                state = .signedIn(user)
            }
        } catch BackendError.sessionExpired, BackendError.notSignedIn {
            endSession(.sessionExpired)
        } catch {
            // Keep the session: the next authenticated call refreshes again.
        }
    }

    /// Follows session changes until the calling task is cancelled. A session the server ended
    /// signs out, and a fresher copy of the signed-in user replaces the one shown; the model's own
    /// actions set the state themselves.
    public func observeSessionChanges() async {
        let changes = await auth.sessionChanges()
        for await change in changes {
            switch change {
            case .signedOut(.sessionExpired) where deletion != .deleting:
                endSession(.sessionExpired)
            case .synced(let fresh, _):
                if let user, user.id == fresh.id, user != fresh {
                    state = .signedIn(fresh)
                }
            default:
                break
            }
        }
    }

    // MARK: - Sign-in and sign-out

    /// The sign-in flow accepted a code.
    func completeSignIn(_ result: SignInResult) {
        deletion = .idle
        state = .signedIn(result.user)
    }

    /// Signs out at once; the server session is revoked in the background when reachable.
    public func signOut() async {
        guard isSignedIn, deletion != .deleting else { return }
        endSession(.userInitiated)
        await auth.signOut()
    }

    // MARK: - Account deletion

    /// Shows the deletion confirmation.
    public func requestAccountDeletion() {
        guard isSignedIn, deletion != .deleting else { return }
        deletion = .confirming
    }

    /// Hides the confirmation or the failure.
    public func cancelAccountDeletion() {
        guard deletion != .deleting else { return }
        deletion = .idle
    }

    /// Deletes the account on the server, wipes local data, and signs out. On failure the account
    /// and the session stay, and `deletion` holds the issue.
    public func confirmAccountDeletion() async {
        guard isSignedIn, deletion != .deleting else { return }
        deletion = .deleting
        do {
            try await auth.deleteAccount()
        } catch {
            switch AuthIssue(error) {
            case .none:
                deletion = .idle
            case .some(.sessionExpired):
                deletion = .idle
                endSession(.sessionExpired)
            case .some(let issue):
                deletion = .failed(issue)
            }
            return
        }
        await wipeLocalData()
        deletion = .idle
        endSession(.accountDeleted)
    }

    private func endSession(_ reason: SignOutReason) {
        guard isSignedIn else { return }
        state = .signedOut(reason)
    }
}
