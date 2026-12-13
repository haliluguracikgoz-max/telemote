import Foundation
import Testing

@testable import Entitlements

/// Store accounts across sign-ins on one phone (decision 4: the store's user id is the backend user id).
/// A fresh installation links the store once and never unlinks it, a sign-out leaves the store on its
/// account instead of an anonymous one, and the next account never gets the previous one's entitlement.
@MainActor
struct AccessServiceAccountTests: AccessServiceTesting {
    let purchases = FakePurchaseProvider()
    let clock = ManualAccessClock()
    let recorder = StatusRecorder()

    /// The store calls that link, pause or unlink a store account, in order. RevenueCat makes an anonymous
    /// customer only when it is configured without a user id (`StorePurchaseProvider` never is) and on
    /// every `logOut`: no `logOut` here means no anonymous customer.
    private var accountCalls: [String] {
        purchases.calls.filter { $0.hasPrefix("logIn") || $0 == "logOut" || $0 == "pause" }
    }

    /// The paywall of `service`, wired as the app wires it.
    private func makePaywall(for service: AccessService) -> PaywallModel {
        let recorder = recorder
        return PaywallModel(
            purchases: purchases,
            onEntitlementChange: { status in
                recorder.statuses.append(status)
                service.apply(status)
            },
            linkPurchases: service.linkPurchases
        )
    }

    // MARK: - Fresh installation

    @Test func freshInstallationSignInLinksOnceAndNeverUnlinks() async {
        let service = makeService()
        service.start()
        defer { service.stop() }
        #expect(await eventually { purchases.subscriberCount == 1 })
        #expect(purchases.calls.isEmpty, "Nothing may reach the store before the first sign-in")

        await service.signIn(userID: "user-1", freeWindow: .standard, serverTime: signInSample)
        await service.refresh()
        try? await service.linkPurchases()

        #expect(accountCalls == ["logIn(user-1)"])
        #expect(purchases.loggedInUserID == "user-1")
    }

    // MARK: - Sign-out and the next account

    @Test func signOutKeepsTheStoreOnItsAccountUntilTheNextSignIn() async {
        let service = await signedInService()
        defer { service.stop() }

        await service.signOut(keepsStoreLinked: true)

        #expect(service.userID == nil)
        #expect(service.premium == nil)
        #expect(service.state == .unknown)
        #expect(purchases.loggedInUserID == "user-1")

        await service.signIn(userID: "user-2", freeWindow: .standard, serverTime: signInSample)

        #expect(accountCalls == ["logIn(user-1)", "pause", "logIn(user-2)"])
        #expect(purchases.loggedInUserID == "user-2")
    }

    @Test func nextAccountNeverGetsThePreviousAccountsEntitlement() async {
        let service = await signedInService()
        defer { service.stop() }
        service.receive(.active)
        #expect(service.state == .subscribed)

        await service.signOut(keepsStoreLinked: true)
        // The next account's link fails (offline): the store stays on user-1, which is subscribed.
        purchases.update { $0.logIn = .failure(.network) }
        await service.signIn(userID: "user-2", freeWindow: .standard, serverTime: signInSample)

        service.receive(.active)
        await service.refresh()

        #expect(service.premium == nil)
        #expect(service.state == .freeWindow(endsAt: TestTime.after(TestTime.day)))
        #expect(!purchases.calls.contains("premiumStatus"))
        await #expect(throws: PurchaseError.network) {
            try await service.linkPurchases()
        }
        await #expect(throws: PurchaseError.network) {
            try await service.showManageSubscriptions()
        }
        #expect(!purchases.calls.contains("showManageSubscriptions"))
    }

    @Test func paywallRestoresOnlyOnceTheStoreIsOnTheAccount() async {
        let service = await signedInService()
        defer { service.stop() }
        await service.signOut(keepsStoreLinked: true)
        purchases.update { $0.logIn = .failure(.network) }
        await service.signIn(userID: "user-2", freeWindow: .standard, serverTime: signInSample)
        let paywall = makePaywall(for: service)

        await paywall.restore()

        #expect(paywall.phase == .failed(.restore(.network)))
        #expect(!purchases.calls.contains("restore"), "A restore on user-1's store account")
        #expect(recorder.statuses.isEmpty)

        purchases.update { $0.logIn = .success(.inactive(checkedAt: TestTime.signIn)) }
        await paywall.restore()

        #expect(accountCalls == ["logIn(user-1)", "pause", "logIn(user-2)", "logIn(user-2)", "logIn(user-2)"])
        #expect(purchases.calls.last == "restore")
        #expect(paywall.phase == .success(.restored))
        #expect(service.state == .subscribed)
    }

    @Test func statusesFollowOnceTheNextAccountIsLinked() async {
        let service = await signedInService()
        defer { service.stop() }
        await service.signOut(keepsStoreLinked: true)
        purchases.update { $0.logIn = .failure(.network) }
        await service.signIn(userID: "user-2", freeWindow: .standard, serverTime: signInSample)

        purchases.update { $0.logIn = .success(.inactive(checkedAt: TestTime.signIn)) }
        await service.refresh()
        service.receive(.active)

        #expect(purchases.loggedInUserID == "user-2")
        #expect(service.state == .subscribed)
    }

    // MARK: - Launch and account deletion

    @Test func launchStoreStatusCountsWhileTheLinkIsOffline() async {
        // At launch the store is configured with the signed-in account, so its statuses are that account's.
        purchases.update { $0.logIn = .failure(.network) }
        let service = makeService(signedInUserID: "user-1")
        service.start()
        defer { service.stop() }
        #expect(await eventually { purchases.calls.contains("logIn(user-1)") })
        await service.refresh()

        service.receive(.active)

        #expect(service.state == .subscribed)
    }

    @Test func accountDeletionUnlinksTheStore() async {
        let service = await signedInService()
        defer { service.stop() }

        await service.signOut()

        #expect(accountCalls == ["logIn(user-1)", "logOut"])
        #expect(purchases.loggedInUserID == nil)

        await service.signIn(userID: "user-2", freeWindow: .standard, serverTime: signInSample)
        #expect(purchases.loggedInUserID == "user-2")
    }
}
