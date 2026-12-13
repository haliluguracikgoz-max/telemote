import Entitlements
import Foundation
import RemoteCore
import SettingsFeature
import Testing

@testable import Telemote

/// Usage sharing in the app model (ADR 0004, #25): one consent behind the Settings switch, events
/// from the app's own screens, and the stub backend taking them as the real one does.
@MainActor
@Suite("App model: usage analytics")
struct AppModelAnalyticsTests: AppModelTesting {
    private let demo = TVDevice(tvProtocol: .demo, name: "Demo TV", host: "demo")
    private let sharing = LaunchOptions.Argument.sharingUsage

    @Test func theSettingsSwitchIsOffUntilTheUserAgrees() {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let settings = AppModel(environment: environment, lastDevice: demo).makeSettingsModel()
        #expect(settings.showsUsageSharing)
        #expect(!settings.isUsageSharingOn)

        settings.isUsageSharingOn = true
        #expect(environment.analytics.consent.isSharing)
        settings.isUsageSharingOn = false
        #expect(environment.analytics.consent.answer == .declined)
    }

    @Test func nothingIsRecordedBeforeTheAnswer() {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        model.openPaywall(from: .banner)
        model.updateScreenAppeared()
        #expect(model.isPaywallPresented)
        #expect(environment.analytics.queuedEvents.isEmpty)
    }

    @Test func thePaywallsRecordWhyTheyShowed() {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn, sharing])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        model.openPaywall(from: .banner)
        model.lockedPaywallAppeared()
        let reasons = environment.analytics.queuedEvents.map { $0.properties["reason"] }
        #expect(reasons == [.string("banner"), .string("free_window_ended")])
    }

    @Test func eventsReachTheStubBackend() async {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn, sharing])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        model.openPaywall(from: .settings)
        model.updateScreenAppeared()
        #expect(environment.analytics.queuedEvents.map(\.name) == ["paywall_shown", "update_required_shown"])

        await environment.analytics.send()
        #expect(environment.analytics.queuedEvents.isEmpty)
    }

    @Test func aPurchaseInThePaywallIsRecorded() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn, sharing])
        defer { remove(environment) }
        let purchases = AppModel(environment: environment, lastDevice: demo).paywallPurchases
        let offer = try await purchases.currentOffer()
        let outcome = try await purchases.purchase(offer)
        guard case .purchased = outcome else {
            Issue.record("The stub store did not complete the purchase: \(outcome)")
            return
        }
        #expect(environment.analytics.queuedEvents.map(\.name) == ["purchase_completed"])
    }

    @Test func signingOutDeletesTheAccountsWaitingEvents() async {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn, sharing])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        model.updateScreenAppeared()
        #expect(environment.analytics.queuedEvents.count == 1)

        await model.session.signOut()
        await model.sessionDidChange()
        #expect(environment.analytics.queuedEvents.isEmpty)
        // The answer belongs to the phone, not the account.
        #expect(environment.analytics.consent.isSharing)
    }

    @Test func deletingTheAccountDeletesTheWaitingEvents() async {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn, sharing])
        defer { remove(environment) }
        environment.analytics.record(.demoStarted)
        await environment.wipeLocalData()
        #expect(environment.analytics.queuedEvents.isEmpty)
    }
}
