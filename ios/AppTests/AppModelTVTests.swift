import Foundation
import OnboardingFeature
import PairingFeature
import RemoteCore
import Testing

@testable import Telemote

/// The TV side of the app model on the UI-test composition root: the Demo TV, pairing through the
/// session manager, switching TVs, pairing again and the troubleshooting hand-offs. The TVs are
/// Demo TVs with ids and addresses of their own, so each test drives virtual TVs of its own.
@MainActor
@Suite("App model: TVs")
struct AppModelTVTests: AppModelTesting {
    // MARK: - Demo TV

    @Test func theDemoTVOpensItsRemoteAndBecomesTheLastTV() async {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        #expect(model.screen == .setup)

        await model.openDemo()
        let demo = AppEnvironment.demoDevice()
        #expect(model.screen == .remote(demo))
        #expect(model.remote?.device.id == demo.id)
        #expect(environment.devices.saved.lastUsed?.id == demo.id)
        #expect(environment.launchDevice == demo)
    }

    // MARK: - Pairing

    @Test func pairingSavesTheTVAndHandsItsConnectionToTheSession() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        let tv = virtualTV("Den")
        model.handle(.deviceChosen(tv))
        #expect(model.screen == .pairing(tv))
        let pairing = try #require(model.pairing)

        pairing.model.start()
        await waitUntil { pairing.model.phase == .paired }
        await model.pairingSucceeded()

