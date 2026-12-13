import Foundation

/// The access decision of ADR 0002, as a pure function of its inputs: the free window from the
/// backend, the server clock, the device clock and the `premium` status from RevenueCat.
///
/// - Access is allowed while the server time is strictly before `trialEndsAt`, or while `premium`
///   is active. A billing grace period counts as active.
/// - Expiry, refund, revocation and the billing retry after a grace period end access as soon as
///   RevenueCat reports them; a recovered renewal brings it back with the next status.
/// - A status cached before its expiry date keeps counting for at most `staleStatusGrace` after it was
///   checked (RevenueCat's own rule for an outdated request date), measured in server time so a
///   changed device clock cannot stretch it.
public struct AccessPolicy: Hashable, Sendable {
    /// RevenueCat's `CustomerInfo.requestDateGracePeriod`: 3 days.
    public static let revenueCatRequestDateGrace: TimeInterval = 3 * 24 * 60 * 60

    /// How long a cached `premium` status keeps its verdict after it was checked.
    public var staleStatusGrace: TimeInterval

    public init(staleStatusGrace: TimeInterval = AccessPolicy.revenueCatRequestDateGrace) {
        self.staleStatusGrace = staleStatusGrace
    }

    /// The decision at `reading`, with the server time estimated by `clock`.
    public func evaluate(
        freeWindow: FreeWindow?,
        premium: PremiumStatus?,
        clock: ServerClock,
        reading: ClockReading
    ) -> AccessEvaluation {
        evaluate(freeWindow: freeWindow, premium: premium, serverNow: clock.now(at: reading))
    }

    /// The decision at the server time `serverNow`.
    public func evaluate(freeWindow: FreeWindow?, premium: PremiumStatus?, serverNow: Date) -> AccessEvaluation {
        if let premium, isPremiumActive(premium, at: serverNow) {
            return AccessEvaluation(state: .subscribed, freeTimeRemaining: nil, nextChange: premiumEnd(premium))
        }
        guard let freeWindow else {
            return AccessEvaluation(state: .unknown, freeTimeRemaining: nil, nextChange: nil)
        }
        if serverNow < freeWindow.endsAt {
            return AccessEvaluation(
                state: .freeWindow(endsAt: freeWindow.endsAt),
                freeTimeRemaining: freeWindow.endsAt.timeIntervalSince(serverNow),
                nextChange: freeWindow.endsAt
            )
        }
        let reason: LockReason = premium?.hadSubscription == true ? .subscriptionEnded : .freeWindowEnded
        return AccessEvaluation(state: .locked(reason), freeTimeRemaining: nil, nextChange: nil)
    }

    /// True when `status` grants access at the server time `serverNow`.
    public func isPremiumActive(_ status: PremiumStatus, at serverNow: Date) -> Bool {
        guard status.isActive else { return false }
        guard let expiresAt = status.expiresAt else { return true }
        return expiresAt >= referenceDate(for: status, at: serverNow)
    }

    /// RevenueCat compares the expiry with the response's request date while that date is recent, and
    /// with the current time once it is older than the grace period.
    private func referenceDate(for status: PremiumStatus, at serverNow: Date) -> Date {
        guard let checkedAt = status.checkedAt, serverNow.timeIntervalSince(checkedAt) <= staleStatusGrace else {
            return serverNow
        }
        return checkedAt
    }

    /// The server time after which an active `status` stops granting access, if it ever does.
    private func premiumEnd(_ status: PremiumStatus) -> Date? {
        guard let expiresAt = status.expiresAt else { return nil }
        guard let checkedAt = status.checkedAt else { return expiresAt }
        return max(expiresAt, checkedAt.addingTimeInterval(staleStatusGrace))
    }
}

/// The result of `AccessPolicy.evaluate`.
public struct AccessEvaluation: Hashable, Sendable {
    public var state: AccessState
    /// Seconds left in the free window; nil outside it.
    public var freeTimeRemaining: TimeInterval?
    /// The server time at which the state changes by itself (the window ends or a subscription
    /// lapses); nil when nothing is scheduled.
    public var nextChange: Date?

    public init(state: AccessState, freeTimeRemaining: TimeInterval?, nextChange: Date?) {
        self.state = state
        self.freeTimeRemaining = freeTimeRemaining
        self.nextChange = nextChange
    }
}

/// The time left in the free window as the banner shows it: whole hours (rounded down) from one hour
/// up, whole minutes (rounded up) below one hour.
public enum FreeTimeLeft: Hashable, Sendable {
    case hours(Int)
    case minutes(Int)

    private static let hour: TimeInterval = 3_600
    private static let minute: TimeInterval = 60

    /// Nil when no time is left.
    public init?(remaining: TimeInterval) {
        guard remaining > 0, remaining.isFinite else { return nil }
        let minutes = Int((remaining / Self.minute).rounded(.up))
        if remaining >= Self.hour || minutes >= 60 {
            self = .hours(max(1, Int((remaining / Self.hour).rounded(.down))))
        } else {
            self = .minutes(max(1, minutes))
        }
    }

    /// Seconds until the displayed value changes (always positive), for scheduling the next update.
    /// Nil when no time is left.
    public static func timeUntilChange(remaining: TimeInterval) -> TimeInterval? {
        guard let current = FreeTimeLeft(remaining: remaining) else { return nil }
        let boundary: TimeInterval
        switch current {
        case .hours(let hours):
            // "1 hour" turns into "59 minutes" at 59 minutes; more hours count down one by one.
            boundary = hours > 1 ? TimeInterval(hours) * hour : 59 * minute
        case .minutes(let minutes):
            boundary = TimeInterval(minutes - 1) * minute
        }
        // Just past the boundary, so the new value is showing when the update runs.
        return max(remaining - boundary, 0) + 0.001
    }
}
