import PairingFeature
import RemoteCore
import RemoteFeature
import Testing

@testable import Telemote

/// The App Store rating prompt in the app model (#23): the app's one prompter learns what covers
/// the remote, and asks only while nothing does.
@MainActor
@Suite("App model: rating prompt")
struct AppModelReviewTests: AppModelTesting {
    private let demo = TVDevice(tvProtocol: .demo, name: "Demo TV", host: "demo")

    @Test func theRemoteOnScreenIsUncovered() {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        #expect(model.screen == .remote(demo))
        #expect(!environment.reviewPrompter.isRemoteCovered())
    }

    @Test func eachSheetCoversTheRemote() {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        let prompter = environment.reviewPrompter

        model.isSettingsPresented = true
        #expect(prompter.isRemoteCovered())
        model.isSettingsPresented = false
        model.isPaywallPresented = true
        #expect(prompter.isRemoteCovered())
        model.isPaywallPresented = false
        model.troubleshooting = TroubleshootingRequest(
            context: TroubleshootingContext(entryPoint: .remote, tvProtocol: .demo, issue: .unauthorized),
            device: demo
        )
        #expect(prompter.isRemoteCovered())
        model.troubleshooting = nil
        #expect(!prompter.isRemoteCovered())
    }

    @Test func anotherScreenCoversTheRemote() {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        model.handle(.addTV)
        #expect(model.screen == .setup)
        #expect(environment.reviewPrompter.isRemoteCovered())
    }

    @Test func theHardPaywallCoversTheRemote() {
        let environment = makeEnvironment([
            LaunchOptions.Argument.signedIn,
            LaunchOptions.Argument.stubFreeWindowEnded,
        ])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: demo)
        #expect(model.flow.route == .remote(demo))
        #expect(model.screen == .paywall)
        #expect(environment.reviewPrompter.isRemoteCovered())
    }
}
