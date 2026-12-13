import PairingFeature
import RemoteCore

/// The pairing on screen: its model, and the controller that the session manager makes for it on
/// the first attempt (checking the kill switches) and adopts once the TV is paired, so the TV shows
/// no second prompt.
@MainActor
final class PairingAttempt {
    let device: TVDevice
    let model: PairingModel
    private let slot: PairingControllerSlot

    /// - Parameter record: takes `pairing_succeeded` (with the attempt's duration, the user's part
    ///   on the TV included) and `pairing_failed` for each attempt; a cancelled attempt is neither.
    init(
        device: TVDevice,
        sessions: SessionManager,
        credentials: any CredentialStore,
        record: @escaping @MainActor @Sendable (UsageEvent) -> Void = { _ in }
    ) {
        let slot = PairingControllerSlot(device: device, sessions: sessions)
        let deviceID = device.id
        let tvProtocol = device.tvProtocol
        self.device = device
        self.slot = slot
        model = PairingModel(
            device: device,
            connection: PairingConnection(
                connect: { pairing in
                    let clock = ContinuousClock()
                    let start = clock.now
                    do {
                        try await slot.connect(pairing: pairing)
                    } catch {
                        if let failure = PairingFailure(error: error) {
                            await record(.pairingFailed(tvProtocol, reason: failure.reason))
                        }
                        throw error
                    }
                    await record(.pairingSucceeded(tvProtocol, duration: clock.now - start))
                },
                disconnect: { await slot.disconnect() },
                // Pairing calls this once the user confirms that the TV's certificate changed: the
                // next attempt pins the new certificate, and the token and keys stay.
                forgetCredentials: { try await credentials.forgetCertificatePin(of: deviceID) }
            )
        )
    }

    /// The controller the attempts use; nil until the first attempt made it.
    func controller() async -> (any TVController)? {
        await slot.controller
    }

    /// "Test again" in the pairing screen's troubleshooting: connects the attempts' controller
    /// without pairing UI. A TV whose settings refuse the app (Roku's "Control by mobile apps")
    /// shows only when it is connected to; a probe of its address passes.
    var connectWithoutPairing: @Sendable () async throws -> Void {
        let slot = slot
        return { try await slot.connectWithoutPairing() }
    }
}

/// Makes the pairing's controller once, through the session manager, and keeps it for every
/// attempt: a retry talks to the same controller, and the paired one is the one adopted.
actor PairingControllerSlot {
    private let device: TVDevice
    private let sessions: SessionManager
    private var making: Task<any TVController, any Error>?
    private(set) var controller: (any TVController)?

    init(device: TVDevice, sessions: SessionManager) {
        self.device = device
        self.sessions = sessions
    }

    /// Connects, pairing through `pairing` when the TV asks. Throws a `TVError`
    /// (`.disabledRemotely` when the TV's protocol is switched off remotely).
    func connect(pairing: any PairingInteraction) async throws {
        let controller = try await make()
        if Task.isCancelled {
            throw TVError.cancelled
        }
        try await controller.connect(pairing: pairing)
    }

    /// Connects without pairing UI: throws `TVError.pairingRequired` when the TV needs pairing.
    func connectWithoutPairing() async throws {
        let controller = try await make()
        try await controller.connect(pairing: nil)
    }

    func disconnect() async {
        await controller?.disconnect()
    }

    private func make() async throws -> any TVController {
        if let controller {
            return controller
        }
        if let making {
            return try await making.value
        }
        let sessions = sessions
        let device = device
        let task = Task { () async throws -> any TVController in
            try await sessions.makePairingController(for: device)
        }
        making = task
        defer { making = nil }
        let made = try await task.value
        controller = made
        return made
    }
}

extension CredentialStore {
    /// Forgets the certificate pinned for `device` and keeps its other secrets (token, client key,
    /// extras), so the next connection pins the certificate the TV presents. Nothing left to keep
    /// deletes the entry.
    func forgetCertificatePin(of device: DeviceID) async throws {
        guard var stored = try await credentials(for: device), stored.pinnedCertificateSHA256 != nil else {
            return
        }
        stored.pinnedCertificateSHA256 = nil
        try await setCredentials(stored == DeviceCredentials() ? nil : stored, for: device)
    }
}
