import Entitlements
import Foundation
import OnboardingFeature
import RemoteCore
import SettingsFeature
import Testing

@testable import Telemote

/// Apple Ads measurement (#23) in the app model: one shared consent behind onboarding's consent
/// step, the Settings switch and the store. The stub storefront is the United States, where nothing
/// is asked, unless a test names a consent region.
@MainActor
@Suite("App model: Apple Ads measurement")
struct AppModelMeasurementTests: AppModelTesting {
    private let demo = TVDevice(tvProtocol: .demo, name: "Demo TV", host: "demo")
    /// The stub storefront in France, a consent region.
    private let france = LaunchOptions.Argument.stubStorefrontPrefix + "FRA"

    @Test func aConsentRegionAsksOnceAfterSignIn() throws {
        let environment = makeEnvironment([LaunchOptions.Argument.resumeFirstRun, france])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        let onboarding = try #require(model.onboarding)
        #expect(onboarding.step == .measurementConsent)

        onboarding.answerMeasurementConsent(isAllowed: true)
        #expect(onboarding.step == .localNetwork)
        #expect(environment.measurement.choice == .granted)
        #expect(environment.measurement.mayCollect)
        #expect(!environment.measurement.needsPrompt)
        #expect(model.settings.isMeasurementOn)
    }

    @Test func aDeclineInTheFirstRunShowsOffInSettings() throws {
        let environment = makeEnvironment([LaunchOptions.Argument.resumeFirstRun, france])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        let onboarding = try #require(model.onboarding)

        onboarding.answerMeasurementConsent(isAllowed: false)
        #expect(onboarding.step == .localNetwork)
        #expect(environment.measurement.choice == .declined)
        #expect(!model.settings.isMeasurementOn)
    }

    @Test func elsewhereTheFirstRunDoesNotAsk() throws {
        let environment = makeEnvironment([LaunchOptions.Argument.resumeFirstRun])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        let onboarding = try #require(model.onboarding)
        #expect(onboarding.step == .localNetwork)
        #expect(environment.measurement.choice == .notAsked)
        #expect(model.settings.isMeasurementOn)
    }

    @Test func theSettingsSwitchWritesTheSharedConsent() {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn, france])
        defer { remove(environment) }
        let settings = AppModel(environment: environment, lastDevice: demo).makeSettingsModel()
        #expect(settings.showsMeasurement)
        #expect(!settings.isMeasurementOn)

        settings.isMeasurementOn = true
        #expect(environment.measurement.choice == .granted)
        #expect(environment.measurement.mayCollect)
        settings.isMeasurementOn = false
        #expect(environment.measurement.choice == .declined)
        #expect(!environment.measurement.mayCollect)
    }

    @Test func deletingTheAccountKeepsTheChoice() async {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        environment.measurement.setAllowed(false)

        await environment.wipeLocalData()
        #expect(environment.measurement.choice == .declined)
        #expect(!environment.measurement.mayCollect)
    }
}
