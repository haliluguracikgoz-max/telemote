import Entitlements
import Foundation
import OnboardingFeature
import PairingFeature
import RemoteCore
import RemoteFeature

/// The troubleshooting center a screen asked for (spec §8.3): where it was opened from, what went
/// wrong, and the TV it is about when one is known. The root view presents it as a sheet.
struct TroubleshootingRequest: Identifiable {
    let id = UUID()
    let context: TroubleshootingContext
    let device: TVDevice?
}

/// What a troubleshooting button asked for. It runs once the sheet is gone
/// (`AppModel.troubleshootingDismissed()`), so the next screen never fights the dismissal.
enum TroubleshootingHandOff: Equatable {
    case pairAgain(TVDevice)
    case enterIPAddress
}

extension DiscoveryHelpRequest {
    /// The troubleshooting center's context for this request: discovery, with the error that
    /// matches its reason.
    var troubleshootingContext: TroubleshootingContext {
        TroubleshootingContext(entryPoint: .discovery, tvProtocol: tvProtocol, issue: issue)
    }
}

/// The TV side of the app model: the remote, pairing, the Demo TV, switching TVs and
/// troubleshooting, all through core's session manager and device repository.
extension AppModel {
    // MARK: - Remote

    /// The remote for `device`. Commands go through the session manager, and the app's one rating
    /// prompt counts them across TV switches (#23); troubleshooting and pairing again leave the
    /// remote through `onRoute`.
    func makeRemote(for device: TVDevice) -> RemoteScreenModel {
        let remote = RemoteScreenModel(
            device: device,
            sink: SessionCommandSink(session: environment.sessions),
            reviewPrompter: environment.reviewPrompter
        )
        remote.onRoute = { [weak self] route in self?.open(route) }
        return remote
    }

    /// Whether something covers the remote now, for the rating prompt (#23): another screen (the
    /// hard paywall too), the closable paywall, Settings or the troubleshooting center. The prompt
    /// reads it only when it decides, so nothing keeps it in sync.
    var isRemoteCovered: Bool {
        guard case .remote = screen else { return true }
        return isPaywallPresented || isSettingsPresented || troubleshooting != nil
    }

    /// Connects to the remote's TV and keeps the remote current while it shows (the remote's
    /// `.task`): a returning user's TV, a TV picked from the menu, or the TV that was just paired,
    /// which the session manager already holds, so it is not connected twice.
    func runRemote(_ remote: RemoteScreenModel) async {
        let sessions = environment.sessions
        let updates = sessions.stateUpdates()
        async let following: Void = remote.follow(updates)
        // A failure shows in the session state, which the remote follows.
        try? await sessions.connect(to: remote.device)
        await following
    }

    /// Tells the session about each network change that matters to a TV connection (#21), until
    /// the task is cancelled: the network came back, or moved to another interface or network. A
    /// TV that did not answer is then tried at once instead of after its backoff; the session
    /// ignores it in the background, while connected, during the TV's prompt and after a refusal.
    func followNetworkChanges(_ paths: AsyncStream<NetworkPathSummary>) async {
        let sessions = environment.sessions
        var previous: NetworkPathSummary?
        for await path in paths {
            let matters = NetworkPathSummary.isWorthRetrying(from: previous, to: path)
            previous = path
            if matters {
                await sessions.networkDidChange()
            }
        }
    }

    /// Switches the remote to another saved TV, which becomes the last used one.
    func selectTV(_ device: TVDevice) {
        guard case .remote(let current) = flow.route, current.id != device.id else { return }
        handle(.tvSelected(device))
        let devices = environment.devices
        Task { try? await devices.markUsed(device.id) }
    }

    /// A TV picked from the TV list or typed in: pairs it, under the id it had before the app was
    /// reinstalled when there is one (`rememberedTV(_:)`).
    func chooseTV(_ device: TVDevice) {
        Task { [weak self] in
            guard let self else { return }
            let chosen = await rememberedTV(device)
            handle(.deviceChosen(chosen))
        }
    }

    /// `device` under the id the same TV had before the app was reinstalled, while the Keychain still
    /// holds that TV's secrets: paired under that id, it uses them and does not ask to be allowed
    /// again (#29). Otherwise `device` as it is, also when the Keychain cannot be read (locked before
    /// the first unlock): it then pairs as a new TV.
    func rememberedTV(_ device: TVDevice) async -> TVDevice {
        guard let id = try? await environment.devices.rememberedID(for: device) else { return device }
        var remembered = device
        remembered.id = id
        return remembered
    }

    /// Pairs the remote's TV again (spec §8.3 "Pair again"): the session lets it go and the pairing
    /// screen connects with the TV's stored secrets. A TV that still accepts them connects without a
    /// prompt; one that does not asks again, and its adapter replaces them only once the new pairing
    /// succeeds. A paired TV stays paired until the user removes it.
    func pairAgain(_ device: TVDevice) async {
        guard case .remote = flow.route else { return }
        await environment.sessions.disconnect()
        handle(.pairAgain(device))
    }

    /// The remote asked for troubleshooting or pairing again, about its TV as the session sees it now.
    private func open(_ route: RemoteRoute) {
        guard let device = remote?.device else { return }
        switch route {
        case .troubleshooting(let tvProtocol, let issue):
            troubleshooting = TroubleshootingRequest(
                context: TroubleshootingContext(entryPoint: .remote, tvProtocol: tvProtocol, issue: issue),
                device: device
            )
        case .pairAgain:
            Task { await pairAgain(device) }
        }
    }

