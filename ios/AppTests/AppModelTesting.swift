import AuthFeature
import Entitlements
import Foundation
import RemoteCore
import Testing

@testable import Telemote

/// Waits until `condition` holds, checking every few milliseconds; records an issue on timeout.
@MainActor
func waitUntil(timeout: Duration = .seconds(5), _ condition: @MainActor () -> Bool) async {
    let clock = ContinuousClock()
    let deadline = clock.now.advanced(by: timeout)
    while !condition() {
        guard clock.now < deadline else {
            Issue.record("The condition did not hold within \(timeout)")
            return
        }
        try? await Task.sleep(for: .milliseconds(10))
    }
}

/// What the app model suites share: the UI-test composition root (the in-process stub backend and
/// store, with the session and the first-run progress in memory) on a data directory of its own,
/// optionally with a store of the test's own, and a sign-in made the way the sign-in screen makes it.
@MainActor
protocol AppModelTesting {}

@MainActor
extension AppModelTesting {
    func makeEnvironment(
        _ arguments: [String] = [],
        configuration: AppConfiguration = .main,
        store: (any PurchaseProviding)? = nil,
        identities: any DeviceIdentityIndex = InMemoryDeviceIdentityIndex()
    ) -> AppEnvironment {
        let directory = URL.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        let storage = StorageLocation(directory: directory, isShared: false)
        try? storage.prepare()
        var launchArguments = ["Telemote", LaunchOptions.Argument.uiTesting, LaunchOptions.Argument.stubBackend]
        launchArguments += arguments
        return AppEnvironment.uiTesting(
            configuration: configuration,
            options: LaunchOptions(arguments: launchArguments),
            storage: storage,
            store: store,
            identities: identities
        )
    }

    func remove(_ environment: AppEnvironment) {
        try? FileManager.default.removeItem(at: environment.storage.directory)
    }

    /// Signs in through auth's sign-in model, as the sign-in screen does, against the stub. Each
    /// address is an account of its own.
    func signIn(_ model: AppModel, email: String = AppEnvironment.stubEmail) async {
        let signIn = SignInModel(session: model.session, locale: "en")
        signIn.email = email
        await signIn.submitEmail()
        signIn.code = StubBackend.code
        await signIn.submitCode()
    }
}
