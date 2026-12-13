import BackendClient
import Entitlements
import Foundation

/// Builds the purchase provider and the access service at launch (ADR 0002).
enum PurchaseServices {
    /// The purchase provider for this launch:
    /// - DEBUG builds with `usesStub` (`--stub-purchases`, always on with the stub backend): the
    ///   in-process `StubPurchaseProvider`, so made-up accounts never reach RevenueCat.
    /// - A usable RevenueCat key: `StorePurchaseProvider` over RevenueCat (`RevenueCatStore`).
    ///   RevenueCat is configured here with the signed-in backend user id, or at the first sign-in when
    ///   nobody is signed in, never with an anonymous id (decision 4); while nobody is signed in, nothing
    ///   reaches it and the price comes from StoreKit.
    /// - No usable key: `UnavailablePurchases`, so the paywall explains it instead of crashing.
    ///
    /// `measurement` is the app's Apple Ads measurement consent (#23): RevenueCat collects the
    /// attribution token for a signed-in account while it allows it. The stub and a build without a key
    /// never collect.
    ///
    /// Call it once, on the main actor, before anything else touches purchases.
    @MainActor
    static func make(
        apiKey: String?,
        appUserID: String?,
        usesStub: Bool,
        measurement: MeasurementConsent? = nil
    ) -> any PurchaseProviding {
        #if DEBUG
        if usesStub {
            return StubPurchaseProvider()
        }
        #endif
        guard let key = RevenueCatStore.usableAPIKey(apiKey) else {
            return UnavailablePurchases()
        }
        let provider = StorePurchaseProvider(
            sdk: RevenueCatStore(apiKey: key),
            signedInUserID: appUserID,
            appStoreOffer: { () async throws(PurchaseError) -> SubscriptionOffer in
                try await RevenueCatStore.appStoreOffer()
            }
        )
        if let measurement {
            provider.collectAttribution(following: measurement)
        }
        return provider
    }

    /// The app's access service: the cache lives in `directory` (`access-cache.json`, no personal
    /// data) and the clock is the device's. Call `start()` on it next.
    @MainActor
    static func makeAccessService(
        purchases: any PurchaseProviding,
        directory: URL,
        signedInUserID: String?
    ) -> AccessService {
        AccessService(
            purchases: purchases,
            cache: FileAccessCache(fileURL: directory.appending(path: "access-cache.json")),
            clock: SystemAccessClock(),
            signedInUserID: signedInUserID
        )
    }
}

/// The purchase provider of a build without a usable RevenueCat key: every store call fails with
/// `PurchaseError.unavailable`, so the paywall says purchases are unavailable and nothing crashes.
struct UnavailablePurchases: PurchaseProviding {
    func logIn(appUserID: String) async throws(PurchaseError) -> PremiumStatus {
        throw .unavailable
    }

    func logOut() async throws(PurchaseError) {}

    func currentOffer() async throws(PurchaseError) -> SubscriptionOffer {
        throw .unavailable
    }

    func purchase(_ offer: SubscriptionOffer) async throws(PurchaseError) -> PurchaseOutcome {
        throw .unavailable
    }

    func restore() async throws(PurchaseError) -> PremiumStatus {
        throw .unavailable
    }

    func premiumStatus() async throws(PurchaseError) -> PremiumStatus {
        throw .unavailable
    }

    func premiumStatusUpdates() -> AsyncStream<PremiumStatus> {
        AsyncStream { continuation in
            continuation.finish()
        }
    }

    func showManageSubscriptions() async throws(PurchaseError) {
        throw .unavailable
    }
}

// MARK: - Backend values

extension FreeWindow {
    /// The account's free window as the backend reports it (`firstLoginAt`, `trialEndsAt`); nil
    /// before the backend sent it.
    init?(user: BackendUser) {
        guard let endsAt = user.trialEndsAt else { return nil }
        self.init(startsAt: user.firstLoginAt, endsAt: endsAt)
    }
}

extension ServerTimeSample {
    /// The server clock of one backend response.
    init(_ observation: ServerTimeObservation) {
        self.init(serverTime: observation.serverTime, receivedAt: observation.receivedAt)
    }
}

@MainActor
extension AccessService {
    /// Starts the signed-in account's access after a sign-in (`SessionChange.signedIn`, then
    /// `.synced`): its free window, the server clock and the purchases linked to its id.
    func signIn(user: BackendUser, serverTime: ServerTimeObservation?) async {
        await signIn(
            userID: user.id,
            freeWindow: FreeWindow(user: user),
            serverTime: serverTime.map { ServerTimeSample($0) }
        )
    }

    /// Takes the account's latest values: from a backend response (`SessionChange.synced`), or at
    /// launch from the stored session, so the free window is known offline. Values of an account
    /// other than the signed-in one are ignored.
    func sync(user: BackendUser, serverTime: ServerTimeObservation?) {
        updateAccount(
            userID: user.id,
            freeWindow: FreeWindow(user: user),
            serverTime: serverTime.map { ServerTimeSample($0) }
        )
    }
}