    // MARK: - Pairing

    /// The pairing for `device`, through a controller the session manager makes on the first attempt.
    func makePairing(for device: TVDevice) -> PairingAttempt {
        PairingAttempt(
            device: device,
            sessions: environment.sessions,
            credentials: environment.credentials,
            record: { [weak self] event in self?.analytics.record(event) }
        )
    }

    /// The pairing on screen succeeded: the TV is saved and used last, then the session manager
    /// takes over its connection (the TV shows no second prompt) from the saved copy, and the remote
    /// opens. Saving comes first: the session saves what the TV reports only for a saved TV.
    func pairingSucceeded() async {
        guard case .pairing(let device) = flow.route, let attempt = pairing, attempt.device.id == device.id,
            let controller = await attempt.controller()
        else { return }
        let devices = environment.devices
        var paired = controller.device
        if let saved = try? await devices.save(paired) {
            paired = saved
            try? await devices.markUsed(saved.id)
        }
        // A failure shows in the session state, which the remote follows.
        try? await environment.sessions.adopt(controller)
        guard case .pairing(let current) = flow.route, current.id == device.id else { return }
        // The session took what the TV reported about itself (its own name, MAC address and
        // hardware id) and saves it; the remote opens with it.
        if let reported = environment.sessions.state.device, reported.id == paired.id {
            paired = reported
        }
        handle(.paired(paired))
    }

    // MARK: - Demo TV

    /// Discovery's "Try the Demo TV".
    func startDemo() {
        Task { await openDemo() }
    }

    /// Opens the Demo TV's remote. The Demo TV is saved and used last, so the next launch opens it.
    func openDemo() async {
        let demo = AppEnvironment.demoDevice()
        handle(.demoChosen(demo))
        guard case .remote(let shown) = flow.route, shown.id == demo.id else { return }
        analytics.record(.demoStarted)
        _ = try? await environment.devices.save(demo)
        try? await environment.devices.markUsed(demo.id)
    }

    // MARK: - Troubleshooting

    /// Discovery asked for help: the troubleshooting center with the steps for its reason. About a TV
    /// that does not respond, "Test again" asks that TV (#28).
    func requestHelp(_ request: DiscoveryHelpRequest) {
        troubleshooting = TroubleshootingRequest(context: request.troubleshootingContext, device: request.device)
    }

    /// "Test again" in the troubleshooting center about `device` (nil while no TV is known).
    func troubleshootingTest(
        for device: TVDevice?
    ) -> @Sendable (TroubleshootingTopic) async -> TroubleshootingTestResult {
        let checks = troubleshootingChecks()
        return { topic in await checks.run(topic, for: device) }
    }

    /// "Test again" in the pairing screen's troubleshooting: the TV settings check also connects
    /// the pairing's controller (Roku's "Control by mobile apps" refuses only a connection).
    func troubleshootingTest(
        forPairing pairing: PairingAttempt
    ) -> @Sendable (TroubleshootingTopic) async -> TroubleshootingTestResult {
        let checks = troubleshootingChecks(connectWithoutPairing: pairing.connectWithoutPairing)
        let device = pairing.device
        return { topic in await checks.run(topic, for: device) }
    }

    private func troubleshootingChecks(
        connectWithoutPairing: (@Sendable () async throws -> Void)? = nil
    ) -> TroubleshootingChecks {
        TroubleshootingChecks(
            sessions: environment.sessions,
            discovery: environment.discovery,
            isVPNActive: { VPNStatus.isActive() },
            // The grace the TV list gives a scan when the user comes back from Settings.
            accessGrace: environment.discoveryDependencies.timings.recheckGrace,
            connectWithoutPairing: connectWithoutPairing
        )
    }

    /// "Pair again" for the TV a troubleshooting request is about (nil hides the button: no TV, or help
    /// from the TV list, where picking a TV pairs it).
    func pairAgainHandOff(for request: TroubleshootingRequest) -> (@MainActor () -> Void)? {
        guard request.context.entryPoint != .discovery, let device = request.device else { return nil }
        return { [weak self] in self?.troubleshootingHandOff = .pairAgain(device) }
    }

    /// The troubleshooting sheet is gone: runs what its button asked for, if anything.
    func troubleshootingDismissed() {
        guard let handOff = troubleshootingHandOff else { return }
        troubleshootingHandOff = nil
        switch handOff {
        case .pairAgain(let device):
            Task { await pairAgain(device) }
        case .enterIPAddress:
            enterIPAddress()
        }
    }

    /// Opens manual IP address entry in the discovery list on screen; from the remote, in the
    /// add-a-TV list (a TV whose address changed is found again with its saved id).
    func enterIPAddress() {
        if case .remote = flow.route {
            handle(.addTV)
        }
        visibleDiscoveryList?.showManualEntry()
    }

    /// The discovery list on screen, inside onboarding or on its own.
    var visibleDiscoveryList: DiscoveryListModel? {
        onboarding?.discovery ?? setupList
    }

    // MARK: - Access

    /// Why the hard paywall shows: the free window or the subscription ended.
    var lockReason: LockReason {
        if case .locked(let reason) = environment.access.state {
            return reason
        }
        return .freeWindowEnded
    }
}
