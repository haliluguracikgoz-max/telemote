import Foundation

/// `PurchaseProviding` over the store SDK (RevenueCat in the app). It keeps the SDK to backend user ids
/// (decision 4), and away from the time when nobody is signed in:
///
/// - The SDK is configured only with a backend user id: at launch when an account is signed in,
///   otherwise at the first `logIn`. A new installation never makes up an anonymous id, which a later
///   `logIn` would keep as the customer's original app user id.
/// - While no account is signed in (since launch, or after `pause()`), nothing reaches the SDK: the offer
///   comes from the App Store directly (`appStoreOffer`), the SDK's status stream is not followed, Apple
///   Ads attribution waits for the next `logIn`, and the calls that need an account fail with
///   `.unavailable`. The same holds while the switch to the next account has not succeeded: the SDK is
///   still on the previous one. (The first sign-in of a run configures the SDK with the account's id, so
///   from then on the SDK is on it, even when that `logIn` fails.)
/// - `logOut()` (account deletion, an ended session) unlinks: the SDK moves to an anonymous id of its
///   own and never fetches the old account again, even when the account's `logIn` was still running.
///
/// The app makes one per process (`PurchaseServices.make`): the SDK is configured only once.
public struct StorePurchaseProvider: PurchaseProviding {
    private let sdk: any StoreSDK
    private let link: StoreLink
    private let appStoreOffer: @Sendable () async throws(PurchaseError) -> SubscriptionOffer

    /// Configures the SDK right away with `signedInUserID`, the account signed in at launch. When nobody
    /// is signed in (nil), the first `logIn` configures it.
    @MainActor
    public init(
        sdk: any StoreSDK,
        signedInUserID: String?,
        appStoreOffer: @escaping @Sendable () async throws(PurchaseError) -> SubscriptionOffer
    ) {
        self.sdk = sdk
        self.appStoreOffer = appStoreOffer
        link = StoreLink(sdk: sdk)
        if let signedInUserID {
            link.configureIfNeeded(appUserID: signedInUserID)
        }
    }

    /// Has the SDK collect the Apple Ads attribution token (#23) once `consent` allows it, for a signed-in
    /// account only: consent given while nobody is signed in takes effect at the next `logIn`. The SDK
    /// sends the token at most once per installation and has no call to stop collecting, so a later "off"
    /// takes effect at the next launch. No advertising identifier is read.
    @MainActor
    public func collectAttribution(following consent: MeasurementConsent) {
        let link = link
        let mayCollectUpdates = consent.mayCollectUpdates()
        Task { @MainActor in
            for await mayCollect in mayCollectUpdates where mayCollect {
                link.allowAttribution()
            }
        }
    }

    // MARK: - PurchaseProviding

    public func logIn(appUserID: String) async throws(PurchaseError) -> PremiumStatus {
        // Signed out since launch: the SDK is configured here, with the account's id, so the customer's
        // original app user id is the backend id. Later sign-ins switch to theirs, which merges nothing.
        let attempt = await link.startLogIn(appUserID: appUserID)
        let status = try await sdk.logIn(appUserID: appUserID)
        switch await link.finishLogIn(attempt) {
        case .linked:
            return status
        case .mustUnlink:
            // The account was deleted, or its session ended, while the call ran: the SDK must not stay on it.
            try? await sdk.logOut()
            throw .unavailable
        }
    }

    public func logOut() async throws(PurchaseError) {
        // Not on the account (signed out since launch, or its `logIn` failed): nothing to unlink.
        guard await link.unlink() else { return }
        try await sdk.logOut()
    }

    public func pause() async {
        await link.pause()
    }

    public func currentOffer() async throws(PurchaseError) -> SubscriptionOffer {
        // Nobody signed in (the sign-in screen's notice): the price straight from the App Store.
        guard await link.isActive else {
            return try await appStoreOffer()
        }
        return try await sdk.currentOffer()
    }

    public func purchase(_ offer: SubscriptionOffer) async throws(PurchaseError) -> PurchaseOutcome {
        try await requireAccount()
        return try await sdk.purchase(offer)
    }

    public func restore() async throws(PurchaseError) -> PremiumStatus {
        try await requireAccount()
        return try await sdk.restore()
    }

    public func premiumStatus() async throws(PurchaseError) -> PremiumStatus {
        try await requireAccount()
        return try await sdk.premiumStatus()
    }

    public func premiumStatusUpdates() -> AsyncStream<PremiumStatus> {
        let (updates, continuation) = AsyncStream.makeStream(of: PremiumStatus.self)
        let task = Task { [link] in
            // The SDK's stream is followed only while an account is signed in: a sign-out ends it, and
            // the next successful `logIn` starts a new one, which begins with that account's status.
            while await link.waitUntilActive() {
                await withTaskGroup(of: Void.self) { group in
                    group.addTask {
                        guard let statuses = await link.statusUpdates() else { return }
                        for await status in statuses {
                            // Not even one status after a sign-out, before this task is cancelled.
                            guard await link.isActive else { return }
                            continuation.yield(status)
                        }
                    }
                    await link.waitUntilInactive()
                    group.cancelAll()
                }
            }
            continuation.finish()
        }
        continuation.onTermination = { _ in
            task.cancel()
        }
        return updates
    }

