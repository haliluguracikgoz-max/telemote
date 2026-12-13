import Foundation
import Testing

@testable import Entitlements

/// Shared set-up of the access service suites: a fake store and a manual clock per test.
@MainActor
protocol AccessServiceTesting {
    var purchases: FakePurchaseProvider { get }
    var clock: ManualAccessClock { get }
}

extension AccessServiceTesting {
    /// The sign-in response arrived at `TestTime.signIn` with the server's time.
    var signInSample: ServerTimeSample {
        ServerTimeSample(serverTime: TestTime.signIn, receivedAt: TestTime.signIn)
    }

    /// The server clock as the sign-in at `TestTime.signIn` recorded it.
    var syncedClock: ServerClock {
        var serverClock = ServerClock()
        serverClock.record(signInSample, at: ClockReading(wallTime: TestTime.signIn, uptime: 1_000))
        return serverClock
    }

    func makeService(
        cache: any AccessCacheStoring = InMemoryAccessCache(),
        signedInUserID: String? = nil
    ) -> AccessService {
        AccessService(purchases: purchases, cache: cache, clock: clock, signedInUserID: signedInUserID)
    }

    /// A started service with "user-1" signed in at `TestTime.signIn`.
    func signedInService(cache: any AccessCacheStoring = InMemoryAccessCache()) async -> AccessService {
        let service = makeService(cache: cache)
        service.start()
        await service.signIn(userID: "user-1", freeWindow: .standard, serverTime: signInSample)
        return service
    }

    /// Waits until the service's timer sleeps on the clock, then lets `seconds` of real time pass.
    /// (The timer task registers its sleep asynchronously; advancing before that would be lost.)
    func advanceWhenArmed(by seconds: TimeInterval) async {
        #expect(await eventually { clock.sleeperCount == 1 }, "The service's timer is not armed")
        clock.advance(by: seconds)
    }
}

@MainActor
struct AccessServiceTests: AccessServiceTesting {
    let purchases = FakePurchaseProvider()
    let clock = ManualAccessClock()

    // MARK: - Sign-in and the free window

    @Test func signInStartsTheFreeWindowAndLinksPurchases() async {
        let cache = SpyAccessCache()
        let service = makeService(cache: cache)
        service.start()
        defer { service.stop() }
        #expect(service.state == .unknown)

        await service.signIn(userID: "user-1", freeWindow: .standard, serverTime: signInSample)

        #expect(service.state == .freeWindow(endsAt: TestTime.after(TestTime.day)))
        #expect(service.freeTimeRemaining == TestTime.day)
        #expect(service.userID == "user-1")
        #expect(purchases.loggedInUserID == "user-1")
        #expect(service.premium == .inactive(checkedAt: TestTime.signIn))
        #expect(cache.snapshot?.userID == "user-1")
        #expect(cache.snapshot?.freeWindow == .standard)
    }

    @Test func reevaluatesByItselfWhenTheWindowEnds() async {
        let service = await signedInService()
        defer { service.stop() }

        await advanceWhenArmed(by: TestTime.day - 30)
        #expect(await eventually { service.freeTimeRemaining == 30 })
        #expect(service.state == .freeWindow(endsAt: TestTime.after(TestTime.day)))

        await advanceWhenArmed(by: 30)
        #expect(await eventually { service.state == .locked(.freeWindowEnded) })
        #expect(service.freeTimeRemaining == nil)
    }

    @Test func countdownUpdatesWhenTheDisplayedValueChanges() async {
        let service = await signedInService()
        defer { service.stop() }

        await advanceWhenArmed(by: 1)
        #expect(await eventually { service.freeTimeRemaining == TestTime.day - 1 })
        await advanceWhenArmed(by: TestTime.hour)
        #expect(await eventually { service.freeTimeRemaining == TestTime.day - 1 - TestTime.hour })
    }

