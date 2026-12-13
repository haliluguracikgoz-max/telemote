import Entitlements
import Foundation
@preconcurrency import RevenueCat

/// `PurchaseProviding` on RevenueCat (ADR 0002): StoreKit 2, the entitlement `premium` and the
/// annual package of the current offering (`default`). The RevenueCat app user id is the backend
/// user id. Prices always come from the App Store through RevenueCat, never from this code.
///
/// Get it from `configure(apiKey:appUserID:)` (through `PurchaseServices.make`) once at launch:
/// every method talks to the configured SDK.
struct RevenueCatPurchaseService: PurchaseProviding {
    /// The entitlement the subscription unlocks.
    static let entitlementID = "premium"
    /// The offering to use when RevenueCat reports no current offering.
    static let offeringID = "default"

    /// Configures RevenueCat (once per process) and returns the service. `appUserID` is the signed-in
    /// backend user id, or nil when signed out (RevenueCat then uses an anonymous id until `logIn`).
    @MainActor
    static func configure(apiKey: String, appUserID: String?) -> RevenueCatPurchaseService {
        if !Purchases.isConfigured {
            Purchases.logLevel = .warn
            Purchases.configure(
                with: RevenueCat.Configuration.Builder(withAPIKey: apiKey)
                    .with(appUserID: appUserID)
                    .with(storeKitVersion: .storeKit2)
                    .build()
            )
        }
        return RevenueCatPurchaseService()
    }

    /// The key RevenueCat may be configured with, or nil. App Store keys start with `appl_`.
    /// RevenueCat Test Store keys (`test_`) are accepted in DEBUG builds only: the SDK stops a
    /// release build that uses one.
    static func usableAPIKey(_ key: String?) -> String? {
        guard let key = key?.trimmingCharacters(in: .whitespacesAndNewlines), !key.isEmpty else { return nil }
        if key.hasPrefix("appl_") {
            return key
        }
        #if DEBUG
        if key.hasPrefix("test_") {
            return key
        }
        #endif
        return nil
    }

    // MARK: - Apple Ads measurement

    /// Has RevenueCat collect the Apple Ads attribution token (AdServices) while `consent` allows it
    /// (#23): right away if it does, and again each time it starts to. RevenueCat sends the token at
    /// most once per installation, for the current RevenueCat user (the backend user id once signed
    /// in). No advertising identifier is read and no tracking prompt is shown.
    ///
    /// RevenueCat has no call to stop collecting. Once started, it stays on for the rest of the run,
    /// so a later "off" takes effect at the next launch. The token normally goes out as soon as
    /// collection starts, and a token already sent cannot be recalled.
    @MainActor
    static func collectAttribution(following consent: MeasurementConsent) {
        Task { @MainActor in
            for await mayCollect in consent.mayCollectUpdates() where mayCollect && Purchases.isConfigured {
                Purchases.shared.attribution.enableAdServicesAttributionTokenCollection()
            }
        }
    }

    // MARK: - PurchaseProviding

    func logIn(appUserID: String) async throws(PurchaseError) -> PremiumStatus {
        do {
            let result = try await Purchases.shared.logIn(appUserID)
            return Self.status(from: result.customerInfo)
        } catch {
            throw Self.purchaseError(from: error)
        }
    }

    func logOut() async throws(PurchaseError) {
        do {
            _ = try await Purchases.shared.logOut()
        } catch {
            // Already anonymous (never linked, or unlinked before): nothing to undo.
            if (error as? RevenueCat.ErrorCode) == .logOutAnonymousUserError {
                return
            }
            throw Self.purchaseError(from: error)
        }
    }

    func currentOffer() async throws(PurchaseError) -> SubscriptionOffer {
        let package = try await annualPackage()
        return try Self.offer(from: package)
    }

    func purchase(_ offer: SubscriptionOffer) async throws(PurchaseError) -> PurchaseOutcome {
        let package = try await annualPackage()
        guard package.identifier == offer.id else { throw .offerUnavailable }
        do {
            let result = try await Purchases.shared.purchase(package: package)
            if result.userCancelled {
                return .cancelled
            }
            return .purchased(Self.status(from: result.customerInfo))
        } catch {
            let code = error as? RevenueCat.ErrorCode
            if code == .purchaseCancelledError {
                return .cancelled
            }
            if code == .paymentPendingError {
                return .pending
            }
            throw Self.purchaseError(from: error)
        }
    }

