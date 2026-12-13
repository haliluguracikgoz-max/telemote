import RemoteCore

/// How the pairing screen reaches the TV. Usually built from the TV's controller with
/// `.controller(_:credentials:)`; the app can also route through its session manager.
///
/// A paired TV stays paired (issue #21): nothing here deletes its token or client key. A new pairing
/// replaces them only when it succeeds, when the adapter saves what the TV sent.
public struct PairingConnection: Sendable {
    /// Connects, pairing first through the given interaction when the TV asks for it. Throws a
    /// `TVError` on failure (`TVController.connect(pairing:)`).
    public var connect: @Sendable (any PairingInteraction) async throws -> Void
    /// Closes every socket of the attempt. Safe to call at any time.
    public var disconnect: @Sendable () async -> Void
    /// Forgets the TV's certificate pin and keeps its other secrets (token, client key, extras), so
    /// the next attempt trusts the certificate the TV presents now. Called only when the user
    /// confirms with "Pair again" that a TV whose certificate changed is theirs.
    public var forgetCredentials: @Sendable () async throws -> Void

    public init(
        connect: @escaping @Sendable (any PairingInteraction) async throws -> Void,
        disconnect: @escaping @Sendable () async -> Void,
        forgetCredentials: @escaping @Sendable () async throws -> Void
    ) {
        self.connect = connect
        self.disconnect = disconnect
        self.forgetCredentials = forgetCredentials
    }

    /// Pairs through `controller`. `credentials` is the store the controller's adapter uses; without
    /// it, "Pair again" after a changed certificate keeps the old pin, so the TV fails the same way.
    public static func controller(
        _ controller: any TVController,
        credentials: (any CredentialStore)? = nil
    ) -> PairingConnection {
        let deviceID = controller.device.id
        return PairingConnection(
            connect: { pairing in try await controller.connect(pairing: pairing) },
            disconnect: { await controller.disconnect() },
            forgetCredentials: { try await credentials?.forgetCertificatePin(for: deviceID) }
        )
    }
}

extension CredentialStore {
    /// Clears the TV's certificate pin and keeps everything else; deletes the entry when nothing else
    /// is left. Does nothing when no pin is stored.
    func forgetCertificatePin(for device: DeviceID) async throws {
        guard var stored = try await credentials(for: device), stored.pinnedCertificateSHA256 != nil else {
            return
        }
        stored.pinnedCertificateSHA256 = nil
        let isEmpty = stored.token == nil && stored.clientKey == nil && stored.extras.isEmpty
        let remaining: DeviceCredentials? = isEmpty ? nil : stored
        try await setCredentials(remaining, for: device)
    }
}
