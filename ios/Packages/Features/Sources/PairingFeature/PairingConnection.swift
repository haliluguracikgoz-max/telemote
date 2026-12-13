import RemoteCore

/// How the pairing screen reaches the TV. Usually built from the TV's controller with
/// `.controller(_:credentials:)`; the app can also route through its session manager.
public struct PairingConnection: Sendable {
    /// Connects, pairing first through the given interaction when the TV asks for it. Throws a
    /// `TVError` on failure (`TVController.connect(pairing:)`).
    public var connect: @Sendable (any PairingInteraction) async throws -> Void
    /// Closes every socket of the attempt. Safe to call at any time.
    public var disconnect: @Sendable () async -> Void
    /// Deletes the TV's stored secrets (token, client key, certificate pin), so the next attempt
    /// pairs from scratch. Called only when the user chooses "Pair again".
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
    /// it, "Pair again" only reconnects (the adapter drops a rejected key itself).
    public static func controller(
        _ controller: any TVController,
        credentials: (any CredentialStore)? = nil
    ) -> PairingConnection {
        let deviceID = controller.device.id
        return PairingConnection(
            connect: { pairing in try await controller.connect(pairing: pairing) },
            disconnect: { await controller.disconnect() },
            forgetCredentials: { try await credentials?.setCredentials(nil, for: deviceID) }
        )
    }
}
