import Entitlements
import Foundation
import OnboardingFeature
import RemoteCore
import SettingsFeature
import Testing

@testable import Telemote

/// Usage sharing in the app model (ADR 0004, #25): one consent behind onboarding's step and the
/// Settings switch, events from the app's own screens, and the stub backend taking them as the real
/// one does. The UI-test user already declined unless a test asks (`--ask-usage-sharing`).
@MainActor
@Suite("App model: usage analytics")
struct AppModelAnalyticsTests: AppModelTesting {
    private let demo = TVDevice(tvProtocol: .demo, name: "Demo TV", host: "demo")
    private let sharing = LaunchOptions.Argument.sharingUsage
    private let unanswered = LaunchOptions.Argument.askUsageSharing

    @Test func onboardingAsksOnceAfterSignIn() throws {
        let environment = makeEnvironment([LaunchOptions.Argument.resumeFirstRun, unanswered])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        let onboarding = try #require(model.onboarding)
        #expect(onboarding.step == .analyticsConsent)

        onboarding.answerAnalyticsConsent(isAllowed: true)
        #expect(onboarding.step == .localNetwork)
        #expect(environment.analytics.consent.isSharing)
        #expect(model.settings.isUsageSharingOn)
        #expect(!model.analyticsConsentPrompt.isNeeded())
    }

    @Test func aDeclineInOnboardingShowsOffInSettings() throws {
        let environment = makeEnvironment([LaunchOptions.Argument.resumeFirstRun, unanswered])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        let onboarding = try #require(model.onboarding)

        onboarding.answerAnalyticsConsent(isAllowed: false)
        #expect(onboarding.step == .localNetwork)
        #expect(environment.analytics.consent.answer == .declined)
        #expect(!model.settings.isUsageSharingOn)
    }

    @Test(arguments: [LaunchOptions.Argument.sharingUsage, nil])
    func anEarlierAnswerIsNotAskedAgain(_ answer: String?) throws {
        let environment = makeEnvironment([LaunchOptions.Argument.resumeFirstRun] + [answer].compactMap { $0 })
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        let onboarding = try #require(model.onboarding)
        #expect(onboarding.step == .localNetwork)
    }

    @Test func theSettingsSwitchIsOffUntilTheUserAgrees() {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn, unanswered])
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
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn, unanswered])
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
