import Foundation
import Synchronization

@testable import Entitlements

/// The store SDK with RevenueCat's identity rules, as far as `StorePurchaseProvider` can trigger them:
/// configuring with a user id uses that id, `logIn` switches to the given id, and `logOut` moves to a new
/// anonymous id, which RevenueCat creates as a customer at once (it fetches it). Every call is recorded;
/// one made before `configure` is counted too, since RevenueCat stops the app then.
final class FakeStoreSDK: StoreSDK {
    private struct State {
        var calls: [String] = []
        var isConfigured = false
        var currentUserID: String?
        var anonymousIDs: [String] = []
        var statuses: [String: PremiumStatus] = [:]
        var logInFailure: PurchaseError?
        var holdsLogIns = false
        var heldLogIns: [CheckedContinuation<Void, Never>] = []
        var subscribers: [Int: AsyncStream<PremiumStatus>.Continuation] = [:]
        var nextSubscriberID = 0
        var callsBeforeConfigure = 0

        /// The current customer's status: `inactive` unless a test set one.
        var currentStatus: PremiumStatus {
            currentUserID.flatMap { statuses[$0] } ?? .inactive(checkedAt: TestTime.signIn)
        }

        /// RevenueCat's stream sends the customer's status after every change, a switch of account too.
        func sendCurrentStatus() {
            for subscriber in subscribers.values {
                subscriber.yield(currentStatus)
            }
        }
    }

    private let state = Mutex(State())

    /// Every call, in order: `configure(id)`, `logIn(id)`, `logOut`, `currentOffer`, `purchase`, `restore`,
    /// `premiumStatus`, `premiumStatusUpdates`, `showManageSubscriptions`, `enableAttribution`.
    var calls: [String] {
        state.withLock { $0.calls }
    }

    /// The app user id the SDK is on: a backend id, an anonymous id after `logOut`, nil before `configure`.
    var currentUserID: String? {
        state.withLock { $0.currentUserID }
    }

    /// The anonymous ids made so far. RevenueCat creates a customer for each.
    var anonymousIDs: [String] {
        state.withLock { $0.anonymousIDs }
    }

    /// Calls made before `configure`, each of which would stop the app.
    var callsBeforeConfigure: Int {
        state.withLock { $0.callsBeforeConfigure }
    }

    /// The `premiumStatusUpdates()` streams still followed.
    var subscriberCount: Int {
        state.withLock { $0.subscribers.count }
    }

    /// True while a held `logIn` waits for `releaseLogIns()`.
    var isHoldingLogIn: Bool {
        state.withLock { !$0.heldLogIns.isEmpty }
    }

    /// The `premium` status of `userID`'s customer.
    func setStatus(_ status: PremiumStatus, for userID: String) {
        state.withLock { $0.statuses[userID] = status }
    }

    /// Makes every later `logIn` fail with `error` (offline), or succeed again with nil.
    func failLogIns(with error: PurchaseError?) {
        state.withLock { $0.logInFailure = error }
    }

    /// Makes every later `logIn` wait until `releaseLogIns()`.
    func holdLogIns() {
        state.withLock { $0.holdsLogIns = true }
    }

    /// Lets the held `logIn` calls finish.
    func releaseLogIns() {
        let held = state.withLock { state -> [CheckedContinuation<Void, Never>] in
            state.holdsLogIns = false
            defer { state.heldLogIns = [] }
            return state.heldLogIns
        }
        for continuation in held {
            continuation.resume()
        }
    }

    /// Sends the current customer's status to every stream, as RevenueCat does after a refresh on its
    /// own (the app returning to the foreground, for example).
    func refreshCurrentCustomer() {
        state.withLock { $0.sendCurrentStatus() }
    }

    // MARK: - StoreSDK

    @MainActor
    func configure(appUserID: String) {
        state.withLock { state in
            state.calls.append("configure(\(appUserID))")
            state.isConfigured = true
            state.currentUserID = appUserID
        }
    }

    func logIn(appUserID: String) async throws(PurchaseError) -> PremiumStatus {
        let holds = record("logIn(\(appUserID))") { $0.holdsLogIns }
        if holds {
            await withCheckedContinuation { continuation in
                state.withLock { $0.heldLogIns.append(continuation) }
            }
        }
        let result = state.withLock { state -> Result<PremiumStatus, PurchaseError> in
            if let failure = state.logInFailure {
                return .failure(failure)
            }
            state.currentUserID = appUserID
            state.sendCurrentStatus()
            return .success(state.currentStatus)
        }
        return try result.get()
    }

    func logOut() async throws(PurchaseError) {
        record("logOut") { state in
            state.anonymousIDs.append("$RCAnonymousID:\(state.anonymousIDs.count + 1)")
            state.currentUserID = state.anonymousIDs.last
            state.sendCurrentStatus()
        }
    }

    func currentOffer() async throws(PurchaseError) -> SubscriptionOffer {
        record("currentOffer") { _ in }
        return .annual
    }

    func purchase(_ offer: SubscriptionOffer) async throws(PurchaseError) -> PurchaseOutcome {
        record("purchase(\(offer.productID))") { _ in }
        return .purchased(.active)
    }

    func restore() async throws(PurchaseError) -> PremiumStatus {
        record("restore") { $0.currentStatus }
    }

    func premiumStatus() async throws(PurchaseError) -> PremiumStatus {
        record("premiumStatus") { $0.currentStatus }
    }

    func premiumStatusUpdates() -> AsyncStream<PremiumStatus> {
        let (stream, continuation) = AsyncStream.makeStream(of: PremiumStatus.self)
        let id = record("premiumStatusUpdates") { state -> Int in
            state.nextSubscriberID += 1
            state.subscribers[state.nextSubscriberID] = continuation
            // RevenueCat's stream starts with the cached status of the current customer.
            continuation.yield(state.currentStatus)
            return state.nextSubscriberID
        }
        continuation.onTermination = { [weak self] _ in
            self?.state.withLock { _ = $0.subscribers.removeValue(forKey: id) }
        }
        return stream
    }

    func showManageSubscriptions() async throws(PurchaseError) {
        record("showManageSubscriptions") { _ in }
    }

    @MainActor
    func enableAttribution() {
        record("enableAttribution") { _ in }
    }

    /// Records `call`, counts it when the SDK is not configured, and runs `body` under the same lock.
    @discardableResult
    private func record<Value: Sendable>(_ call: String, _ body: (inout State) -> Value) -> Value {
        state.withLock { state in
            state.calls.append(call)
            if !state.isConfigured {
                state.callsBeforeConfigure += 1
            }
            return body(&state)
        }
    }
}

/// Counts the offers read from the App Store directly (`StorePurchaseProvider`'s `appStoreOffer`).
final class AppStoreSpy: Sendable {
    private let reads = Mutex(0)

    var offerReads: Int {
        reads.withLock { $0 }
    }

    /// Pass it as `appStoreOffer`: the type is `Sendable`, so its method reference is too.
    func offer() async throws(PurchaseError) -> SubscriptionOffer {
        reads.withLock { $0 += 1 }
        return .annual
    }
}
