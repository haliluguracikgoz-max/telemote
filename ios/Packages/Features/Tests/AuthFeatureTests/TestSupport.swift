import BackendClient
import Foundation
import Synchronization

@testable import AuthFeature

enum TestData {
    static let user = BackendUser(id: "user-1", email: "user@example.com")
    /// `user` as the server sends it after the account's first sign-in.
    static let freshUser = BackendUser(
        id: "user-1",
        email: "user@example.com",
        firstLoginAt: start,
        trialEndsAt: start.addingTimeInterval(86_400)
    )
    static let start = Date(timeIntervalSince1970: 1_800_000_000)
    static let observation = ServerTimeObservation(serverTime: start, receivedAt: start)
}

/// The `FakeAuthService` calls a test can hold in flight.
enum AuthCall: Hashable, Sendable {
    case start
    case verify
    case refresh
    case delete
}

struct StartCall: Hashable, Sendable {
    let email: String
    let locale: String?
}

struct VerifyCall: Hashable, Sendable {
    let email: String
    let code: String
}

/// A scripted `AuthService`: answers come from its `Script`, calls are recorded, `hold(_:)` keeps
/// calls in flight until a gate opens, and `emit(_:)` reports a session change.
final class FakeAuthService: AuthService {
    struct Script: Sendable {
        var storedUser: BackendUser?
        var start: Result<EmailCodeDelivery, BackendError> = .success(EmailCodeDelivery())
        var verify: Result<SignInResult, BackendError> = .success(SignInResult(user: TestData.user, isNewUser: true))
        var refresh: Result<BackendUser, BackendError> = .success(TestData.user)
        var delete: Result<Void, BackendError> = .success(())
    }

    private struct State {
        var script: Script
        var starts: [StartCall] = []
        var verifies: [VerifyCall] = []
        var refreshCount = 0
        var signOutCount = 0
        var deleteCount = 0
        var gates: [AuthCall: Gate] = [:]
        var observers: [AsyncStream<SessionChange>.Continuation] = []
    }

    private let state: Mutex<State>

    init(_ script: Script = Script()) {
        state = Mutex(State(script: script))
    }

    /// A service whose token store holds `user`.
    static func signedIn(_ user: BackendUser = TestData.user) -> FakeAuthService {
        var script = Script()
        script.storedUser = user
        return FakeAuthService(script)
    }

    /// Changes the answers to later calls.
    func update(_ change: (inout Script) -> Void) {
        state.withLock { change(&$0.script) }
    }

    var starts: [StartCall] { state.withLock { $0.starts } }
    var verifies: [VerifyCall] { state.withLock { $0.verifies } }
    var refreshCount: Int { state.withLock { $0.refreshCount } }
    var signOutCount: Int { state.withLock { $0.signOutCount } }
    var deleteCount: Int { state.withLock { $0.deleteCount } }
    var observerCount: Int { state.withLock { $0.observers.count } }

    /// Keeps later calls of `call` waiting until the returned gate opens.
    func hold(_ call: AuthCall) -> Gate {
        let gate = Gate()
        state.withLock { $0.gates[call] = gate }
        return gate
    }

    /// Reports `change` to every session observer.
    func emit(_ change: SessionChange) {
        for observer in state.withLock({ $0.observers }) {
            observer.yield(change)
        }
    }

    // MARK: - AuthService

    func storedUser() -> BackendUser? {
        state.withLock { $0.script.storedUser }
    }

    func startEmailSignIn(email: String, locale: String?) async throws -> EmailCodeDelivery {
        state.withLock { $0.starts.append(StartCall(email: email, locale: locale)) }
        await pass(.start)
        return try state.withLock { $0.script.start }.get()
    }

    func verifyEmailCode(email: String, code: String) async throws -> SignInResult {
        state.withLock { $0.verifies.append(VerifyCall(email: email, code: code)) }
        await pass(.verify)
        return try state.withLock { $0.script.verify }.get()
    }

    func refreshSession() async throws -> BackendUser {
        state.withLock { $0.refreshCount += 1 }
        await pass(.refresh)
        return try state.withLock { $0.script.refresh }.get()
    }

    func signOut() async {
        state.withLock { $0.signOutCount += 1 }
    }

    func deleteAccount() async throws {
        state.withLock { $0.deleteCount += 1 }
        await pass(.delete)
        try state.withLock { $0.script.delete }.get()
    }

    func sessionChanges() async -> AsyncStream<SessionChange> {
        let (stream, continuation) = AsyncStream.makeStream(of: SessionChange.self)
        state.withLock { $0.observers.append(continuation) }
        return stream
    }

    private func pass(_ call: AuthCall) async {
        let gate = state.withLock { $0.gates[call] }
        await gate?.wait()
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

/// A clock the test moves by hand.
final class TestClock: Sendable {
    private let current = Mutex(TestData.start)

    var now: Date { current.withLock { $0 } }

    func advance(by seconds: TimeInterval) {
        current.withLock { $0 = $0.addingTimeInterval(seconds) }
    }
}

/// Counts local wipes after an account deletion.
@MainActor
final class WipeRecorder {
    private(set) var wipeCount = 0

    func wipe() {
        wipeCount += 1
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
