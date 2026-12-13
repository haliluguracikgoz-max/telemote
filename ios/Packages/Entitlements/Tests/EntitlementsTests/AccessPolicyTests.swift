import Foundation
import Testing

@testable import Entitlements

struct AccessPolicyTests {
    let policy = AccessPolicy()

    /// The decision with the standard window (signed in at `TestTime.signIn`) at `serverNow`.
    private func evaluate(_ premium: PremiumStatus?, at serverNow: Date) -> AccessEvaluation {
        policy.evaluate(freeWindow: .standard, premium: premium, serverNow: serverNow)
    }

    // MARK: - Free window boundaries

    @Test func accessAt23h59m59sAfterTheFirstSignIn() {
        let evaluation = policy.evaluate(
            freeWindow: .standard,
            premium: .inactive(checkedAt: TestTime.signIn),
            serverNow: TestTime.after(TestTime.day - 1)
        )
        #expect(evaluation.state == .freeWindow(endsAt: TestTime.after(TestTime.day)))
        #expect(evaluation.freeTimeRemaining == 1)
        #expect(evaluation.nextChange == TestTime.after(TestTime.day))
    }

    @Test func lockedAtExactly24Hours() {
        let evaluation = policy.evaluate(
            freeWindow: .standard,
            premium: .inactive(checkedAt: TestTime.signIn),
            serverNow: TestTime.after(TestTime.day)
        )
        #expect(evaluation.state == .locked(.freeWindowEnded))
        #expect(evaluation.freeTimeRemaining == nil)
        #expect(evaluation.nextChange == nil)
    }

    @Test func fullWindowRightAfterTheFirstSignIn() {
        let evaluation = evaluate(nil, at: TestTime.signIn)
        #expect(evaluation.state == .freeWindow(endsAt: TestTime.after(TestTime.day)))
        #expect(evaluation.freeTimeRemaining == TestTime.day)
    }

    @Test func windowEndingAtItsStartMeansNoWindow() {
        let window = FreeWindow(startsAt: TestTime.signIn, endsAt: TestTime.signIn)
        let evaluation = policy.evaluate(freeWindow: window, premium: nil, serverNow: TestTime.signIn)
        #expect(evaluation.state == .locked(.freeWindowEnded))
    }

    // MARK: - Server clock

    @Test func deviceClockAheadDoesNotEndTheWindowEarly() {
        var clock = ServerClock()
        // The device clock runs 2 hours ahead of the server.
        let syncReading = ClockReading(wallTime: TestTime.after(2 * TestTime.hour), uptime: 500)
        clock.record(ServerTimeSample(serverTime: TestTime.signIn, receivedAt: syncReading.wallTime), at: syncReading)

        // 23 hours later the device shows 25 hours after the sign-in: one hour is still left.
        let later = ClockReading(wallTime: TestTime.after(25 * TestTime.hour), uptime: 500 + 23 * TestTime.hour)
        let evaluation = policy.evaluate(freeWindow: .standard, premium: nil, clock: clock, reading: later)
        #expect(evaluation.state == .freeWindow(endsAt: TestTime.after(TestTime.day)))
        #expect(evaluation.freeTimeRemaining == TestTime.hour)
    }

    @Test func deviceClockBehindTheServerDoesNotExtendTheWindow() {
        var clock = ServerClock()
        // The device clock runs 2 hours behind the server.
        let syncReading = ClockReading(wallTime: TestTime.after(-2 * TestTime.hour), uptime: 500)
        clock.record(ServerTimeSample(serverTime: TestTime.signIn, receivedAt: syncReading.wallTime), at: syncReading)

        // 24 hours later the device shows 22 hours after the sign-in, but the window is over.
        let later = ClockReading(wallTime: TestTime.after(22 * TestTime.hour), uptime: 500 + TestTime.day)
        let evaluation = policy.evaluate(freeWindow: .standard, premium: nil, clock: clock, reading: later)
        #expect(evaluation.state == .locked(.freeWindowEnded))
    }

    @Test func clockSetBackAfterTheSyncDoesNotExtendTheWindow() {
        var clock = ServerClock()
        let syncReading = ClockReading(wallTime: TestTime.signIn, uptime: 500)
        clock.record(ServerTimeSample(serverTime: TestTime.signIn, receivedAt: TestTime.signIn), at: syncReading)

        // 25 hours later the user has set the clock back by two days, without a reboot.
        let later = ClockReading(
            wallTime: TestTime.after(25 * TestTime.hour - 2 * TestTime.day),
            uptime: 500 + 25 * TestTime.hour
        )
        let evaluation = policy.evaluate(freeWindow: .standard, premium: nil, clock: clock, reading: later)
        #expect(evaluation.state == .locked(.freeWindowEnded))
    }

    // MARK: - Premium

    @Test func activeSubscriptionAfterTheWindow() {
        let evaluation = policy.evaluate(
            freeWindow: .standard,
            premium: .active,
            serverNow: TestTime.after(30 * TestTime.day)
        )
        #expect(evaluation.state == .subscribed)
        #expect(evaluation.freeTimeRemaining == nil)
        #expect(evaluation.nextChange == TestTime.after(365 * TestTime.day))
    }

    @Test func subscribingDuringTheWindowWins() {
        let evaluation = evaluate(.active, at: TestTime.after(TestTime.hour))
        #expect(evaluation.state == .subscribed)
    }

