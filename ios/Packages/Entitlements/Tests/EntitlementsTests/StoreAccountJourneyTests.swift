import Foundation
import Testing

@testable import Entitlements

/// Account journeys on one phone through the access service and the store provider together, with
/// RevenueCat's identity rules (`FakeStoreSDK`): what the RevenueCat dashboard would list afterwards.
@MainActor
struct StoreAccountJourneyTests {
    let sdk = FakeStoreSDK()
    let appStore = AppStoreSpy()
    let clock = ManualAccessClock()

    /// The sign-in response arrived at `TestTime.signIn` with the server's time.
    private let signInSample = ServerTimeSample(serverTime: TestTime.signIn, receivedAt: TestTime.signIn)

    /// One run of the app: the store provider and the access service, wired and started as the app does.
    private struct Run {
        let purchases: StorePurchaseProvider
        let access: AccessService
    }

    private func launch(
        signedInUserID: String? = nil,
        cache: any AccessCacheStoring = InMemoryAccessCache(),
        sdk runSDK: FakeStoreSDK? = nil
    ) -> Run {
        let purchases = StorePurchaseProvider(
            sdk: runSDK ?? sdk,
            signedInUserID: signedInUserID,
            appStoreOffer: appStore.offer
        )
        let access = AccessService(purchases: purchases, cache: cache, clock: clock, signedInUserID: signedInUserID)
        access.start()
        return Run(purchases: purchases, access: access)
    }

    /// The SDK calls that configure, link or unlink an account, in order.
    private func accountCalls(of sdk: FakeStoreSDK) -> [String] {
        sdk.calls.filter { $0.hasPrefix("configure") || $0.hasPrefix("logIn") || $0 == "logOut" }
    }

    /// What the signed-out app does: the sign-in screen's price, and a return to the foreground.
    private func useSignedOut(_ run: Run) async throws {
        _ = try await run.purchases.currentOffer()
        await run.access.refresh()
    }

    @Test func freshInstallationAndSignInMakeNoAnonymousCustomer() async throws {
        let run = launch()
        defer { run.access.stop() }
        try await useSignedOut(run)
        #expect(sdk.calls.isEmpty)

        await run.access.signIn(userID: "user-1", freeWindow: .standard, serverTime: signInSample)
        await run.access.refresh()
        try await run.access.linkPurchases()

        #expect(accountCalls(of: sdk) == ["configure(user-1)", "logIn(user-1)"])
        #expect(sdk.anonymousIDs.isEmpty)
        #expect(sdk.callsBeforeConfigure == 0)
    }

    @Test func nextAccountStaysLockedWhileTheStoreIsStillOnThePreviousOne() async throws {
        sdk.setStatus(.active, for: "user-A")
        let cache = SpyAccessCache()
        let run = launch(cache: cache)
        defer { run.access.stop() }
        await run.access.signIn(userID: "user-A", freeWindow: .ended, serverTime: signInSample)
        #expect(run.access.state == .subscribed)

        await run.access.signOut(keepsStoreLinked: true)
        sdk.holdLogIns()
        let signIn = Task {
            await run.access.signIn(userID: "user-B", freeWindow: .ended, serverTime: signInSample)
        }
        #expect(await eventually { sdk.isHoldingLogIn })
        #expect(await eventually { sdk.subscriberCount == 0 }, "Nothing follows user-A's statuses after its sign-out")

        // The switch is still running: the SDK is on user-A and refreshes it on its own.
        sdk.refreshCurrentCustomer()
        _ = try await run.purchases.currentOffer()
        #expect(run.access.state == .locked(.freeWindowEnded))

        sdk.releaseLogIns()
        await signIn.value

        #expect(run.access.state == .locked(.freeWindowEnded))
        let userBSnapshots = cache.history.filter { $0.userID == "user-B" }
        #expect(!userBSnapshots.isEmpty)
        #expect(userBSnapshots.allSatisfy { $0.premium?.isActive != true }, "user-B had user-A's premium")
        #expect(accountCalls(of: sdk) == ["configure(user-A)", "logIn(user-A)", "logIn(user-B)"])
        #expect(sdk.anonymousIDs.isEmpty)
    }

    @Test func signedOutTimeBetweenAccountsLeavesTheSDKAlone() async throws {
        let run = launch()
        defer { run.access.stop() }
        await run.access.signIn(userID: "user-1", freeWindow: .standard, serverTime: signInSample)

        await run.access.signOut(keepsStoreLinked: true)
        let callsAtSignOut = sdk.calls
        try await useSignedOut(run)
        #expect(sdk.calls == callsAtSignOut)

        await run.access.signIn(userID: "user-2", freeWindow: .standard, serverTime: signInSample)
        await run.access.signOut(keepsStoreLinked: true)
        await run.access.signIn(userID: "user-1", freeWindow: .standard, serverTime: signInSample)

        #expect(accountCalls(of: sdk) == ["configure(user-1)", "logIn(user-1)", "logIn(user-2)", "logIn(user-1)"])
        #expect(sdk.anonymousIDs.isEmpty)
    }

    @Test func accountDeletionNeverReadsTheDeletedAccountAgain() async throws {
        let run = launch()
        await run.access.signIn(userID: "user-1", freeWindow: .standard, serverTime: signInSample)

        await run.access.signOut()
        let callsAtDeletion = sdk.calls
        try await useSignedOut(run)
        run.access.stop()

        #expect(callsAtDeletion.last == "logOut")
        #expect(sdk.calls == callsAtDeletion)
        #expect(sdk.anonymousIDs.count == 1, "RevenueCat's logOut makes one anonymous customer")

        // The next launch is signed out: the SDK stays unconfigured until the next account signs in.
        let nextSDK = FakeStoreSDK()
        let nextRun = launch(sdk: nextSDK)
        defer { nextRun.access.stop() }
        try await useSignedOut(nextRun)
        #expect(nextSDK.calls.isEmpty)

        await nextRun.access.signIn(userID: "user-2", freeWindow: .standard, serverTime: signInSample)
        #expect(accountCalls(of: nextSDK) == ["configure(user-2)", "logIn(user-2)"])
        #expect(nextSDK.anonymousIDs.isEmpty)
    }

    @Test func launchWithAnAccountLinksOnlyThatAccount() async {
        let run = launch(signedInUserID: "user-1")
        defer { run.access.stop() }

        #expect(await eventually { sdk.calls.contains("logIn(user-1)") })
        await run.access.refresh()

        #expect(accountCalls(of: sdk) == ["configure(user-1)", "logIn(user-1)"])
        #expect(sdk.anonymousIDs.isEmpty)
    }
}
