import Entitlements
import Foundation

/// What the plan section reads from the access service (ADR 0002). `AccessService` provides it;
/// tests use a fake.
@MainActor
public protocol PlanStatusSource: AnyObject {
    /// The access decision.
    var state: AccessState { get }
    /// The latest `premium` status: the renewal date and billing problems.
    var premium: PremiumStatus? { get }
    /// Seconds left in the free window; nil outside it.
    var freeTimeRemaining: TimeInterval? { get }
}

extension AccessService: PlanStatusSource {}

/// The store actions of the plan section. The app implements them with the paywall and the
/// purchase service; failures are `PurchaseError`s.
public struct SubscriptionActions {
    /// Shows the paywall (closable while the free window runs).
    public var openPaywall: @MainActor () -> Void
    /// Restores earlier purchases of the device's Apple Account and returns the resulting `premium`
    /// status. The app also passes it to `AccessService.apply`.
    public var restorePurchases: @MainActor () async throws -> PremiumStatus
    /// Opens Apple's subscription management (`AccessService.showManageSubscriptions()`).
    public var manageSubscription: @MainActor () async throws -> Void

    public init(
        openPaywall: @escaping @MainActor () -> Void,
        restorePurchases: @escaping @MainActor () async throws -> PremiumStatus,
        manageSubscription: @escaping @MainActor () async throws -> Void
    ) {
        self.openPaywall = openPaywall
        self.restorePurchases = restorePurchases
        self.manageSubscription = manageSubscription
    }
}

/// The account's plan as the settings screen shows it.
public enum PlanStatus: Hashable, Sendable {
    /// Nothing is known yet: no cached state and no response since sign-in.
    case checking
    /// Inside the free window, with the time left as the free-window banner words it (nil in the
    /// window's last moment).
    case freeWindow(timeLeft: FreeTimeLeft?)
    /// The annual subscription is active.
    case subscribed(SubscriptionDetails)
    /// No access.
    case locked(LockReason)

    init(state: AccessState, premium: PremiumStatus?, freeTimeRemaining: TimeInterval?) {
        switch state {
        case .unknown:
            self = .checking
        case .freeWindow:
            self = .freeWindow(timeLeft: freeTimeRemaining.flatMap { FreeTimeLeft(remaining: $0) })
        case .subscribed:
            self = .subscribed(SubscriptionDetails(premium))
        case .locked(let reason):
            self = .locked(reason)
        }
    }
}

/// An active subscription's current period, as the settings screen shows it.
public struct SubscriptionDetails: Hashable, Sendable {
    /// The end of the current period: the renewal date when `willRenew`; nil when unknown.
    public var periodEndsAt: Date?
    /// The subscription renews at `periodEndsAt`; false when it ends then.
    public var willRenew: Bool
    /// The store could not charge the payment method (Apple's billing grace period).
    public var hasBillingIssue: Bool

    public init(periodEndsAt: Date? = nil, willRenew: Bool = false, hasBillingIssue: Bool = false) {
        self.periodEndsAt = periodEndsAt
        self.willRenew = willRenew
        self.hasBillingIssue = hasBillingIssue
    }

    init(_ premium: PremiumStatus?) {
        self.init(
            periodEndsAt: premium?.expiresAt,
            willRenew: premium?.willRenew ?? false,
            hasBillingIssue: premium?.hasBillingIssue ?? false
        )
    }
}

/// The outcome of the last store action in the plan section.
public enum PlanMessage: Hashable, Sendable {
    /// Restore found an active subscription.
    case restored
    /// The Apple Account has no active subscription to restore.
    case nothingToRestore
    /// Restoring purchases or opening subscription management failed.
    case failed(PurchaseError)

    /// The message for an error a store action threw; nil when the task was cancelled.
    init?(failure error: any Error) {
        if error is CancellationError {
            return nil
        }
        self = .failed(error as? PurchaseError ?? .unknown)
    }
}

extension SettingsModel {
    /// The plan section's content; nil when the app passed no plan source (the section is hidden).
    public var plan: PlanStatus? {
        guard let planSource else { return nil }
        return PlanStatus(
            state: planSource.state,
            premium: planSource.premium,
            freeTimeRemaining: planSource.freeTimeRemaining
        )
    }

    /// Subscribe shows during the free window and once access is locked.
    public var canSubscribe: Bool {
        guard subscription != nil, let plan else { return false }
        switch plan {
        case .freeWindow, .locked:
            return true
        case .checking, .subscribed:
            return false
        }
    }

    /// Manage subscription shows while the subscription is active.
    public var canManageSubscription: Bool {
        guard subscription != nil, let plan else { return false }
        if case .subscribed = plan {
            return true
        }
        return false
    }

    /// Restore purchases shows whenever the subscription is not active.
    public var showsRestore: Bool {
        guard subscription != nil, let plan else { return false }
        if case .subscribed = plan {
            return false
        }
        return true
    }

    /// Restore purchases can be tapped now.
    public var canRestore: Bool { showsRestore && !isRestoring && !isDeleting }

    /// Opens the paywall.
    public func subscribe() {
        guard canSubscribe, let subscription else { return }
        planMessage = nil
        subscription.openPaywall()
    }

    /// Restores earlier purchases; the outcome shows in `planMessage`.
    public func restorePurchases() async {
        guard canRestore, let subscription else { return }
        planMessage = nil
        isRestoring = true
        defer { isRestoring = false }
        do {
            let status = try await subscription.restorePurchases()
            planMessage = status.isActive ? .restored : .nothingToRestore
        } catch {
            planMessage = PlanMessage(failure: error)
        }
    }

    /// Opens Apple's subscription management; a failure shows in `planMessage`.
    public func manageSubscription() async {
        guard canManageSubscription, let subscription else { return }
        planMessage = nil
        do {
            try await subscription.manageSubscription()
        } catch {
            planMessage = PlanMessage(failure: error)
        }
    }

    /// Hides the plan message.
    public func dismissPlanMessage() {
        planMessage = nil
    }
}
