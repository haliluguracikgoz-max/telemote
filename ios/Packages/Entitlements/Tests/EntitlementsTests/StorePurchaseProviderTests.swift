import Foundation
import Testing

@testable import Entitlements

/// Long enough for a task started by the code under test to run: for checks that something does not
/// happen.
private let settleTime = Duration.milliseconds(50)

/// `StorePurchaseProvider` keeps the store SDK to backend user ids, and away from the time when nobody is
/// signed in (decision 4). Build 6 configured RevenueCat without an id on a fresh installation, which
/// made an anonymous customer.
@MainActor
struct StorePurchaseProviderTests {
    let sdk = FakeStoreSDK()
    let appStore = AppStoreSpy()

    private func makeProvider(signedInUserID: String? = nil) -> StorePurchaseProvider {
        StorePurchaseProvider(sdk: sdk, signedInUserID: signedInUserID, appStoreOffer: appStore.offer)
    }

    /// Each call that needs an account fails with `.unavailable`.
    private func expectNoAccountCalls(_ provider: StorePurchaseProvider) async {
        await #expect(throws: PurchaseError.unavailable) { _ = try await provider.premiumStatus() }
        await #expect(throws: PurchaseError.unavailable) { _ = try await provider.restore() }
        await #expect(throws: PurchaseError.unavailable) { _ = try await provider.purchase(.annual) }
        await #expect(throws: PurchaseError.unavailable) { try await provider.showManageSubscriptions() }
    }

    // MARK: - Configuration

    @Test func signedOutLaunchLeavesTheSDKAlone() async throws {
        let provider = makeProvider()
        let updates = provider.premiumStatusUpdates()
        let listening = Task { for await _ in updates {} }
        defer { listening.cancel() }

        let offer = try await provider.currentOffer()
        await expectNoAccountCalls(provider)
        try await provider.logOut()
        await provider.pause()
        try? await Task.sleep(for: settleTime)

        #expect(offer == .annual)
        #expect(appStore.offerReads == 1, "The sign-in screen's price comes from the App Store")
        #expect(sdk.calls.isEmpty)
        #expect(sdk.subscriberCount == 0)
    }

    @Test func firstSignInConfiguresWithTheBackendID() async throws {
        let provider = makeProvider()

        let status = try await provider.logIn(appUserID: "user-1")
        _ = try await provider.currentOffer()

        #expect(status == .inactive(checkedAt: TestTime.signIn))
        #expect(sdk.calls == ["configure(user-1)", "logIn(user-1)", "currentOffer"])
        #expect(sdk.anonymousIDs.isEmpty)
        #expect(sdk.callsBeforeConfigure == 0)
        #expect(appStore.offerReads == 0)
    }

    @Test func launchWithAnAccountConfiguresAtOnce() async throws {
        sdk.setStatus(.active, for: "user-1")
        let provider = makeProvider(signedInUserID: "user-1")
        #expect(sdk.calls == ["configure(user-1)"])

        let status = try await provider.premiumStatus()

        #expect(status == .active)
        #expect(sdk.calls == ["configure(user-1)", "premiumStatus"])
    }

    // MARK: - Sign-out that keeps the link

    @Test func pauseKeepsEverythingAwayFromTheSDK() async throws {
        let provider = makeProvider(signedInUserID: "user-1")
        let updates = provider.premiumStatusUpdates()
        let listening = Task { for await _ in updates {} }
        defer { listening.cancel() }
        #expect(await eventually { sdk.subscriberCount == 1 })

        await provider.pause()
        #expect(await eventually { sdk.subscriberCount == 0 }, "The SDK's status stream ends at sign-out")
        let callsAtSignOut = sdk.calls

        _ = try await provider.currentOffer()
        await expectNoAccountCalls(provider)
        try await provider.logOut()
        sdk.refreshCurrentCustomer()
        try? await Task.sleep(for: settleTime)

        #expect(sdk.calls == callsAtSignOut)
        #expect(appStore.offerReads == 1)
        #expect(sdk.currentUserID == "user-1", "The SDK stays on the account until the next sign-in")
        #expect(sdk.anonymousIDs.isEmpty)
    }

    @Test func nextSignInSwitchesWithoutAnAnonymousID() async throws {
        let provider = makeProvider(signedInUserID: "user-1")
        await provider.pause()

        _ = try await provider.logIn(appUserID: "user-2")
        _ = try await provider.premiumStatus()

        #expect(sdk.calls == ["configure(user-1)", "logIn(user-2)", "premiumStatus"])
        #expect(sdk.currentUserID == "user-2")
        #expect(sdk.anonymousIDs.isEmpty)
    }

    @Test func failedSwitchKeepsThePause() async throws {
        let provider = makeProvider(signedInUserID: "user-1")
        await provider.pause()
        sdk.failLogIns(with: .network)

        await #expect(throws: PurchaseError.network) { _ = try await provider.logIn(appUserID: "user-2") }

        // The SDK is still on user-1: nothing may reach it for user-2.
        await expectNoAccountCalls(provider)
        _ = try await provider.currentOffer()
        #expect(appStore.offerReads == 1)

        sdk.failLogIns(with: nil)
        _ = try await provider.logIn(appUserID: "user-2")
        _ = try await provider.premiumStatus()
        #expect(Array(sdk.calls.suffix(2)) == ["logIn(user-2)", "premiumStatus"])
    }

