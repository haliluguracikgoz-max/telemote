import Foundation

/// The account's free window (ADR 0002): 24 hours from the first successful sign-in, as the backend
/// reports it. Both instants are server time.
public struct FreeWindow: Codable, Hashable, Sendable {
    /// The account's first successful sign-in (`firstLoginAt`); nil when the server did not send it.
    public var startsAt: Date?
    /// When the window ends (`trialEndsAt`). Access is allowed strictly before this instant.
    public var endsAt: Date

    public init(startsAt: Date? = nil, endsAt: Date) {
        self.startsAt = startsAt
        self.endsAt = endsAt
    }
}

/// The server's clock as one backend response showed it.
public struct ServerTimeSample: Codable, Hashable, Sendable {
    /// `serverTime` from the response body.
    public var serverTime: Date
    /// The device's wall clock when the response arrived.
    public var receivedAt: Date

    public init(serverTime: Date, receivedAt: Date) {
        self.serverTime = serverTime
        self.receivedAt = receivedAt
    }

    /// Server time minus device time, in seconds.
    public var offset: TimeInterval { serverTime.timeIntervalSince(receivedAt) }
}

/// The `premium` entitlement as the purchase provider (RevenueCat) last reported it.
public struct PremiumStatus: Codable, Hashable, Sendable {
    /// RevenueCat's verdict (`EntitlementInfo.isActive`): true during Apple's billing grace period,
    /// false during the billing retry that follows it, false after expiry, refund or revocation, and
    /// false when the entitlement is missing.
    public var isActive: Bool
    /// The end of the current period (`expirationDate`; during a billing grace period, the end of the
    /// grace period). Nil for an entitlement that never expires, or when there is none.
    public var expiresAt: Date?
    /// The subscription renews at `expiresAt` (`willRenew`).
    public var willRenew: Bool
    /// The store reported a billing problem (`billingIssueDetectedAt`).
    public var hasBillingIssue: Bool
    /// Server time of the response this status comes from (`CustomerInfo.requestDate`).
    public var checkedAt: Date?

    public init(
        isActive: Bool,
        expiresAt: Date? = nil,
        willRenew: Bool = false,
        hasBillingIssue: Bool = false,
        checkedAt: Date? = nil
    ) {
        self.isActive = isActive
        self.expiresAt = expiresAt
        self.willRenew = willRenew
        self.hasBillingIssue = hasBillingIssue
        self.checkedAt = checkedAt
    }

    /// No `premium` entitlement at all (never subscribed, or nothing to restore).
    public static func inactive(checkedAt: Date? = nil) -> PremiumStatus {
        PremiumStatus(isActive: false, checkedAt: checkedAt)
    }

    /// Active while the store retries a failed renewal (Apple's billing grace period).
    public var isInBillingGracePeriod: Bool { isActive && hasBillingIssue }

    /// A subscription existed at some point (an expired, refunded or revoked one keeps its end date).
    var hadSubscription: Bool { expiresAt != nil }
}

/// Whether the signed-in account may use the app (ADR 0002).
public enum AccessState: Hashable, Sendable {
    /// Nothing is known yet: no cached state and no response since sign-in. The app shows a neutral
    /// progress state, not the paywall.
    case unknown
    /// Inside the free window, which ends at `endsAt` (server time). The time left is
    /// `AccessService.freeTimeRemaining`.
    case freeWindow(endsAt: Date)
    /// The `premium` entitlement is active (a billing grace period counts as active).
    case subscribed
    /// No access: the app shows the hard paywall.
    case locked(LockReason)

    /// True when the app's features may be used.
    public var allowsAccess: Bool {
        switch self {
        case .freeWindow, .subscribed:
            return true
        case .unknown, .locked:
            return false
        }
    }
}

/// Why access is locked, so the paywall can say it honestly.
public enum LockReason: Hashable, Sendable {
    /// The free window ended and there is no active subscription.
    case freeWindowEnded
    /// A subscription existed and ended (expired, refunded or revoked).
    case subscriptionEnded
}

/// The subscription the paywall offers: one package of the current RevenueCat offering.
public struct SubscriptionOffer: Hashable, Sendable, Identifiable {
    /// Identifies the offer: the RevenueCat package identifier, or the product id when the price was
    /// read from the App Store directly while nobody was signed in (`StorePurchaseProvider`).
    public var id: String
    /// The store product, `app.telemote.premium.annual`: `PurchaseProviding.purchase(_:)` buys it.
    public var productID: String
    /// The subscription's name as the App Store shows it (its localized display name in App Store
    /// Connect); nil when the store gives none. Guideline 3.1.2 asks for the subscription's title on the
    /// purchase screen.
    public var title: String?
    /// The price as the App Store formats it for the user's storefront, for example "3,99 €". Never
    /// build a price string yourself; inside a sentence use `inlinePrice`.
    public var localizedPrice: String
    /// The price as a number, in `currencyCode`.
    public var price: Decimal
    /// ISO 4217 currency code, for example "EUR"; nil when the store does not say.
    public var currencyCode: String?
    /// How long one subscription period lasts (one year).
    public var period: SubscriptionPeriod

    public init(
        id: String,
        productID: String,
        title: String? = nil,
        localizedPrice: String,
        price: Decimal,
        currencyCode: String? = nil,
        period: SubscriptionPeriod = .oneYear
    ) {
        self.id = id
        self.productID = productID
        self.title = title
        self.localizedPrice = localizedPrice
        self.price = price
        self.currencyCode = currencyCode
        self.period = period
    }
}

/// The length of one subscription period.
public struct SubscriptionPeriod: Hashable, Sendable {
    public enum Unit: String, Hashable, Sendable {
        case day
        case week
        case month
        case year
    }

    public var value: Int
    public var unit: Unit

    public init(value: Int, unit: Unit) {
        self.value = value
        self.unit = unit
    }

    /// One year, the only period Telemote sells.
    public static let oneYear = SubscriptionPeriod(value: 1, unit: .year)
}

/// How a purchase ended.
public enum PurchaseOutcome: Hashable, Sendable {
    /// The App Store charged the user; the entitlement as RevenueCat reports it after the purchase.
    case purchased(PremiumStatus)
    /// The user closed the App Store sheet. Not an error.
    case cancelled
    /// Waiting for approval (Ask to Buy) or extra authentication; the status updates report the result.
    case pending
}

/// Why a store operation failed. The paywall maps each case to a localized message.
public enum PurchaseError: Error, Hashable, Sendable {
    /// Purchases are not set up in this build (no RevenueCat API key) or the SDK is not configured.
    case unavailable
    /// The device does not allow purchases (Screen Time or device management).
    case notAllowed
    /// The store has no annual offer to show (offering, package or product missing or not approved).
    case offerUnavailable
    /// No connection to the App Store or to RevenueCat.
    case network
    /// The App Store reported a problem; trying again later may work.
    case storeProblem
    /// The payment did not go through (payment method declined or invalid).
    case paymentFailed
    /// The purchases of this Apple Account belong to another Telemote account.
    case ownedByAnotherAccount
    /// The purchase went through but the `premium` entitlement is not active yet; Restore may fix it.
    case activationFailed
    /// Another purchase or restore is still running.
    case busy
    /// Anything else.
    case unknown
}
