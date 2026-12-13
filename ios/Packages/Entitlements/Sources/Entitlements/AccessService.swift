import Foundation
import Observation

/// The signed-in account's access (ADR 0002): the free window from the backend combined with the
/// `premium` entitlement from the purchase provider, re-evaluated by itself when the window ends or a
/// subscription lapses, and cached so that a cold start or an offline launch knows the state at once.
///
/// The app keeps one instance for its lifetime and routes on `state`:
/// `.locked` shows the hard paywall, `.freeWindow` the app with the banner, `.subscribed` the app,
/// `.unknown` a neutral progress state.
@MainActor
@Observable
public final class AccessService {
    /// The current decision. It starts from the cache, so the first frame after launch has it.
    public private(set) var state: AccessState = .unknown
    /// Seconds left in the free window, updated whenever the banner's displayed value changes; nil
    /// outside the window.
    public private(set) var freeTimeRemaining: TimeInterval?
    /// The latest `premium` status (Settings shows the renewal date and billing problems); nil before
    /// the first one arrives.
    public private(set) var premium: PremiumStatus?
    /// The signed-in account's free window; nil until the backend reported it.
    public private(set) var freeWindow: FreeWindow?
    /// The signed-in backend user id (also the RevenueCat app user id); nil when signed out.
    public private(set) var userID: String?

    @ObservationIgnored private let purchases: any PurchaseProviding
    @ObservationIgnored private let cache: any AccessCacheStoring
    @ObservationIgnored private let clock: any AccessClock
    @ObservationIgnored private let policy: AccessPolicy
    @ObservationIgnored private var serverClock = ServerClock()
    @ObservationIgnored private var timer: Task<Void, Never>?
    @ObservationIgnored private var updates: Task<Void, Never>?
    /// Purchases still have to be linked to `userID` (the last `logIn` did not succeed yet).
    @ObservationIgnored private var needsLogIn = false
    /// The account the store is on: the account signed in at launch (the store is configured with it),
    /// then the account of the last successful `logIn`. A sign-out that keeps the store linked leaves it
    /// on that account until the next sign-in's `logIn` switches it.
    @ObservationIgnored private var storeUserID: String?
    /// The `logIn` running and its account. Statuses from the update stream wait until it finished, and
    /// a second link of the same account waits for it instead of starting another.
    @ObservationIgnored private var linking: (userID: String, done: Task<PurchaseError?, Never>)?
    @ObservationIgnored private var savedSnapshot: AccessSnapshot?

    /// Restores the cached state of `signedInUserID` (the account in the Keychain at launch, nil when
    /// signed out) without waiting for anything. Call `start()` next. The purchase provider must have
    /// been made for the same account (`PurchaseServices.make` configures the store with it).
    public init(
        purchases: any PurchaseProviding,
        cache: any AccessCacheStoring,
        clock: any AccessClock,
        policy: AccessPolicy = AccessPolicy(),
        signedInUserID: String?
    ) {
        self.purchases = purchases
        self.cache = cache
        self.clock = clock
        self.policy = policy
        guard let signedInUserID else { return }
        userID = signedInUserID
        storeUserID = signedInUserID
        needsLogIn = true
        if let snapshot = try? cache.load(), snapshot.userID == signedInUserID {
            freeWindow = snapshot.freeWindow
            premium = snapshot.premium
            serverClock = snapshot.serverClock
            savedSnapshot = snapshot
        }
        let evaluation = policy.evaluate(
            freeWindow: freeWindow,
            premium: premium,
            clock: serverClock,
            reading: clock.reading()
        )
        state = evaluation.state
        freeTimeRemaining = evaluation.freeTimeRemaining
    }

    /// Starts following `premium` updates, links purchases to the signed-in account and schedules the
    /// next re-evaluation. Call once at launch.
    public func start() {
        guard updates == nil else { return }
        updates = Task { [weak self, purchases] in
            for await status in purchases.premiumStatusUpdates() {
                guard let self else { return }
                self.receive(status)
            }
        }
        evaluate()
        if userID != nil {
            Task { await self.linkAccountIfNeeded() }
        }
    }