    public func showManageSubscriptions() async throws(PurchaseError) {
        try await requireAccount()
        try await sdk.showManageSubscriptions()
    }

    /// The calls that need an account fail while none is linked, rather than reach the SDK. Only a
    /// signed-in account's screens make them.
    private func requireAccount() async throws(PurchaseError) {
        guard await link.isActive else {
            throw .unavailable
        }
    }
}

/// A `logIn` that started, with what had happened before it.
private struct LogInAttempt: Sendable {
    let userID: String
    let number: Int
    let signOuts: Int
    let unlinks: Int
}

/// What a successful `logIn` leaves to do.
private enum LogInEnd {
    /// Nothing: its account is the active one, or a sign-out that keeps the link came meanwhile.
    case linked
    /// The account was unlinked while the call ran: the SDK is on it again and must unlink it.
    case mustUnlink
}

/// Where the SDK stands in this process.
@MainActor
private final class StoreLink {
    private enum State: Equatable {
        /// Not configured: nobody signed in since launch.
        case unconfigured
        /// Configured and on `userID`, the signed-in account.
        case active(userID: String)
        /// Configured, with no signed-in account linked: after `pause()` (or a failed `logIn`) the SDK is
        /// still on an account that signed out, after `unlink()` on an anonymous id of its own.
        case idle
    }

    private let sdk: any StoreSDK
    private var state = State.unconfigured
    /// `logIn` calls started so far: only the latest one may decide the active account.
    private var logIns = 0
    /// Sign-outs so far (`pause()`, `unlink()`): a `logIn` that finishes after one does not bring its
    /// account back.
    private var signOuts = 0
    /// Unlinks so far.
    private var unlinks = 0
    private var allowsAttribution = false
    private var collectsAttribution = false
    /// Tasks waiting for the next state change.
    private var waiting: [AsyncStream<Void>.Continuation] = []

    init(sdk: any StoreSDK) {
        self.sdk = sdk
    }

    /// True while a signed-in account's calls may reach the SDK.
    var isActive: Bool {
        if case .active = state {
            return true
        }
        return false
    }

    /// Configures the SDK with `appUserID` unless it is configured; that account is the active one then.
    func configureIfNeeded(appUserID: String) {
        guard state == .unconfigured else { return }
        sdk.configure(appUserID: appUserID)
        activate(appUserID)
    }

    func startLogIn(appUserID: String) -> LogInAttempt {
        configureIfNeeded(appUserID: appUserID)
        logIns += 1
        return LogInAttempt(userID: appUserID, number: logIns, signOuts: signOuts, unlinks: unlinks)
    }

    /// After a successful `logIn`: the SDK is on the attempt's account, which becomes the active one
    /// unless it signed out meanwhile. A newer `logIn` decides instead of an older one.
    func finishLogIn(_ attempt: LogInAttempt) -> LogInEnd {
        guard attempt.number == logIns else { return .linked }
        if attempt.signOuts == signOuts {
            activate(attempt.userID)
            return .linked
        }
        return attempt.unlinks == unlinks ? .linked : .mustUnlink
    }

    func pause() {
        signOuts += 1
        if isActive {
            change(to: .idle)
        }
    }

    /// Before `logOut()`: true when the SDK is on the signed-in account and so must unlink it now. A
    /// `logIn` still running for it unlinks when it ends (`finishLogIn`).
    func unlink() -> Bool {
        signOuts += 1
        unlinks += 1
        guard isActive else { return false }
        change(to: .idle)
        return true
    }

    func allowAttribution() {
        allowsAttribution = true
        startAttributionIfAllowed()
    }

    /// The SDK's status stream while an account is active, nil otherwise: checked and started in one
    /// step, so that no sign-out comes in between.
    func statusUpdates() -> AsyncStream<PremiumStatus>? {
        guard isActive else { return nil }
        return sdk.premiumStatusUpdates()
    }

    /// Returns true once an account is active (at once when one is), false when the task is cancelled.
    func waitUntilActive() async -> Bool {
        while !Task.isCancelled {
            if isActive {
                return true
            }
            for await _ in nextStateChange() {}
        }
        return false
    }

    /// Returns once no account is active any more, or when the task is cancelled.
    func waitUntilInactive() async {
        while isActive, !Task.isCancelled {
            for await _ in nextStateChange() {}
        }
    }

    /// A stream that sends nothing and ends at the next state change, or when its task is cancelled.
    /// Registered in the same step as the caller's check of the state, so no change is missed.
    private func nextStateChange() -> AsyncStream<Void> {
        let (change, continuation) = AsyncStream<Void>.makeStream()
        waiting.append(continuation)
        return change
    }

    private func activate(_ userID: String) {
        change(to: .active(userID: userID))
        startAttributionIfAllowed()
    }

    private func change(to newState: State) {
        state = newState
        let waiters = waiting
        waiting = []
        for continuation in waiters {
            continuation.finish()
        }
    }

    private func startAttributionIfAllowed() {
        guard allowsAttribution, !collectsAttribution, isActive else { return }
        collectsAttribution = true
        sdk.enableAttribution()
    }
}