    @Test func settingTheDeviceClockBackDoesNotExtendTheWindow() async {
        let service = await signedInService()
        defer { service.stop() }
        await advanceWhenArmed(by: 23 * TestTime.hour)
        #expect(await eventually { service.freeTimeRemaining == TestTime.hour })

        clock.setWallTime(TestTime.after(-TestTime.day))
        await service.refresh()
        #expect(service.freeTimeRemaining == TestTime.hour)

        await advanceWhenArmed(by: TestTime.hour)
        #expect(await eventually { service.state == .locked(.freeWindowEnded) })
    }

    @Test func reviewAccountGetsTheNewWindowOfEachSignIn() async {
        let service = await signedInService()
        defer { service.stop() }
        await advanceWhenArmed(by: 2 * TestTime.day)
        #expect(await eventually { service.state == .locked(.freeWindowEnded) })

        let now = TestTime.after(2 * TestTime.day)
        let renewed = FreeWindow(startsAt: TestTime.signIn, endsAt: now.addingTimeInterval(TestTime.day))
        let sample = ServerTimeSample(serverTime: now, receivedAt: now)
        await service.signIn(userID: "user-1", freeWindow: renewed, serverTime: sample)
        #expect(service.state == .freeWindow(endsAt: renewed.endsAt))
    }

    /// ADR 0003: an account re-created after a deletion inherits the old window's end, so its first
    /// sign-in can come after the window ended. The device clock here runs two days behind the server:
    /// by the device's clock the window would still be open, by the server's it is over.
    @Test func recreatedAccountIsLockedAtFirstSignIn() async {
        let deviceTime = TestTime.after(-2 * TestTime.day)
        clock.setWallTime(deviceTime)
        let service = makeService()
        service.start()
        defer { service.stop() }

        // The new account signs in for the first time now; the deleted account's window ended an hour ago.
        let inherited = FreeWindow(startsAt: TestTime.signIn, endsAt: TestTime.after(-TestTime.hour))
        let byDeviceClock = AccessPolicy().evaluate(freeWindow: inherited, premium: nil, serverNow: deviceTime)
        #expect(byDeviceClock.state == .freeWindow(endsAt: inherited.endsAt))

        let sample = ServerTimeSample(serverTime: TestTime.signIn, receivedAt: deviceTime)
        await service.signIn(userID: "user-2", freeWindow: inherited, serverTime: sample)

        #expect(service.serverNow() == TestTime.signIn)
        #expect(service.state == .locked(.freeWindowEnded))
        #expect(service.freeTimeRemaining == nil, "No banner: there is no free time left")
        #expect(purchases.loggedInUserID == "user-2")
    }

    @Test func valuesOfAnotherAccountAreIgnored() async {
        let service = await signedInService()
        defer { service.stop() }
        let other = FreeWindow(endsAt: TestTime.after(10 * TestTime.day))
        service.updateAccount(userID: "user-2", freeWindow: other, serverTime: nil)
        #expect(service.freeWindow == .standard)

        let moved = FreeWindow(startsAt: TestTime.signIn, endsAt: TestTime.after(2 * TestTime.day))
        service.updateAccount(userID: "user-1", freeWindow: moved, serverTime: nil)
        #expect(service.state == .freeWindow(endsAt: moved.endsAt))
    }

    // MARK: - Cache and offline launches

    @Test func launchesFromTheCacheWithoutWaiting() {
        let snapshot = AccessSnapshot(
            userID: "user-1",
            freeWindow: .standard,
            premium: .inactive(checkedAt: TestTime.signIn),
            serverClock: syncedClock
        )
        purchases.update {
            $0.logIn = .failure(.network)
            $0.status = .failure(.network)
        }
        clock.advance(by: 2 * TestTime.hour)

        let service = makeService(cache: InMemoryAccessCache(snapshot), signedInUserID: "user-1")

        #expect(service.state == .freeWindow(endsAt: TestTime.after(TestTime.day)))
        #expect(service.freeTimeRemaining == 22 * TestTime.hour)
    }

