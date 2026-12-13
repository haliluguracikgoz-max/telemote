import AuthFeature
import BackendClient
import Entitlements
import Foundation
import Synchronization

@testable import SettingsFeature

enum TestData {
    static let user = BackendUser(id: "user-1", email: "user@example.com")
}

/// A signed-in `AuthService` whose deletion answer is scripted and can be held in flight.
final class FakeAuthService: AuthService {
    private struct State {
        var deletion: Result<Void, BackendError> = .success(())
        var deleteGate: Gate?
        var signOutCount = 0
        var deleteCount = 0
    }

    private let state = Mutex(State())

    var signOutCount: Int { state.withLock { $0.signOutCount } }
    var deleteCount: Int { state.withLock { $0.deleteCount } }

    func answerDeletion(with result: Result<Void, BackendError>) {
        state.withLock { $0.deletion = result }
    }

    /// Keeps later deletions waiting until the returned gate opens.
    func holdDeletion() -> Gate {
        let gate = Gate()
        state.withLock { $0.deleteGate = gate }
        return gate
    }

    func storedUser() -> BackendUser? { TestData.user }

    func startEmailSignIn(email: String, locale: String?) async throws -> EmailCodeDelivery {
        EmailCodeDelivery()
    }

    func verifyEmailCode(email: String, code: String) async throws -> SignInResult {
        SignInResult(user: TestData.user, isNewUser: false)
    }

    func refreshSession() async throws -> BackendUser { TestData.user }

    func signOut() async {
        state.withLock { $0.signOutCount += 1 }
    }

    func deleteAccount() async throws {
        let gate = state.withLock { state -> Gate? in
            state.deleteCount += 1
            return state.deleteGate
        }
        await gate?.wait()
        try state.withLock { $0.deletion }.get()
    }

    func sessionChanges() async -> AsyncStream<SessionChange> {
        AsyncStream { _ in }
    }
}

/// Holds fake calls until the test opens it.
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

/// Counts calls of a closure the model receives.
@MainActor
final class CallRecorder {
    private(set) var callCount = 0

    func record() {
        callCount += 1
    }
}

/// Yields (and briefly sleeps) until `condition` holds; false after about two seconds.
@MainActor
func waitUntil(_ condition: @MainActor () -> Bool) async -> Bool {
    for iteration in 1...20_000 {
        if condition() {
            return true
        }
        if iteration.isMultiple(of: 20) {
            try? await Task.sleep(for: .milliseconds(1))
        } else {
            await Task.yield()
        }
    }
    return false
}

/// The access service as the plan section reads it, set directly by each test.
@MainActor
final class FakePlanSource: PlanStatusSource {
    var state: AccessState = .unknown
    var premium: PremiumStatus?
    var freeTimeRemaining: TimeInterval?
}

/// The app's store actions: counts calls and answers as each test sets up.
@MainActor
final class StoreRecorder {
    private(set) var paywallOpens = 0
    private(set) var restoreCalls = 0
    private(set) var manageCalls = 0
    /// What a restore returns when `restoreError` is nil.
    var restoreStatus = PremiumStatus.inactive()
    var restoreError: (any Error)?
    var manageError: (any Error)?
    /// Holds restores in flight until opened.
    var restoreGate: Gate?

    func actions() -> SubscriptionActions {
        SubscriptionActions(
            openPaywall: { self.paywallOpens += 1 },
            restorePurchases: {
                self.restoreCalls += 1
                if let gate = self.restoreGate {
                    await gate.wait()
                }
                if let error = self.restoreError {
                    throw error
                }
                return self.restoreStatus
            },
            manageSubscription: {
                self.manageCalls += 1
                if let error = self.manageError {
                    throw error
                }
            }
        )
    }
}