    /// Stops the updates and the timer. The app never needs it; tests call it.
    public func stop() {
        updates?.cancel()
        updates = nil
        timer?.cancel()
        timer = nil
    }

    /// After a successful sign-in (email code verified): applies the account's free window and server
    /// time from the response, then links purchases to the account.
    public func signIn(userID: String, freeWindow: FreeWindow?, serverTime: ServerTimeSample?) async {
        if self.userID != userID {
            premium = nil
            serverClock = ServerClock()
            savedSnapshot = nil
        }
        self.userID = userID
        self.freeWindow = freeWindow
        if let serverTime {
            serverClock.record(serverTime, at: clock.reading())
        }
        needsLogIn = true
        evaluate()
        await linkAccountIfNeeded()
    }

    /// After a token refresh or `GET /v1/me` of the signed-in account. Values of another account are
    /// ignored.
    public func updateAccount(userID: String, freeWindow: FreeWindow?, serverTime: ServerTimeSample?) {
        guard userID == self.userID else { return }
        if let freeWindow {
            self.freeWindow = freeWindow
        }
        if let serverTime {
            serverClock.record(serverTime, at: clock.reading())
        }
        evaluate()
    }

    /// After sign-out, an ended session or account deletion: forgets the account's state.
    ///
    /// `keepsStoreLinked` (after the user signed out) leaves the store on the account until the next
    /// sign-in's `logIn` switches it, and pauses it (`PurchaseProviding.pause()`): nothing reaches the
    /// store meanwhile. Unlinking would put the store on an anonymous account in between (RevenueCat makes
    /// one on `logOut`), which a new account signing in next would keep as its original id (decision 4:
    /// the store's user id is the backend user id). Nothing of the old account reaches the next one
    /// either: its statuses are ignored and `linkPurchases()` links first.
    ///
    /// Otherwise (after account deletion or an ended session, whose account may be gone, and by default)
    /// purchases are unlinked: left on a deleted account, the store would bring it back with its next
    /// refresh.
    public func signOut(keepsStoreLinked: Bool = false) async {
        userID = nil
        freeWindow = nil
        premium = nil
        serverClock = ServerClock()
        needsLogIn = false
        linking = nil
        savedSnapshot = nil
        try? cache.clear()
        evaluate()
        if keepsStoreLinked {
            await purchases.pause()
        } else {
            storeUserID = nil
            try? await purchases.logOut()
        }
    }

    /// When the app returns to the foreground: links purchases if that failed before, re-reads the
    /// `premium` status and re-evaluates. Failures (offline) keep the current state.
    public func refresh() async {
        if let userID {
            if needsLogIn {
                await linkAccountIfNeeded()
            } else if let status = try? await purchases.premiumStatus(), self.userID == userID {
                apply(status)
            }
        }
        evaluate()
    }

    /// Applies a `premium` status, for example the one the paywall received after a purchase or
    /// restore. A status older than the current one is ignored, and so is every status while the store
    /// is not on the signed-in account (it would be another account's).
    public func apply(_ status: PremiumStatus) {
        guard let userID, storeUserID == userID else { return }
        if let checkedAt = status.checkedAt, let current = premium?.checkedAt, checkedAt < current {
            return
        }
        premium = status
        evaluate()
    }

    /// Links the store to the signed-in account before a purchase or a restore, so that neither runs on
    /// the account of an earlier sign-in (see `signOut(keepsStoreLinked:)`). Returns at once when the
    /// store is on the account; otherwise links it (or waits for the link running) and throws the
    /// link's failure, for example `.network` offline. Throws `.unavailable` when signed out.
    public func linkPurchases() async throws(PurchaseError) {
        guard let userID else { throw .unavailable }
        guard storeUserID != userID else { return }
        needsLogIn = true
        if let failure = await linkAccountIfNeeded() {
            throw failure
        }
        guard self.userID == userID, storeUserID == userID else { throw .unavailable }
    }

