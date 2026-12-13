import Foundation
import Synchronization
import Testing

@testable import Entitlements

/// Fixed instants for readable tests.
enum TestTime {
    /// 2026-12-13 10:00:00 UTC.
    static let signIn = Date(timeIntervalSince1970: 1_797_156_000)
    static let hour: TimeInterval = 3_600
    static let day: TimeInterval = 86_400

    static func after(_ seconds: TimeInterval) -> Date {
        signIn.addingTimeInterval(seconds)
    }
}

extension FreeWindow {
    /// The 24-hour window of an account that signed in for the first time at `TestTime.signIn`.
    static let standard = FreeWindow(startsAt: TestTime.signIn, endsAt: TestTime.after(TestTime.day))

    /// The window of an account whose free day was used up before `TestTime.signIn` (ADR 0003).
    static let ended = FreeWindow(
        startsAt: TestTime.after(-2 * TestTime.day),
        endsAt: TestTime.after(-TestTime.day)
    )
}

extension SubscriptionOffer {
    static let annual = SubscriptionOffer(
        id: "$rc_annual",
        productID: "app.telemote.premium.annual",
        title: "Telemote Premium",
        localizedPrice: "$3.99",
        price: Decimal(string: "3.99") ?? 0,
        currencyCode: "USD",
        period: .oneYear
    )
}

extension PremiumStatus {
    /// An active annual subscription that renews a year after `TestTime.signIn`.
    static let active = PremiumStatus(
        isActive: true,
        expiresAt: TestTime.after(365 * TestTime.day),
        willRenew: true,
        checkedAt: TestTime.signIn
    )
}

/// A clock that moves only when a test says so. `advance(by:)` moves the wall clock and the uptime
/// together, `setWallTime(_:)` is the user changing the clock, `reboot(wallTime:)` restarts the uptime.
final class ManualAccessClock: AccessClock {
    private struct Sleeper {
        var deadline: TimeInterval
        var continuation: CheckedContinuation<Void, any Error>
    }

    private struct State {
        var wallTime: Date
        var uptime: TimeInterval
        var sleepers: [Int: Sleeper] = [:]
        var cancelled: Set<Int> = []
        var nextID = 0
    }

    private enum SleepAction {
        case wait
        case resume
        case cancel
    }

    private let state: Mutex<State>

    init(wallTime: Date = TestTime.signIn, uptime: TimeInterval = 1_000) {
        state = Mutex(State(wallTime: wallTime, uptime: uptime))
    }

    func reading() -> ClockReading {
        state.withLock { ClockReading(wallTime: $0.wallTime, uptime: $0.uptime) }
    }

    var sleeperCount: Int {
        state.withLock { $0.sleepers.count }
    }

    func sleep(for duration: Duration) async throws {
        let id = state.withLock { state -> Int in
            state.nextID += 1
            return state.nextID
        }
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
                let action = state.withLock { state -> SleepAction in
                    if state.cancelled.remove(id) != nil {
                        return .cancel
                    }
                    let deadline = state.uptime + duration.timeInterval
                    if deadline <= state.uptime {
                        return .resume
                    }
                    state.sleepers[id] = Sleeper(deadline: deadline, continuation: continuation)
                    return .wait
                }
                switch action {
                case .wait:
                    break
                case .resume:
                    continuation.resume()
                case .cancel:
                    continuation.resume(throwing: CancellationError())
                }
            }
        } onCancel: {
            let continuation = state.withLock { state -> CheckedContinuation<Void, any Error>? in
                if let sleeper = state.sleepers.removeValue(forKey: id) {
                    return sleeper.continuation
                }
                state.cancelled.insert(id)
                return nil
            }
            continuation?.resume(throwing: CancellationError())
        }
    }

    /// Real time passes: wall clock and uptime move together; due sleepers wake.
    func advance(by seconds: TimeInterval) {
        let due = state.withLock { state -> [CheckedContinuation<Void, any Error>] in
            state.wallTime = state.wallTime.addingTimeInterval(seconds)
            state.uptime += seconds
            let now = state.uptime
            let dueIDs = state.sleepers.filter { $0.value.deadline <= now }.map(\.key)
            return dueIDs.compactMap { state.sleepers.removeValue(forKey: $0)?.continuation }
        }
        for continuation in due {
            continuation.resume()
        }
    }

    /// The user sets the device clock; uptime does not change.
    func setWallTime(_ date: Date) {
        state.withLock { $0.wallTime = date }
    }

    /// The device restarts: uptime starts again from `uptime`.
    func reboot(wallTime: Date, uptime: TimeInterval = 30) {
        state.withLock {
            $0.wallTime = wallTime
            $0.uptime = uptime
        }
    }
}

/// A purchase provider whose answers the test sets. It records calls and can emit status updates.
final class FakePurchaseProvider: PurchaseProviding {
    struct State {
        var offer: Result<SubscriptionOffer, PurchaseError> = .success(.annual)
        var purchase: Result<PurchaseOutcome, PurchaseError> = .success(.purchased(.active))
        var restore: Result<PremiumStatus, PurchaseError> = .success(.active)
        var logIn: Result<PremiumStatus, PurchaseError> = .success(.inactive(checkedAt: TestTime.signIn))
        var status: Result<PremiumStatus, PurchaseError> = .success(.inactive(checkedAt: TestTime.signIn))
        var calls: [String] = []
        var loggedInUserID: String?
        var continuations: [Int: AsyncStream<PremiumStatus>.Continuation] = [:]
        var nextID = 0
        /// When true, `purchase(_:)` waits until `releasePurchase()`.
        var holdsPurchases = false
        var heldPurchase: CheckedContinuation<Void, Never>?
    }

