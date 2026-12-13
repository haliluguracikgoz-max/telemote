import Entitlements
import Foundation
@preconcurrency import RevenueCat
import StoreKit

/// The RevenueCat SDK as the app's `StoreSDK` (ADR 0002): StoreKit 2, the entitlement `premium` and the
/// annual package of the current offering (`default`). Prices always come from the App Store, never
/// from this code.
///
/// Each call goes straight to RevenueCat; `StorePurchaseProvider` (through `PurchaseServices.make`)
/// decides when. RevenueCat is configured only with a backend user id (decision 4), and nothing reaches
/// it while no account is signed in: the price then comes from `appStoreOffer()`.
struct RevenueCatStore: StoreSDK {
    /// The entitlement the subscription unlocks.
    static let entitlementID = "premium"
    /// The offering to use when RevenueCat reports no current offering.
    static let offeringID = "default"
    /// The one subscription sold (ADR 0002). Its price comes from StoreKit while nobody is signed in.
    static let productID = "app.telemote.premium.annual"

    /// A usable RevenueCat key (`usableAPIKey(_:)`).
    let apiKey: String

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

    // MARK: - StoreSDK

    @MainActor
    func configure(appUserID: String) {
        // Once per process: the app's one provider configures once, with a backend user id.
        guard !Purchases.isConfigured else { return }
        Purchases.logLevel = .warn
        Purchases.configure(
            with: RevenueCat.Configuration.Builder(withAPIKey: apiKey)
                .with(appUserID: appUserID)
                .with(storeKitVersion: .storeKit2)
                .build()
        )
    }

    func logIn(appUserID: String) async throws(PurchaseError) -> PremiumStatus {
        try Self.requireConfigured()
        do {
            let result = try await Purchases.shared.logIn(appUserID)
            return Self.status(from: result.customerInfo)
        } catch {
            throw Self.purchaseError(from: error)
        }
    }

    func logOut() async throws(PurchaseError) {
        try Self.requireConfigured()
        do {
            _ = try await Purchases.shared.logOut()
        } catch {
            // Already anonymous (unlinked before): nothing to undo.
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
        // Matched by product: an offer read from the App Store while nobody was signed in has no package.
        guard package.storeProduct.productIdentifier == offer.productID else { throw .offerUnavailable }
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
        try Self.requireConfigured()
        do {
            let info = try await Purchases.shared.restorePurchases()
            return Self.status(from: info)
        } catch {
            throw Self.purchaseError(from: error)
        }
    }

    func premiumStatus() async throws(PurchaseError) -> PremiumStatus {
        try Self.requireConfigured()
        do {
            let info = try await Purchases.shared.customerInfo()
            return Self.status(from: info)
        } catch {
            throw Self.purchaseError(from: error)
        }
    }

    func premiumStatusUpdates() -> AsyncStream<PremiumStatus> {
        AsyncStream { continuation in
            guard Purchases.isConfigured else {
                continuation.finish()
                return
            }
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
        try Self.requireConfigured()
        do {
            try await Purchases.shared.showManageSubscriptions()
        } catch {
            throw Self.purchaseError(from: error)
        }
    }

    @MainActor
    func enableAttribution() {
        guard Purchases.isConfigured else { return }
        Purchases.shared.attribution.enableAdServicesAttributionTokenCollection()
    }

    /// `Purchases.shared` stops the app while RevenueCat is not configured, so the calls fail instead.
    /// `StorePurchaseProvider` configures before every other call: this only guards against a crash.
    private static func requireConfigured() throws(PurchaseError) {
        guard Purchases.isConfigured else {
            throw .unavailable
        }
    }
}

// MARK: - The price while nobody is signed in

extension RevenueCatStore {
    /// The annual offer straight from StoreKit, for its price while no account is signed in (the sign-in
    /// screen's notice), when RevenueCat is not called. As with RevenueCat's offer, only a one-year
    /// subscription is shown.
    static func appStoreOffer() async throws(PurchaseError) -> SubscriptionOffer {
        let products: [StoreKit.Product]
        do {
            products = try await StoreKit.Product.products(for: [productID])
        } catch {
            throw storeKitError(from: error)
        }
        guard let product = products.first(where: { $0.id == productID }) else {
            throw .offerUnavailable
        }
        guard let period = product.subscription?.subscriptionPeriod, period.unit == .year, period.value == 1 else {
            throw .offerUnavailable
        }
        let title = product.displayName.trimmingCharacters(in: .whitespacesAndNewlines)
        return SubscriptionOffer(
            id: product.id,
            productID: product.id,
            title: title.isEmpty ? nil : title,
            localizedPrice: product.displayPrice,
            price: product.price,
            currencyCode: product.priceFormatStyle.currencyCode
        )
    }

    /// The error for a failure of StoreKit's own product request.
    private static func storeKitError(from error: any Error) -> PurchaseError {
        switch error as? StoreKit.StoreKitError {
        case .networkError?:
            return .network
        case .notAvailableInStorefront?:
            return .offerUnavailable
        default:
            return error is URLError ? .network : .storeProblem
        }
    }
}

// MARK: - Mapping

extension RevenueCatStore {
    /// The annual package of the current offering (or of `default`).
    private func annualPackage() async throws(PurchaseError) -> Package {
        try Self.requireConfigured()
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
