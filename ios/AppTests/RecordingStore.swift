import Entitlements
import Foundation
import Synchronization

/// A store that records which account calls the app makes, in order, for the app model suites. Its
/// `logIn` can be made to fail, as offline. Nothing reaches RevenueCat or the App Store.
final class RecordingStore: PurchaseProviding {
    /// An account call the app made.
    enum Call: Equatable, Sendable {
        case logIn(String)
        case logOut
        case pause
        case restore
    }

    private struct State {
        var calls: [Call] = []
        var logInFailure: PurchaseError?
    }

    private let state = Mutex(State())

    /// The calls so far, oldest first.
    var calls: [Call] {
        state.withLock { $0.calls }
    }

    /// Makes every `logIn` from now on fail with `failure`; nil lets them succeed again.
    func failLogIn(with failure: PurchaseError?) {
        state.withLock { $0.logInFailure = failure }
    }

    /// Forgets the calls so far.
    func forgetCalls() {
        state.withLock { $0.calls.removeAll() }
    }

    func logIn(appUserID: String) async throws(PurchaseError) -> PremiumStatus {
        let failure: PurchaseError? = state.withLock {
            $0.calls.append(.logIn(appUserID))
            return $0.logInFailure
        }
        if let failure {
            throw failure
        }
        return .inactive(checkedAt: Date())
    }

    func logOut() async throws(PurchaseError) {
        record(.logOut)
    }

    func pause() async {
        record(.pause)
    }

    func currentOffer() async throws(PurchaseError) -> SubscriptionOffer {
        throw .offerUnavailable
    }

    func purchase(_ offer: SubscriptionOffer) async throws(PurchaseError) -> PurchaseOutcome {
        throw .unavailable
    }

    func restore() async throws(PurchaseError) -> PremiumStatus {
        record(.restore)
        return .inactive(checkedAt: Date())
    }

    func premiumStatus() async throws(PurchaseError) -> PremiumStatus {
        .inactive(checkedAt: Date())
    }

    func premiumStatusUpdates() -> AsyncStream<PremiumStatus> {
        AsyncStream { $0.finish() }
    }

    func showManageSubscriptions() async throws(PurchaseError) {}

    private func record(_ call: Call) {
        state.withLock { $0.calls.append(call) }
    }
}