    @Test func logInThatEndsAfterASignOutStaysPaused() async throws {
        let provider = makeProvider(signedInUserID: "user-1")
        await provider.pause()
        sdk.holdLogIns()
        let switching = Task { try await provider.logIn(appUserID: "user-2") }
        #expect(await eventually { sdk.isHoldingLogIn })

        await provider.pause()
        sdk.releaseLogIns()
        _ = try await switching.value

        await expectNoAccountCalls(provider)
        #expect(sdk.calls == ["configure(user-1)", "logIn(user-2)"])
        #expect(sdk.anonymousIDs.isEmpty)
    }

    // MARK: - Unlinking (account deletion, an ended session)

    @Test func logOutUnlinksOnceAndNeverReadsTheAccountAgain() async throws {
        let provider = makeProvider(signedInUserID: "user-1")

        try await provider.logOut()
        try await provider.logOut()
        await expectNoAccountCalls(provider)
        _ = try await provider.currentOffer()

        #expect(sdk.calls == ["configure(user-1)", "logOut"])
        #expect(sdk.anonymousIDs == ["$RCAnonymousID:1"])
        #expect(appStore.offerReads == 1)
    }

    @Test func accountUnlinkedWhileItsLogInRunsIsUnlinkedWhenItEnds() async throws {
        let provider = makeProvider(signedInUserID: "user-1")
        await provider.pause()
        sdk.holdLogIns()
        let switching = Task { try await provider.logIn(appUserID: "user-2") }
        #expect(await eventually { sdk.isHoldingLogIn })

        // user-2 deletes the account before the switch ends.
        try await provider.logOut()
        #expect(!sdk.calls.contains("logOut"), "The SDK is not on user-2 yet")
        sdk.releaseLogIns()

        await #expect(throws: PurchaseError.unavailable) { _ = try await switching.value }
        #expect(sdk.calls == ["configure(user-1)", "logIn(user-2)", "logOut"])
        #expect(sdk.currentUserID == "$RCAnonymousID:1", "The deleted account is never read again")
        await expectNoAccountCalls(provider)
    }
}

/// The status stream and Apple Ads attribution follow only a signed-in account.
@MainActor
struct StorePurchaseProviderStreamTests {
    let sdk = FakeStoreSDK()
    let recorder = StatusRecorder()

    private func makeProvider(signedInUserID: String? = nil) -> StorePurchaseProvider {
        StorePurchaseProvider(
            sdk: sdk,
            signedInUserID: signedInUserID,
            appStoreOffer: { () async throws(PurchaseError) -> SubscriptionOffer in .annual }
        )
    }

    /// Records every status `provider` streams, until the returned task is cancelled.
    private func listen(to provider: StorePurchaseProvider) -> Task<Void, Never> {
        let updates = provider.premiumStatusUpdates()
        let recorder = recorder
        return Task { @MainActor in
            for await status in updates {
                recorder.statuses.append(status)
            }
        }
    }

    @Test func statusesFollowOnlyTheSignedInAccount() async throws {
        sdk.setStatus(.active, for: "user-1")
        let provider = makeProvider()
        let listening = listen(to: provider)
        defer { listening.cancel() }

        _ = try await provider.logIn(appUserID: "user-1")
        #expect(await eventually { recorder.statuses.last == .active })

        await provider.pause()
        #expect(await eventually { sdk.subscriberCount == 0 })
        let countAtSignOut = recorder.statuses.count
        sdk.refreshCurrentCustomer()
        try? await Task.sleep(for: settleTime)
        #expect(recorder.statuses.count == countAtSignOut, "user-1's statuses after its sign-out")

        _ = try await provider.logIn(appUserID: "user-2")
        #expect(await eventually { recorder.statuses.last == .inactive(checkedAt: TestTime.signIn) })
        #expect(await eventually { sdk.subscriberCount == 1 })
    }

    @Test func streamEndsWithItsListener() async {
        let provider = makeProvider(signedInUserID: "user-1")
        let listening = listen(to: provider)
        #expect(await eventually { sdk.subscriberCount == 1 })

        listening.cancel()

        #expect(await eventually { sdk.subscriberCount == 0 })
    }

    @Test func attributionWaitsForASignedInAccount() async throws {
        let provider = makeProvider()
        let consent = MeasurementConsent(store: InMemoryMeasurementChoiceStore(.granted), storefrontCountry: "USA")

        provider.collectAttribution(following: consent)
        try? await Task.sleep(for: settleTime)
        #expect(sdk.calls.isEmpty, "Consent while nobody is signed in reaches the SDK only at the next sign-in")

        _ = try await provider.logIn(appUserID: "user-1")
        #expect(await eventually { sdk.calls.contains("enableAttribution") })
        await provider.pause()
        _ = try await provider.logIn(appUserID: "user-2")

        #expect(sdk.calls.filter { $0 == "enableAttribution" }.count == 1)
        #expect(sdk.calls.first == "configure(user-1)")
    }
}