    @Test func cachedSubscriptionWorksOffline() async {
        let snapshot = AccessSnapshot(
            userID: "user-1",
            freeWindow: .standard,
            premium: .active,
            serverClock: syncedClock
        )
        purchases.update {
            $0.logIn = .failure(.network)
            $0.status = .failure(.network)
        }
        clock.advance(by: 30 * TestTime.day)

        let service = makeService(cache: InMemoryAccessCache(snapshot), signedInUserID: "user-1")
        service.start()
        defer { service.stop() }
        await service.refresh()

        #expect(service.state == .subscribed)
        #expect(service.premium == .active)
    }

    @Test func cachedWindowStillEndsOnTimeAfterARelaunch() {
        let snapshot = AccessSnapshot(userID: "user-1", freeWindow: .standard, premium: nil, serverClock: syncedClock)
        // Relaunched 25 hours later with the device clock set back by two days (same boot).
        clock.advance(by: 25 * TestTime.hour)
        clock.setWallTime(TestTime.after(25 * TestTime.hour - 2 * TestTime.day))

        let service = makeService(cache: InMemoryAccessCache(snapshot), signedInUserID: "user-1")

        #expect(service.state == .locked(.freeWindowEnded))
    }

    @Test func cacheOfAnotherAccountIsIgnored() {
        let snapshot = AccessSnapshot(userID: "user-1", freeWindow: .standard, premium: .active)
        let service = makeService(cache: InMemoryAccessCache(snapshot), signedInUserID: "user-2")
        #expect(service.state == .unknown)
        #expect(service.premium == nil)
    }

    @Test func unreadableCacheStartsUnknown() {
        let service = makeService(cache: SpyAccessCache(failsToLoad: true), signedInUserID: "user-1")
        #expect(service.state == .unknown)
    }

    @Test func signedOutAtLaunchIsUnknown() {
        let service = makeService(cache: InMemoryAccessCache(AccessSnapshot(userID: "user-1", premium: .active)))
        #expect(service.state == .unknown)
        #expect(service.userID == nil)
    }
}

@MainActor
struct AccessServicePremiumTests: AccessServiceTesting {
    let purchases = FakePurchaseProvider()
    let clock = ManualAccessClock()

    // MARK: - Premium status

    @Test func premiumUpdatesFollowPurchasesAndRefunds() async {
        let service = await signedInService()
        defer { service.stop() }
        #expect(await eventually { purchases.subscriberCount == 1 })

        purchases.emit(.active)
        #expect(await eventually { service.state == .subscribed })

        clock.advance(by: 2 * TestTime.day)
        let refunded = PremiumStatus(
            isActive: false,
            expiresAt: TestTime.after(2 * TestTime.day),
            willRenew: false,
            checkedAt: TestTime.after(2 * TestTime.day)
        )
        purchases.emit(refunded)
        #expect(await eventually { service.state == .locked(.subscriptionEnded) })
    }

    @Test func billingGracePeriodKeepsAccess() async {
        let service = await signedInService()
        defer { service.stop() }
        #expect(await eventually { purchases.subscriberCount == 1 })
        await advanceWhenArmed(by: 2 * TestTime.day)
        #expect(await eventually { service.state == .locked(.freeWindowEnded) })

        let grace = PremiumStatus(
            isActive: true,
            expiresAt: TestTime.after(10 * TestTime.day),
            willRenew: false,
            hasBillingIssue: true,
            checkedAt: TestTime.after(2 * TestTime.day)
        )
        purchases.emit(grace)
        #expect(await eventually { service.state == .subscribed })
        #expect(service.premium?.isInBillingGracePeriod == true)
    }

