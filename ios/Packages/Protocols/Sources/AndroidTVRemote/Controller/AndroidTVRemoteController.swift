import Foundation
import ProtocolSupport
import RemoteCore
import Transport

/// Drives one Android TV, Google TV or Android-based TV through Android TV Remote v2: pairing on
/// port 6467, control on port 6466, both over mutual TLS with this install's client certificate.
///
/// Capabilities come from the feature bits both sides announce (§7.2), so the UI shows only what the
/// TV can do. When the connection drops, the controller publishes `.disconnected` and the session
/// manager reconnects; it never reconnects on its own. A paired TV stays paired: only a TLS alert
/// from the TV, which rejects this remote's certificate, is `.pairingRequired` (§9).
public actor AndroidTVRemoteController: TVController {
    static let defaultControlPort = 6_466
    /// From connected to the TV's first `remote_start` (§7.1).
    static let readyTimeout: Duration = .seconds(10)
    /// The TV pings about every 5 s while no command is sent (§7.3). Once it has pinged on a connection,
    /// this long without a message in either direction means the connection is gone.
    static let silenceTimeout: Duration = .seconds(16)
    static let silenceCheckInterval: Duration = .seconds(2)
    /// What Telemote reports about itself in `remote_configure`.
    static let clientInfo = RemoteSession.ClientInfo(packageName: "app.telemote", appVersion: "1.0.0")

    public nonisolated let device: TVDevice
    let dependencies: AdapterDependencies
    let broadcaster = StateBroadcaster(ControllerState())
    let ready: PendingReplies<Int, Void>

    var phase = ConnectionState.disconnected
    var session = RemoteSession(client: AndroidTVRemoteController.clientInfo)
    var lastConnected: ControllerState?
    var connection: (any StreamConnection)?
    /// Grows with every control connection and on `disconnect()`: events from older ones are ignored.
    var generation = 0
    var messageCount = 0
    /// Whether the TV has pinged on the current control connection; only then is silence watched.
    var heardPing = false
    var lastEnd: ConnectionEnd?
    var readerTask: Task<Void, Never>?
    var keepAlive: KeepAliveSupervisor?
    var connectTask: Task<Void, any Error>?

    /// How the latest control connection ended.
    enum ConnectionEnd: Sendable {
        case closed
        case tlsFailure
        case failed(TVError)
    }

    init(device: TVDevice, dependencies: AdapterDependencies) {
        self.device = device
        self.dependencies = dependencies
        ready = PendingReplies(clock: dependencies.clock)
    }

    deinit {
        connectTask?.cancel()
        readerTask?.cancel()
        keepAlive?.stop()
        if let connection {
            Task {
                await connection.close()
            }
        }
    }

    public var state: ControllerState {
        broadcaster.value
    }

    public func stateUpdates() -> AsyncStream<ControllerState> {
        broadcaster.stream()
    }

    public func connect(pairing: (any PairingInteraction)?) async throws {
        if phase == .connected {
            return
        }
        if let running = connectTask {
            try await running.value
            return
        }
        let task = Task {
            try await self.establish(pairing: pairing)
        }
        connectTask = task
        defer { connectTask = nil }
        try await withTaskCancellationHandler {
            try await task.value
        } onCancel: {
            task.cancel()
        }
    }

    public func disconnect() async {
        connectTask?.cancel()
        generation += 1
        ready.failAll(.cancelled)
        await closeControlConnection()
        phase = .disconnected
        publish()
    }

    public func perform(_ command: Command) async throws {
        guard CommandEncoder.isEverSupported(command) else { throw TVError.unsupported }
        guard phase == .connected, let connection else { throw TVError.unreachable }
        let messages = try CommandEncoder.messages(for: command, in: session)
        guard !messages.isEmpty else { return }
        do {
            try await connection.send(Framing.frames(messages.map(\.serialized)))
        } catch {
            throw TVError(mapping: error)
        }
        // The TV does not ping while commands arrive, so a command counts as activity (§7.3).
        keepAlive?.noteActivity()
    }

    /// Publishes the current snapshot when it changed. While not connected, the last connected
    /// capabilities stay, so the remote does not jump around during a reconnect.
    func publish() {
        var snapshot: ControllerState
        if phase == .connected {
            snapshot = session.controllerState(connection: .connected)
            lastConnected = snapshot
        } else {
            snapshot = lastConnected ?? ControllerState()
            snapshot.connection = phase
            snapshot.isTextInputFocused = false
        }
        if snapshot != broadcaster.value {
            broadcaster.send(snapshot)
        }
    }
}

// MARK: - Connecting

extension AndroidTVRemoteController {
    /// Why the control port refused this remote: the TV rejected its certificate with a TLS alert.
    private struct PairingLost: Error {}

    private var controlPort: UInt16? {
        UInt16(exactly: device.port ?? Self.defaultControlPort).flatMap { $0 < .max ? $0 : nil }
    }

    private func establish(pairing: (any PairingInteraction)?) async throws {
        phase = .connecting
        publish()
        do {
            try await connectOrPair(pairing: pairing)
        } catch {
            let failure = Self.failure(for: error)
            await closeControlConnection()
            phase = failure == .cancelled ? .disconnected : .failed(failure)
            publish()
            throw failure
        }
    }

    /// What a failed connect reports. A cancelled connect is `.cancelled`, whatever the transport
    /// said while its connection was torn down.
    private static func failure(for error: any Error) -> TVError {
        if Task.isCancelled {
            return .cancelled
        }
        return error is PairingLost ? .pairingRequired : TVError(mapping: error)
    }