    /// Opens Apple's subscription management (Settings, "Manage subscription"), once the store is on the
    /// signed-in account (`linkPurchases()`).
    public func showManageSubscriptions() async throws(PurchaseError) {
        try await linkPurchases()
        try await purchases.showManageSubscriptions()
    }

    /// The estimated server time now (`ServerClock`).
    public func serverNow() -> Date {
        serverClock.now(at: clock.reading())
    }

    // MARK: - Private

    /// A status from the update stream: the store's account's. It counts only while the store is on the
    /// signed-in account and no link is running (during a sign-in it is the previous account's).
    /// Internal, not private, for the tests.
    func receive(_ status: PremiumStatus) {
        guard linking == nil else { return }
        apply(status)
    }

    /// Links purchases to the signed-in account unless they are: runs `logIn`, or waits for the one
    /// running. Returns its failure (offline, purchases unavailable), nil otherwise.
    @discardableResult
    private func linkAccountIfNeeded() async -> PurchaseError? {
        guard needsLogIn, let userID else { return nil }
        let done: Task<PurchaseError?, Never>
        if let linking, linking.userID == userID {
            done = linking.done
        } else {
            done = Task { [purchases] () async -> PurchaseError? in
                do throws(PurchaseError) {
                    let status = try await purchases.logIn(appUserID: userID)
                    self.didLink(userID, status: status)
                    return nil
                } catch {
                    // Offline or purchases unavailable: keep the cached status; `refresh()` tries again.
                    return error
                }
            }
            linking = (userID: userID, done: done)
        }
        let failure = await done.value
        // Whoever resumes first ends it, so that statuses count again as soon as the link finished.
        if linking?.done == done {
            linking = nil
        }
        return failure
    }

    /// A `logIn` for `linkedUserID` succeeded: the store is on that account now, even if it signed out
    /// meanwhile. Another account signed in since then has to be linked again.
    private func didLink(_ linkedUserID: String, status: PremiumStatus) {
        storeUserID = linkedUserID
        guard userID == linkedUserID else {
            needsLogIn = userID != nil
            return
        }
        needsLogIn = false
        apply(status)
    }

    private func evaluate() {
        let serverNow = serverClock.advance(to: clock.reading())
        let evaluation = policy.evaluate(
            freeWindow: userID == nil ? nil : freeWindow,
            premium: userID == nil ? nil : premium,
            serverNow: serverNow
        )
        if state != evaluation.state {
            state = evaluation.state
        }
        if freeTimeRemaining != evaluation.freeTimeRemaining {
            freeTimeRemaining = evaluation.freeTimeRemaining
        }
        scheduleNextEvaluation(after: evaluation, serverNow: serverNow)
        persist()
    }

    /// Wakes up when the state changes by itself (window end, subscription lapse) or when the banner's
    /// displayed time left changes, whichever comes first.
    private func scheduleNextEvaluation(after evaluation: AccessEvaluation, serverNow: Date) {
        timer?.cancel()
        timer = nil
        guard updates != nil else { return }
        var delays: [TimeInterval] = []
        if let nextChange = evaluation.nextChange {
            delays.append(nextChange.timeIntervalSince(serverNow))
        }
        if let remaining = evaluation.freeTimeRemaining {
            delays += FreeTimeLeft.timeUntilChange(remaining: remaining).map { [$0] } ?? []
        }
        guard let delay = delays.min() else { return }
        let duration = Duration.seconds(max(delay, 0.001))
        timer = Task { [weak self, clock] in
            do {
                try await clock.sleep(for: duration)
            } catch {
                return
            }
            self?.evaluate()
        }
    }

    private func persist() {
        guard let userID else { return }
        let snapshot = AccessSnapshot(
            userID: userID,
            freeWindow: freeWindow,
            premium: premium,
            serverClock: serverClock
        )
        guard snapshot != savedSnapshot else { return }
        do {
            try cache.save(snapshot)
            savedSnapshot = snapshot
        } catch {
            // Best effort: the next change saves again.
        }
    }
}