        #expect(isRemote(model.screen, of: tv))
        #expect(model.remote?.device.id == tv.id)
        #expect(model.pairing == nil)
        #expect(environment.devices.saved.lastUsed?.id == tv.id)
        #expect(environment.sessions.state.device?.id == tv.id)
        await waitUntil { environment.sessions.state.isConnected }
    }

    @Test func theAttemptKeepsTheControllerItPairedWith() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let tv = virtualTV("Hall")
        let attempt = PairingAttempt(device: tv, sessions: environment.sessions, credentials: environment.credentials)
        let before = await attempt.controller()
        #expect(before == nil)

        attempt.model.start()
        await waitUntil { attempt.model.phase == .paired }
        let paired = try #require(await attempt.controller())
        let again = try #require(await attempt.controller())
        #expect(paired.device.id == tv.id)
        #expect(paired === again)
    }

    @Test func pairingTheTVAgainKeepsItsSecretsAndCanBeCancelled() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let tv = virtualTV("Bedroom")
        let paired = DeviceCredentials(token: "fixture-token")
        try await environment.credentials.setCredentials(paired, for: tv.id)
        let model = AppModel(environment: environment, lastDevice: tv)
        #expect(model.screen == .remote(tv))

        // A paired TV stays paired: only a pairing that succeeds replaces its secrets.
        await model.pairAgain(tv)
        #expect(model.screen == .pairing(tv))
        #expect(try await environment.credentials.credentials(for: tv.id) == paired)

        model.handle(.pairingCancelled)
        #expect(model.screen == .remote(tv))
        #expect(try await environment.credentials.credentials(for: tv.id) == paired)
    }

    @Test func aConfirmedCertificateChangeForgetsOnlyThePin() async throws {
        let store = InMemoryCredentialStore()
        let tv = virtualTV("Study")
        let pin = Data(repeating: 7, count: 32)
        let kept = DeviceCredentials(token: "fixture-token", extras: ["fixture": "value"])
        var paired = kept
        paired.pinnedCertificateSHA256 = pin
        try await store.setCredentials(paired, for: tv.id)

        try await store.forgetCertificatePin(of: tv.id)
        #expect(try await store.credentials(for: tv.id) == kept)

        // With nothing but the pin stored, nothing is left to keep.
        try await store.setCredentials(DeviceCredentials(pinnedCertificateSHA256: pin), for: tv.id)
        try await store.forgetCertificatePin(of: tv.id)
        #expect(try await store.credentials(for: tv.id) == nil)
    }

    // MARK: - TV menu

    @Test func theTVMenuSwitchesTVsAndRemembersTheLastOne() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let first = virtualTV("Living room")
        let second = virtualTV("Kitchen")
        try await environment.devices.save(first)
        try await environment.devices.save(second)
        let model = AppModel(environment: environment, lastDevice: first)
        let firstRemote = try #require(model.remote)

        model.selectTV(second)
        #expect(model.screen == .remote(second))
        #expect(model.remote?.device.id == second.id)
        #expect(model.remote !== firstRemote)
        await waitUntil { environment.devices.saved.lastUsedID == second.id }

        // Picking the TV on screen changes nothing.
        let secondRemote = model.remote
        model.selectTV(second)
        #expect(model.remote === secondRemote)
    }

    @Test func theTVMenuListsTheSavedTVs() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        #expect(model.savedTVs.isEmpty)
        let following = Task { await model.followSavedTVs() }
        defer { following.cancel() }

        let tv = virtualTV("Office")
        try await environment.devices.save(tv)
        await waitUntil { model.savedTVs.map(\.id) == [tv.id] }
    }

    // MARK: - Troubleshooting

    @Test func helpFromDiscoveryNeverOffersPairAgain() throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)

        model.requestHelp(DiscoveryHelpRequest(reason: .addressNotAnswering, tvProtocol: .rokuECP))
        let request = try #require(model.troubleshooting)
        let expected = TroubleshootingContext(entryPoint: .discovery, tvProtocol: .rokuECP, issue: .unreachable)
        #expect(request.context == expected)
        #expect(request.device == nil)
        let offersPairAgain = model.pairAgainHandOff(for: request) != nil
        #expect(!offersPairAgain)
    }

    @Test func helpForATVThatDoesNotRespondIsAboutThatTV() throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        let tv = TVDevice(tvProtocol: .samsungTizen, name: "Den", host: "den.demo.invalid")

        model.requestHelp(DiscoveryHelpRequest(reason: .tvNotResponding, tvProtocol: tv.tvProtocol, device: tv))
        let request = try #require(model.troubleshooting)
        let expected = TroubleshootingContext(entryPoint: .discovery, tvProtocol: .samsungTizen, issue: .unreachable)
        #expect(request.context == expected)
        #expect(request.device == tv)
        // The TV is known now, but the list pairs the TVs picked from it: still no "Pair again".
        let offersPairAgain = model.pairAgainHandOff(for: request) != nil
        #expect(!offersPairAgain)
    }

    @Test func pairAgainFromTroubleshootingWaitsForTheSheetToClose() async throws {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let tv = virtualTV("Study")
        let model = AppModel(environment: environment, lastDevice: tv)
        let request = TroubleshootingRequest(
            context: TroubleshootingContext(entryPoint: .remote, tvProtocol: .demo, issue: .unauthorized),
            device: tv
        )
        let pairAgain = try #require(model.pairAgainHandOff(for: request))

        pairAgain()
        #expect(model.screen == .remote(tv))
        model.troubleshootingDismissed()
        await waitUntil { model.screen == .pairing(tv) }
        #expect(model.troubleshootingHandOff == nil)
    }

    @Test func enterIPAddressFromTheRemoteOpensManualEntryToAddATV() {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: virtualTV("Garage"))

        model.troubleshootingHandOff = .enterIPAddress
        model.troubleshootingDismissed()
        #expect(model.screen == .setup)
        #expect(model.setupList?.isManualEntryPresented == true)
    }

    @Test func closingTroubleshootingWithDoneChangesNothing() {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let tv = virtualTV("Attic")
        let model = AppModel(environment: environment, lastDevice: tv)

        model.troubleshootingDismissed()
        #expect(model.screen == .remote(tv))
    }

    // MARK: - A TV paired before a reinstall (#29)

    @Test func aTVPairedBeforeAReinstallIsPairedUnderItsOldID() async throws {
        let before = tvWithHardwareID()
        let identities = InMemoryDeviceIdentityIndex()
        let identity = try #require(DeviceIdentity(before, updated: .now))
        try await identities.save(identity)
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn], identities: identities)
        defer { remove(environment) }
        try await environment.credentials.setCredentials(DeviceCredentials(token: "test-token"), for: before.id)
        let model = AppModel(environment: environment, lastDevice: nil)

        // After the reinstall, discovery finds the same TV under a new id.
        let found = tvWithHardwareID()
        model.chooseTV(found)
        await waitUntil { model.pairing != nil }
        var expected = found
        expected.id = before.id
        #expect(model.screen == .pairing(expected))
    }

    @Test func aNewTVIsPairedUnderTheIDDiscoveryGaveIt() async {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn])
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        let found = tvWithHardwareID()
        model.chooseTV(found)
        await waitUntil { model.pairing != nil }
        #expect(model.screen == .pairing(found))
    }

    @Test func aKeychainThatCannotBeReadPairsTheTVAsNew() async {
        let environment = makeEnvironment([LaunchOptions.Argument.signedIn], identities: LockedIdentityIndex())
        defer { remove(environment) }
        let model = AppModel(environment: environment, lastDevice: nil)
        let found = tvWithHardwareID()
        #expect(await model.rememberedTV(found) == found)
    }

    // MARK: - Helpers

    /// A Demo TV with an id of its own (`DemoTVStation` keeps one virtual TV per id) and an
    /// address of its own (saved TVs with the same protocol and address are the same TV).
    private func virtualTV(_ name: String) -> TVDevice {
        let id = DeviceID.random()
        return TVDevice(id: id, tvProtocol: .demo, name: name, host: "\(id.rawValue).demo.invalid")
    }

    /// A TV that reports a hardware id, as discovery finds it: under a new id each time.
    private func tvWithHardwareID() -> TVDevice {
        TVDevice(tvProtocol: .demo, name: "Living room", host: "living-room.demo.invalid", hardwareIDs: ["uuid:tv-1"])
    }

    private func isRemote(_ route: AppRoute, of device: TVDevice) -> Bool {
        if case .remote(let shown) = route {
            return shown.id == device.id
        }
        return false
    }
}

/// TV identities that cannot be read, like a Keychain locked before the first unlock.
private struct LockedIdentityIndex: DeviceIdentityIndex {
    struct Locked: Error {}

    func identities() async throws -> [DeviceIdentity] {
        throw Locked()
    }

    func save(_ identity: DeviceIdentity) async throws {
        throw Locked()
    }

    func remove(_ id: DeviceID) async throws {
        throw Locked()
    }

    func removeAll() async throws {
        throw Locked()
    }
}