    private func connectOrPair(pairing: (any PairingInteraction)?) async throws {
        guard let port = controlPort, port > 0 else { throw TVError.unsupported }
        let identity = try await clientIdentity()
        let stored = try await storedCredentials()
        guard stored != nil else {
            guard let pairing else { throw TVError.pairingRequired }
            try await pair(port: port + 1, identity: identity, interaction: pairing)
            try await openControl(port: port, identity: identity, pin: nil)
            return
        }
        do {
            try await openControl(port: port, identity: identity, pin: stored?.pinnedCertificateSHA256)
        } catch is PairingLost {
            guard let pairing else { throw TVError.pairingRequired }
            try await pair(port: port + 1, identity: identity, interaction: pairing)
            try await openControl(port: port, identity: identity, pin: nil)
        }
    }

    private func clientIdentity() async throws -> any ClientIdentity {
        do {
            return try await dependencies.clientIdentities.identity(
                label: AndroidTVRemoteAdapter.clientIdentityLabel,
                commonName: dependencies.clientName
            )
        } catch {
            throw TVError.protocolViolation("Client certificate unavailable")
        }
    }

    private func storedCredentials() async throws -> DeviceCredentials? {
        do {
            return try await dependencies.credentials.credentials(for: device.id)
        } catch {
            throw TVError.protocolViolation("Credentials unavailable")
        }
    }

    private func save(_ credentials: DeviceCredentials) async throws {
        do {
            try await dependencies.credentials.setCredentials(credentials, for: device.id)
        } catch {
            throw TVError.protocolViolation("Credentials unavailable")
        }
    }

    /// Runs the pairing flow, then stores that this TV knows our certificate. The control port's
    /// certificate is pinned on its first connection.
    private func pair(port: UInt16, identity: any ClientIdentity, interaction: any PairingInteraction) async throws {
        let flow = PairingFlow(
            host: device.host,
            port: port,
            clientName: dependencies.clientName,
            identity: identity,
            streams: dependencies.streams,
            clock: dependencies.clock,
            interaction: interaction,
            codeShown: { [weak self] in await self?.showPairingPrompt() }
        )
        do {
            try await flow.run()
        } catch {
            await interaction.finish()
            throw error
        }
        await interaction.finish()
        phase = .connecting
        publish()
        try await save(DeviceCredentials(extras: [CredentialKey.pairing: CredentialKey.pairingVersion]))
    }

    private func showPairingPrompt() {
        phase = .pairing(.enterCode(.sixHex))
        publish()
    }

    /// Opens the control connection. Only a TLS alert from the TV means it forgot this remote. A
    /// connection the TV drops before saying anything (during or after the TLS handshake) is tried once
    /// more, then reported as `.unreachable`, which the session manager retries: a slow, restarting or
    /// busy TV is never taken for one that forgot this remote. A changed certificate is
    /// `.certificateChanged` (§9).
    private func openControl(port: UInt16, identity: any ClientIdentity, pin: Data?) async throws {
        if try await startControlSession(port: port, identity: identity, pin: pin) {
            return
        }
        // Closed before any message: maybe the TV's service was restarting.
        if try await startControlSession(port: port, identity: identity, pin: pin) {
            return
        }
        throw TVError.unreachable
    }

    /// One control connection: true once the TV is ready, false when it closed before any message.
    private func startControlSession(port: UInt16, identity: any ClientIdentity, pin: Data?) async throws -> Bool {
        let request = StreamRequest(
            host: device.host,
            port: port,
            tls: .trustOnFirstUse(pinnedSHA256: pin),
            clientIdentity: identity
        )
        let opened: any StreamConnection
        do {
            opened = try await dependencies.streams.connect(request)
        } catch TransportError.tlsHandshakeFailed {
            throw PairingLost()
        } catch TransportError.closed where !Task.isCancelled {
            // The TV took the connection, then dropped it during the TLS handshake.
            return false
        }
        generation += 1
        let current = generation
        connection = opened
        session = RemoteSession(client: Self.clientInfo)
        messageCount = 0
        heardPing = false
        keepAlive?.stop()
        keepAlive = nil
        lastEnd = nil
        do {
            try await ready.request(current, timeout: Self.readyTimeout) {
                await self.startReading(opened, generation: current)
            }
        } catch {
            return try await controlSessionFailed(TVError(mapping: error))
        }
        try await pinIfNeeded(opened.peerCertificate, stored: pin)
        // disconnect() ran while the pin was saved: it closed this connection.
        guard generation == current else { throw TVError.cancelled }
        phase = .connected
        watchSilenceIfPinging(generation: current)
        publish()
        return true
    }

    /// False to try again (closed before any message); throws otherwise.
    private func controlSessionFailed(_ error: TVError) async throws -> Bool {
        let silent = messageCount == 0
        let end = lastEnd
        await closeControlConnection()
        switch end {
        case .tlsFailure where silent:
            throw PairingLost()
        case .closed where silent, .failed(.unreachable) where silent:
            // A clean close or a reset before the TV said anything.
            return false
        default:
            throw error
        }
    }

    private func pinIfNeeded(_ certificate: PeerCertificate?, stored pin: Data?) async throws {
        guard pin == nil, let certificate else { return }
        var credentials = try await storedCredentials() ?? DeviceCredentials()
        credentials.pinnedCertificateSHA256 = certificate.sha256
        credentials.extras[CredentialKey.pairing] = CredentialKey.pairingVersion
        try await save(credentials)
    }

    func closeControlConnection() async {
        readerTask?.cancel()
        readerTask = nil
        keepAlive?.stop()
        keepAlive = nil
        let closing = connection
        connection = nil
        await closing?.close()
    }
}

/// Keys in `DeviceCredentials.extras`.
enum CredentialKey {
    /// Present once pairing succeeded: the TV knows this install's client certificate.
    static let pairing = "androidtv.pairing"
    static let pairingVersion = "polo-v2"
}
