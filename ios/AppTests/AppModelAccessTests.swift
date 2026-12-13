import BackendClient
import Entitlements
import Foundation
import RemoteCore
import SettingsFeature
import Testing

@testable import Telemote

/// The access gate in the app model (ADR 0002): the paywall replaces every signed-in screen once the
/// free window is over without a subscription, and a purchase, a return to the foreground or a
/// backend answer moves the gate.
@MainActor
@Suite("App model: access")
struct AppModelAccessTests: AppModelTesting {
    private let demo = TVDevice(tvProtocol: .demo, name: "Demo TV", host: "demo")
    /// A returning user whose free window ended without a subscription.
    private let signedInPastTheFreeWindow = [
        LaunchOptions.Argument.signedIn,
        LaunchOptions.Argument.stubFreeWindowEnded,
    ]

    @Test func anEndedFreeWindowShowsThePaywallInsteadOfTheRemote() {
        let environment = makeEnvironment(signedInPastTheFreeWindow)
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        #expect(model.flow.route == .remote(demo))
        #expect(model.screen == .paywall)
    }

    @Test func thePaywallsPurchaseOpensTheRemote() async throws {
        let environment = makeEnvironment(signedInPastTheFreeWindow)
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        let offer = try await environment.purchases.currentOffer()
        guard case .purchased(let status) = try await environment.purchases.purchase(offer) else {
            Issue.record("The stub store's purchase did not go through")
            return
        }
        // What the paywall does after a purchase (`onEntitlementChange`).
        environment.access.apply(status)
        #expect(environment.access.state == .subscribed)
        #expect(model.screen == .remote(demo))
    }

    @Test func comingBackPicksUpAPurchaseFromElsewhere() async throws {
        let environment = makeEnvironment(signedInPastTheFreeWindow)
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        let offer = try await environment.purchases.currentOffer()
        _ = try await environment.purchases.purchase(offer)
        #expect(model.screen == .paywall)
        await model.didBecomeActive()
        #expect(model.screen == .remote(demo))
    }

    @Test func settingsShowThePlanAndRestorePurchases() async throws {
        let environment = makeEnvironment(signedInPastTheFreeWindow)
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        let settings = model.makeSettingsModel()
        #expect(settings.plan == .locked(.freeWindowEnded))
        settings.subscribe()
        #expect(model.isPaywallPresented)

        // Bought earlier with the same Apple Account, then found by Restore Purchases.
        let offer = try await environment.purchases.currentOffer()
        _ = try await environment.purchases.purchase(offer)
        await settings.restorePurchases()
        #expect(settings.planMessage == .restored)
        #expect(environment.access.state == .subscribed)
        #expect(model.screen == .remote(demo))
    }

    @Test func anAccountPastItsFreeWindowMeetsThePaywallAfterSignIn() async {
        let environment = makeEnvironment([LaunchOptions.Argument.stubFreeWindowEnded])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        await signIn(model)
        await model.sessionDidChange()
        #expect(model.flow.route == .onboarding)
        #expect(model.screen == .paywall)
    }

    @Test func theServersAnswersKeepTheFreeWindowCurrent() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        let user = try #require(environment.backend.storedUser())
        #expect(model.screen == .remote(demo))

        let now = Date()
        let ended = BackendUser(
            id: user.id,
            email: user.email,
            createdAt: user.createdAt,
            firstLoginAt: user.firstLoginAt,
            trialEndsAt: now.addingTimeInterval(-60)
        )
        let (changes, continuation) = AsyncStream.makeStream(of: SessionChange.self)
        continuation.yield(.synced(ended, ServerTimeObservation(serverTime: now, receivedAt: now)))
        continuation.finish()
        await model.followAccountUpdates(changes)
        #expect(model.screen == .paywall)
    }
}