    @Test func billingGracePeriodStaysActive() {
        // Apple's billing grace period: renewal failed, RevenueCat keeps the entitlement active and moves
        // the expiry to the end of the grace period.
        let grace = PremiumStatus(
            isActive: true,
            expiresAt: TestTime.after(400 * TestTime.day),
            willRenew: false,
            hasBillingIssue: true,
            checkedAt: TestTime.after(366 * TestTime.day)
        )
        #expect(grace.isInBillingGracePeriod)
        let evaluation = evaluate(grace, at: TestTime.after(367 * TestTime.day))
        #expect(evaluation.state == .subscribed)
    }

    @Test func billingRetryAfterTheGracePeriodLocks() {
        // The grace period ended without a payment: Apple keeps retrying, and RevenueCat reports the
        // entitlement inactive with the billing issue still set.
        let retrying = PremiumStatus(
            isActive: false,
            expiresAt: TestTime.after(381 * TestTime.day),
            willRenew: false,
            hasBillingIssue: true,
            checkedAt: TestTime.after(382 * TestTime.day)
        )
        #expect(!retrying.isInBillingGracePeriod)
        let evaluation = evaluate(retrying, at: TestTime.after(382 * TestTime.day))
        #expect(evaluation.state == .locked(.subscriptionEnded))
    }

    @Test func expiryLocksWithReasonSubscriptionEnded() {
        // RevenueCat reports the cancelled subscription as inactive after its end.
        let expired = PremiumStatus(
            isActive: false,
            expiresAt: TestTime.after(365 * TestTime.day),
            willRenew: false,
            checkedAt: TestTime.after(366 * TestTime.day)
        )
        let evaluation = evaluate(expired, at: TestTime.after(366 * TestTime.day))
        #expect(evaluation.state == .locked(.subscriptionEnded))
    }

    @Test func refundLocksImmediately() {
        // A refund: RevenueCat ends the entitlement at the refund time, before the paid period was over.
        let refunded = PremiumStatus(
            isActive: false,
            expiresAt: TestTime.after(40 * TestTime.day),
            willRenew: true,
            checkedAt: TestTime.after(40 * TestTime.day + 60)
        )
        let evaluation = evaluate(refunded, at: TestTime.after(40 * TestTime.day + 60))
        #expect(evaluation.state == .locked(.subscriptionEnded))
    }

    @Test func revokedEntitlementLocks() {
        // Family Sharing revoked: the entitlement disappears from the customer info.
        let evaluation = policy.evaluate(
            freeWindow: .standard,
            premium: .inactive(checkedAt: TestTime.after(50 * TestTime.day)),
            serverNow: TestTime.after(50 * TestTime.day)
        )
        #expect(evaluation.state == .locked(.freeWindowEnded))
    }

    @Test func cachedStatusCountsForThreeDaysAfterTheCheck() {
        // Checked an hour before the period ended (a renewal is not known yet), then offline.
        let cached = PremiumStatus(
            isActive: true,
            expiresAt: TestTime.after(365 * TestTime.day),
            willRenew: true,
            checkedAt: TestTime.after(365 * TestTime.day - TestTime.hour)
        )
        let threeDaysLater = cached.checkedAt?.addingTimeInterval(3 * TestTime.day) ?? .distantPast
        #expect(policy.isPremiumActive(cached, at: threeDaysLater))
        #expect(!policy.isPremiumActive(cached, at: threeDaysLater.addingTimeInterval(1)))
        let evaluation = evaluate(cached, at: TestTime.after(366 * TestTime.day))
        #expect(evaluation.state == .subscribed)
        #expect(evaluation.nextChange == threeDaysLater)
    }

    @Test func outdatedCachedStatusLocksAfterExpiry() {
        // Checked 10 days ago, expired yesterday: the cached verdict no longer counts.
        let cached = PremiumStatus(
            isActive: true,
            expiresAt: TestTime.after(9 * TestTime.day),
            willRenew: false,
            checkedAt: TestTime.signIn
        )
        let evaluation = evaluate(cached, at: TestTime.after(10 * TestTime.day))
        #expect(evaluation.state == .locked(.subscriptionEnded))
    }

    @Test func entitlementWithoutExpiryStaysActive() {
        let lifetime = PremiumStatus(isActive: true, expiresAt: nil, checkedAt: TestTime.signIn)
        let evaluation = evaluate(lifetime, at: TestTime.after(1_000 * TestTime.day))
        #expect(evaluation.state == .subscribed)
        #expect(evaluation.nextChange == nil)
    }

    // MARK: - Unknown

    @Test func unknownBeforeTheFirstSync() {
        #expect(policy.evaluate(freeWindow: nil, premium: nil, serverNow: TestTime.signIn).state == .unknown)
        let inactive = PremiumStatus.inactive(checkedAt: TestTime.signIn)
        #expect(policy.evaluate(freeWindow: nil, premium: inactive, serverNow: TestTime.signIn).state == .unknown)
        #expect(policy.evaluate(freeWindow: nil, premium: .active, serverNow: TestTime.signIn).state == .subscribed)
    }

    @Test func accessFlags() {
        #expect(AccessState.freeWindow(endsAt: TestTime.signIn).allowsAccess)
        #expect(AccessState.subscribed.allowsAccess)
        #expect(!AccessState.locked(.freeWindowEnded).allowsAccess)
        #expect(!AccessState.unknown.allowsAccess)
    }
}