    @Test func recoveredRenewalUnlocksAgain() async {
        let service = await signedInService()
        defer { service.stop() }
        #expect(await eventually { purchases.subscriberCount == 1 })
        await advanceWhenArmed(by: 2 * TestTime.day)
        #expect(await eventually { service.state == .locked(.freeWindowEnded) })

        // Billing retry after the grace period: inactive, with the billing issue still set.
        let retrying = PremiumStatus(
            isActive: false,
            expiresAt: TestTime.after(TestTime.day + TestTime.hour),
            willRenew: false,
            hasBillingIssue: true,
            checkedAt: TestTime.after(2 * TestTime.day)
        )
        purchases.emit(retrying)
        #expect(await eventually { service.state == .locked(.subscriptionEnded) })

        // Apple collected the payment: RevenueCat reports the renewed period.
        clock.advance(by: TestTime.hour)
        let recovered = PremiumStatus(
            isActive: true,
            expiresAt: TestTime.after(367 * TestTime.day),
            willRenew: true,
            checkedAt: TestTime.after(2 * TestTime.day + TestTime.hour)
        )
        purchases.emit(recovered)
        #expect(await eventually { service.state == .subscribed })
        #expect(service.premium?.hasBillingIssue == false)
    }

    @Test func subscriptionLapsesWhenTheCachedStatusRunsOut() async {
        let service = await signedInService()
        defer { service.stop() }
        await advanceWhenArmed(by: 2 * TestTime.day)
        #expect(await eventually { service.state == .locked(.freeWindowEnded) })
        // Checked now, ends in 3 days, no renewal known; no newer status arrives (offline).
        let expiring = PremiumStatus(
            isActive: true,
            expiresAt: TestTime.after(5 * TestTime.day),
            willRenew: false,
            checkedAt: TestTime.after(2 * TestTime.day)
        )
        service.apply(expiring)
        #expect(service.state == .subscribed)

        // At the end of the 3 days the cached verdict still counts; one second later it does not.
        await advanceWhenArmed(by: 3 * TestTime.day)
        #expect(await eventually { clock.sleeperCount == 1 && service.state == .subscribed })
        await advanceWhenArmed(by: 1)
        #expect(await eventually { service.state == .locked(.subscriptionEnded) })
    }

    @Test func olderStatusDoesNotReplaceANewerOne() async {
        let service = await signedInService()
        defer { service.stop() }
        service.apply(.active)
        service.apply(.inactive(checkedAt: TestTime.after(-TestTime.hour)))
        #expect(service.state == .subscribed)
        #expect(service.premium == .active)
    }

    @Test func failedLinkIsRetriedOnRefresh() async {
        purchases.update { $0.logIn = .failure(.network) }
        let service = await signedInService()
        defer { service.stop() }
        #expect(purchases.loggedInUserID == nil)
        #expect(service.state == .freeWindow(endsAt: TestTime.after(TestTime.day)))

        purchases.update { $0.logIn = .success(.active) }
        await service.refresh()

        #expect(purchases.loggedInUserID == "user-1")
        #expect(service.state == .subscribed)
    }

    @Test func refreshReadsTheLatestStatus() async {
        let service = await signedInService()
        defer { service.stop() }
        purchases.update { $0.status = .success(.active) }
        await service.refresh()
        #expect(service.state == .subscribed)
        #expect(purchases.calls.contains("premiumStatus"))
    }

    // MARK: - Sign-out

    @Test func signOutForgetsTheAccountAndUnlinksPurchases() async {
        let cache = SpyAccessCache()
        let service = await signedInService(cache: cache)
        defer { service.stop() }
        #expect(cache.snapshot != nil)

        await service.signOut()

        #expect(service.state == .unknown)
        #expect(service.userID == nil)
        #expect(service.premium == nil)
        #expect(service.freeWindow == nil)
        #expect(cache.snapshot == nil)
        #expect(purchases.calls.contains("logOut"))
        #expect(purchases.loggedInUserID == nil)
    }

    @Test func statusesAfterSignOutAreIgnored() async {
        let service = await signedInService()
        defer { service.stop() }
        await service.signOut()
        service.apply(.active)
        #expect(service.premium == nil)
        #expect(service.state == .unknown)
    }

    @Test func manageSubscriptionsGoesToTheStore() async throws {
        let service = await signedInService()
        defer { service.stop() }
        try await service.showManageSubscriptions()
        #expect(purchases.calls.contains("showManageSubscriptions"))
    }
}