    func restore() async throws(PurchaseError) -> PremiumStatus {
        do {
            let info = try await Purchases.shared.restorePurchases()
            return Self.status(from: info)
        } catch {
            throw Self.purchaseError(from: error)
        }
    }

    func premiumStatus() async throws(PurchaseError) -> PremiumStatus {
        do {
            let info = try await Purchases.shared.customerInfo()
            return Self.status(from: info)
        } catch {
            throw Self.purchaseError(from: error)
        }
    }

    func premiumStatusUpdates() -> AsyncStream<PremiumStatus> {
        AsyncStream { continuation in
            let task = Task {
                // RevenueCat's stream starts with the cached customer info, then every change
                // (purchases, renewals, expiry, refunds, approved Ask to Buy purchases).
                for await info in Purchases.shared.customerInfoStream {
                    continuation.yield(Self.status(from: info))
                }
                continuation.finish()
            }
            continuation.onTermination = { _ in
                task.cancel()
            }
        }
    }

    func showManageSubscriptions() async throws(PurchaseError) {
        do {
            try await Purchases.shared.showManageSubscriptions()
        } catch {
            throw Self.purchaseError(from: error)
        }
    }

    // MARK: - Mapping

    /// The annual package of the current offering (or of `default`).
    private func annualPackage() async throws(PurchaseError) -> Package {
        let offerings: Offerings
        do {
            offerings = try await Purchases.shared.offerings()
        } catch {
            throw Self.purchaseError(from: error)
        }
        guard let package = (offerings.current ?? offerings.all[Self.offeringID])?.annual else {
            throw .offerUnavailable
        }
        return package
    }

    /// The offer the paywall shows. Only a one-year subscription is sold: anything else is reported
    /// as unavailable rather than shown with a wrong period.
    private static func offer(from package: Package) throws(PurchaseError) -> SubscriptionOffer {
        let product = package.storeProduct
        guard let period = product.subscriptionPeriod, period.unit == .year, period.value == 1 else {
            throw .offerUnavailable
        }
        return SubscriptionOffer(
            id: package.identifier,
            productID: product.productIdentifier,
            title: storeTitle(of: product),
            localizedPrice: product.localizedPriceString,
            price: product.price,
            currencyCode: product.currencyCode
        )
    }

    /// The subscription's display name from App Store Connect, localized by the App Store; nil when the
    /// store gives none (the paywall then shows its own name for it).
    private static func storeTitle(of product: StoreProduct) -> String? {
        let title = product.localizedTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        return title.isEmpty ? nil : title
    }

    /// The `premium` entitlement of `info`. `requestDate` is the server time of the response, so the
    /// access policy can tell a fresh status from an old cached one.
    private static func status(from info: CustomerInfo) -> PremiumStatus {
        guard let entitlement = info.entitlements[entitlementID] else {
            return .inactive(checkedAt: info.requestDate)
        }
        return PremiumStatus(
            isActive: entitlement.isActive,
            expiresAt: entitlement.expirationDate,
            willRenew: entitlement.willRenew,
            hasBillingIssue: entitlement.billingIssueDetectedAt != nil,
            checkedAt: info.requestDate
        )
    }

    /// The paywall's error for a RevenueCat or StoreKit failure.
    private static func purchaseError(from error: any Error) -> PurchaseError {
        guard let code = error as? RevenueCat.ErrorCode else {
            return error is URLError ? .network : .unknown
        }
        switch code {
        case .networkError, .offlineConnectionError:
            return .network
        case .purchaseNotAllowedError, .insufficientPermissionsError:
            return .notAllowed
        case .productNotAvailableForPurchaseError:
            return .offerUnavailable
        case .purchaseInvalidError:
            return .paymentFailed
        case .receiptAlreadyInUseError, .receiptInUseByOtherSubscriberError:
            return .ownedByAnotherAccount
        case .operationAlreadyInProgressForProductError:
            return .busy
        case .configurationError, .invalidCredentialsError, .invalidAppleSubscriptionKeyError:
            return .unavailable
        case .storeProblemError, .unexpectedBackendResponseError, .unknownBackendError:
            return .storeProblem
        case .invalidReceiptError, .missingReceiptFileError, .productAlreadyPurchasedError:
            return .storeProblem
        default:
            return .unknown
        }
    }
}