    let state = Mutex(State())

    func update(_ change: (inout State) -> Void) {
        state.withLock { change(&$0) }
    }

    var calls: [String] {
        state.withLock { $0.calls }
    }

    var loggedInUserID: String? {
        state.withLock { $0.loggedInUserID }
    }

    var subscriberCount: Int {
        state.withLock { $0.continuations.count }
    }

    /// Sends `status` to every update stream.
    func emit(_ status: PremiumStatus) {
        let continuations = state.withLock { Array($0.continuations.values) }
        for continuation in continuations {
            continuation.yield(status)
        }
    }

    func logIn(appUserID: String) async throws(PurchaseError) -> PremiumStatus {
        let result = state.withLock { state -> Result<PremiumStatus, PurchaseError> in
            state.calls.append("logIn(\(appUserID))")
            if case .success = state.logIn {
                state.loggedInUserID = appUserID
            }
            return state.logIn
        }
        return try result.get()
    }

    func logOut() async throws(PurchaseError) {
        state.withLock { state in
            state.calls.append("logOut")
            state.loggedInUserID = nil
        }
    }

    func pause() async {
        state.withLock { $0.calls.append("pause") }
    }

    func currentOffer() async throws(PurchaseError) -> SubscriptionOffer {
        try record("currentOffer") { $0.offer }.get()
    }

    func purchase(_ offer: SubscriptionOffer) async throws(PurchaseError) -> PurchaseOutcome {
        let result = record("purchase(\(offer.id))") { $0.purchase }
        if state.withLock({ $0.holdsPurchases }) {
            await withCheckedContinuation { continuation in
                state.withLock { $0.heldPurchase = continuation }
            }
        }
        return try result.get()
    }

    /// True while a held purchase waits for `releasePurchase()`.
    var isHoldingPurchase: Bool {
        state.withLock { $0.heldPurchase != nil }
    }

    /// Lets a held purchase finish.
    func releasePurchase() {
        let continuation = state.withLock { state -> CheckedContinuation<Void, Never>? in
            state.holdsPurchases = false
            let held = state.heldPurchase
            state.heldPurchase = nil
            return held
        }
        continuation?.resume()
    }

    func restore() async throws(PurchaseError) -> PremiumStatus {
        try record("restore") { $0.restore }.get()
    }

    func premiumStatus() async throws(PurchaseError) -> PremiumStatus {
        try record("premiumStatus") { $0.status }.get()
    }

    func premiumStatusUpdates() -> AsyncStream<PremiumStatus> {
        let (stream, continuation) = AsyncStream.makeStream(of: PremiumStatus.self)
        let id = state.withLock { state -> Int in
            state.nextID += 1
            state.continuations[state.nextID] = continuation
            return state.nextID
        }
        continuation.onTermination = { [weak self] _ in
            self?.state.withLock { _ = $0.continuations.removeValue(forKey: id) }
        }
        return stream
    }

    func showManageSubscriptions() async throws(PurchaseError) {
        state.withLock { $0.calls.append("showManageSubscriptions") }
    }

    private func record<Value: Sendable>(
        _ call: String,
        _ result: (State) -> Result<Value, PurchaseError>
    ) -> Result<Value, PurchaseError> {
        state.withLock { state in
            state.calls.append(call)
            return result(state)
        }
    }
}

/// A cache that counts writes and can be made to fail.
final class SpyAccessCache: AccessCacheStoring {
    private struct State {
        var snapshot: AccessSnapshot?
        var saves = 0
        var history: [AccessSnapshot] = []
        var failsToLoad = false
    }

    private let state: Mutex<State>

    init(_ snapshot: AccessSnapshot? = nil, failsToLoad: Bool = false) {
        state = Mutex(State(snapshot: snapshot, failsToLoad: failsToLoad))
    }

    var snapshot: AccessSnapshot? {
        state.withLock { $0.snapshot }
    }

    var saves: Int {
        state.withLock { $0.saves }
    }

    /// Every snapshot saved, in order. The service saves after each evaluation that changed its
    /// values, so this holds every free window and `premium` status access was ever decided on.
    var history: [AccessSnapshot] {
        state.withLock { $0.history }
    }

    func load() throws -> AccessSnapshot? {
        let (snapshot, fails) = state.withLock { ($0.snapshot, $0.failsToLoad) }
        if fails {
            throw CocoaError(.fileReadCorruptFile)
        }
        return snapshot
    }

    func save(_ snapshot: AccessSnapshot) throws {
        state.withLock {
            $0.snapshot = snapshot
            $0.saves += 1
            $0.history.append(snapshot)
        }
    }

    func clear() throws {
        state.withLock { $0.snapshot = nil }
    }
}

/// Polls `condition` on the main actor until it holds or `timeout` passes (the access service's timer
/// and update stream run in their own tasks).
@MainActor
func eventually(timeout: Duration = .seconds(5), _ condition: @MainActor () -> Bool) async -> Bool {
    let deadline = ContinuousClock.now.advanced(by: timeout)
    while !condition() {
        if ContinuousClock.now >= deadline {
            return false
        }
        try? await Task.sleep(for: .milliseconds(2))
    }
    return true
}
