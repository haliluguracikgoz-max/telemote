import Foundation
import ProtocolSupport
import RemoteCore
import Transport

/// Drives one Samsung Tizen TV (docs/protocols/samsung.md). `connect` reads the device info, then
/// opens `wss://<ip>:8002` with the stored token, pinning the TV's self-signed certificate on first
/// use, or `ws://<ip>:8001` on sets without token pairing and when 8002 fails at the transport
/// level. A new client makes the TV show an Allow prompt; the token it hands out is kept in the
/// `CredentialStore` with the certificate pin.
public actor SamsungTizenController: TVController {
    /// `DeviceCredentials.extras` keys.
    static let pairedKey = "paired"
    static let macKey = "mac"
    /// Available on every connected TV; pointer, app list and power on depend on what it reports.
    static let baseCapabilities: Set<Capability> = [
        .dpad, .touchpad, .volume, .mute, .channel, .power, .numberPad, .mediaTransport, .keyboard, .appLaunch,
    ]

    public nonisolated let device: TVDevice
    let dependencies: AdapterDependencies
    let replies: PendingReplies<String, SamsungEvent>
    private let broadcaster: StateBroadcaster<ControllerState>

    public internal(set) var state: ControllerState {
        didSet {
            if state != oldValue {
                broadcaster.send(state)
            }
        }
    }

    var session: SamsungSession?
    /// Apps from the last `ed.installedApp.get` answer; nil while the TV has not answered one.
    var installedApps: [SamsungApp]?
    /// For Wake-on-LAN: from discovery, else the stored credentials, else the device info.
    var wakeOnLANAddress: MACAddress?
    /// The last device info the TV answered, for `refreshedDevice()`.
    var reportedInfo: SamsungDeviceInfo?
    var generation = 0
    var readerTask: Task<Void, Never>?
    var holdTask: Task<Void, Never>?
    var standbyTask: Task<Void, Never>?
    var handshakeSignals: AsyncStream<SamsungHandshakeSignal>.Continuation?
    private var connectTask: Task<Void, any Error>?

    init(device: TVDevice, dependencies: AdapterDependencies) {
        self.device = device
        self.dependencies = dependencies
        replies = PendingReplies(clock: dependencies.clock)
        wakeOnLANAddress = device.macAddress
        let initial = ControllerState(capabilities: device.macAddress == nil ? [] : [.powerOn])
        broadcaster = StateBroadcaster(initial)
        state = initial
    }

    deinit {
        readerTask?.cancel()
        holdTask?.cancel()
        standbyTask?.cancel()
        connectTask?.cancel()
        handshakeSignals?.finish()
        if let connection = session?.connection {
            Task { await connection.close() }
        }
    }

    public func stateUpdates() -> AsyncStream<ControllerState> {
        broadcaster.stream()
    }

    /// `device` with what the TV's device info reported (docs/protocols/samsung.md §3): its name,
    /// model, Wake-on-LAN address and UPnP UUID (as discovery records it), and the capabilities
    /// while connected. Nil before the device info answered.
    public func refreshedDevice() -> TVDevice? {
        guard let info = reportedInfo else { return nil }
        var updated = device
        updated.name = SamsungDeviceInfo.displayText(info.name, maximumLength: 100) ?? updated.name
        updated.manufacturer = "Samsung"
        updated.model = SamsungDeviceInfo.displayText(info.modelName, maximumLength: 40) ?? updated.model
        updated.macAddress = info.wakeOnLANAddress ?? updated.macAddress
        if let uuid = SamsungDeviceInfo.uuid(info.deviceID) {
            updated.hardwareIDs.insert("uuid:" + uuid)
        }
        if state.connection == .connected {
            updated.capabilities = state.capabilities
        }
        return updated
    }

    public func connect(pairing: (any PairingInteraction)?) async throws {
        try await connect(pairing: pairing, allowingStandby: false)
    }

    public func disconnect() async {
        connectTask?.cancel()
        connectTask = nil
        let connection = detachSession()
        publishDisconnected(.disconnected)
        await connection?.close()
    }

    /// Connects once: concurrent callers wait for the attempt in flight. `allowingStandby` lets the
    /// power-on path open the channel of a TV in network standby.
    func connect(pairing: (any PairingInteraction)?, allowingStandby: Bool) async throws(TVError) {
        if let connectTask {
            do {
                try await connectTask.value
            } catch {
                throw TVError(mapping: error)
            }
            return
        }
        if session?.isConnected == true {
            return
        }
        let task = Task { try await self.establish(pairing: pairing, allowingStandby: allowingStandby) }
        connectTask = task
        defer {
            if connectTask == task {
                connectTask = nil
            }
        }
        do {
            try await withTaskCancellationHandler {
                try await task.value
            } onCancel: {
                task.cancel()
            }
        } catch {
            throw TVError(mapping: error)
        }
    }
}

// MARK: - Connecting

extension SamsungTizenController {
    /// The state to show after a failed connection attempt.
    static func connectionState(after error: TVError) -> ConnectionState {
        switch error {
        case .cancelled:
            .disconnected
        case .unreachable, .timedOut, .connectionRefused:
            .asleep
        default:
            .failed(error)
        }
    }

    private func establish(pairing: (any PairingInteraction)?, allowingStandby: Bool) async throws(TVError) {
        update { $0.connection = .connecting }
        do {
            try await openSession(pairing: pairing, allowingStandby: allowingStandby)
        } catch {
            let failure = TVError(mapping: error)
            await pairing?.finish()
            publishDisconnected(Self.connectionState(after: failure))
            throw failure
        }
        await pairing?.finish()
    }

    private func openSession(pairing: (any PairingInteraction)?, allowingStandby: Bool) async throws(TVError) {
        let stored = try await loadCredentials()
        // Without stored credentials the TV would show its prompt: that needs a pairing screen.
        guard stored != nil || pairing != nil else { throw .pairingRequired }
        let info = try await fetchDeviceInfo()
        if wakeOnLANAddress == nil {
            wakeOnLANAddress = info.wakeOnLANAddress
        }
        guard info.isSupported else { throw .unsupported }
        // A TV in network standby counts as off; opening its channel may switch some sets on.
        guard info.powerState != .standby || allowingStandby else { throw .unreachable }
        try await openFirstChannel(info: info, stored: stored, pairing: pairing)
    }

    /// Port 8002, then port 8001 when the TV has no token flow, or when 8002 failed at the transport
    /// level and no token is stored (`SamsungChannel.allowsPlainFallback`).
    private func openFirstChannel(
        info: SamsungDeviceInfo,
        stored: DeviceCredentials?,
        pairing: (any PairingInteraction)?
    ) async throws(TVError) {
        var firstFailure: TVError?
        for channel in SamsungChannel.candidates(for: info) {
            do {
                try await open(channel, info: info, stored: stored, pairing: pairing)
                return
            } catch {
                let failure = TVError(mapping: error)
                if failure == .cancelled {
                    throw failure
                }
                // Port 8001 is a last resort: report why 8002, the TV's real channel, failed.
                if let firstFailure {
                    throw firstFailure
                }
                let hasToken = stored?.token != nil
                let fallsBack = SamsungChannel.allowsPlainFallback(after: failure, hasStoredToken: hasToken)
                guard channel == .secure, fallsBack else { throw failure }
                firstFailure = failure
            }
        }
        throw firstFailure ?? .unsupported
    }

    private func open(
        _ channel: SamsungChannel,
        info: SamsungDeviceInfo,
        stored: DeviceCredentials?,
        pairing: (any PairingInteraction)?
    ) async throws(TVError) {
        let secure = channel == .secure
        let storedToken = secure ? stored?.token : nil
        let pinned = stored?.pinnedCertificateSHA256
        let connection = try await openSocket(secure: secure, token: storedToken, pinned: pinned)
        let presented = secure ? connection.peerCertificate?.sha256 : nil
        if let pinned, let presented, pinned != presented {
            await connection.close()
            throw .certificateChanged
        }
        let (generation, signals) = begin(connection, channel: channel, info: info)
        do {
            let received = try await awaitHandshake(signals, pairing: pairing, paired: stored != nil)
            var token = stored?.token
            if secure {
                token = SamsungTokenAction(received: received, stored: storedToken).apply(to: storedToken)
            }
            try await saveCredentials(stored, token: token, pin: secure ? (pinned ?? presented) : pinned)
        } catch {
            await discardSession(generation)
            throw TVError(mapping: error)
        }
        // The socket closed after the result, or `disconnect` ran meanwhile.
        guard session?.generation == generation else { throw Task.isCancelled ? .cancelled : .unreachable }
        publishConnected()
        startStandbyWatch(generation: generation)
        // The answer, if any, adds `.appList` (2020+ sets usually ignore the request).
        try? await send(SamsungMessages.installedAppsRequest(), generation: generation)
    }

    private func openSocket(
        secure: Bool,
        token: String?,
        pinned: Data?
    ) async throws(TVError) -> any WebSocketConnection {
        guard
            let url = SamsungMessages.channelURL(
                host: device.host,
                secure: secure,
                clientName: dependencies.clientName,
                token: token
            )
        else { throw .unreachable }
        let request = WebSocketRequest(
            url: url,
            trust: secure ? .trustOnFirstUse(pinnedSHA256: pinned) : .system,
            connectTimeout: SamsungTiming.connect,
            // No silence limit: the TV may send nothing for minutes (`SamsungTiming`, #21).
            idleTimeout: nil
        )
        do {
            return try await dependencies.webSockets.connect(request)
        } catch {
            throw TVError(mapping: error)
        }
    }

    /// Makes `connection` the current session and starts reading it.
    private func begin(
        _ connection: any WebSocketConnection,
        channel: SamsungChannel,
        info: SamsungDeviceInfo
    ) -> (Int, AsyncStream<SamsungHandshakeSignal>) {
        if let stale = detachSession() {
            Task { await stale.close() }
        }
        generation += 1
        let (signals, continuation) = AsyncStream.makeStream(of: SamsungHandshakeSignal.self)
        handshakeSignals = continuation
        session = SamsungSession(generation: generation, connection: connection, channel: channel, info: info)
        readerTask = makeReader(connection, generation: generation)
        return (generation, signals)
    }

    /// Waits for the pairing result, at most `SamsungTiming.pairing`; returns the token the TV sent,
    /// if any. `paired`: we connected to this TV before (stored credentials).
    private func awaitHandshake(
        _ signals: AsyncStream<SamsungHandshakeSignal>,
        pairing: (any PairingInteraction)?,
        paired: Bool
    ) async throws(TVError) -> String? {
        let promptDelay = paired ? SamsungTiming.pairedPromptShown : SamsungTiming.promptShown
        let timer = startHandshakeTimer(promptAfter: promptDelay)
        defer { timer?.cancel() }
        var isPromptShown = false
        for await signal in signals {
            switch signal {
            case .promptDue:
                // Also without a pairing screen (a reconnect): the app can still say "Choose Allow on
                // your TV", and the attempt keeps waiting for the TV's answer (#21).
                isPromptShown = true
                update { $0.connection = .pairing(.acceptOnTV) }
                await pairing?.show(.acceptOnTV)
            case .expired:
                throw .pairingTimedOut
            case .closed(let error):
                throw error ?? SamsungHandshake.closedBeforeResult(paired: paired)
            case .finished(let outcome):
                return try SamsungHandshake.token(from: outcome, paired: paired, promptShown: isPromptShown)
            }
        }
        throw .cancelled
    }

    private func startHandshakeTimer(promptAfter promptDelay: Duration) -> Task<Void, Never>? {
        guard let continuation = handshakeSignals else { return nil }
        let clock = dependencies.clock
        return Task {
            do {
                try await clock.sleep(for: promptDelay)
                continuation.yield(.promptDue)
                try await clock.sleep(for: SamsungTiming.pairing - promptDelay)
                continuation.yield(.expired)
            } catch {
                return
            }
        }
    }

    private func discardSession(_ generation: Int) async {
        guard session?.generation == generation, let connection = detachSession() else { return }
        await connection.close()
    }

    /// A credential store read or write failed (the same text as the Android TV adapter's). The
    /// store's own error is never passed on: the text must stay static.
    static let credentialsUnavailable = TVError.protocolViolation("Credentials unavailable")

    /// The stored credentials. A failed read is neither "never paired" nor "asleep": it throws
    /// `credentialsUnavailable`.
    func loadCredentials() async throws(TVError) -> DeviceCredentials? {
        let stored: DeviceCredentials?
        do {
            stored = try await dependencies.credentials.credentials(for: device.id)
        } catch {
            throw error is CancellationError ? TVError.cancelled : Self.credentialsUnavailable
        }
        if wakeOnLANAddress == nil, let text = stored?.extras[Self.macKey] {
            wakeOnLANAddress = SamsungWakeOnLAN.parseMAC(text)
        }
        return stored
    }

    /// Saves what the TV gave us, before the connection counts as made. A failed save fails the
    /// connection with `credentialsUnavailable`: a remote that works now but lost its token by the
    /// next reconnect would look like the TV forgetting the pairing (#21).
    private func saveCredentials(_ stored: DeviceCredentials?, token: String?, pin: Data?) async throws(TVError) {
        var updated = stored ?? DeviceCredentials()
        updated.token = token
        updated.pinnedCertificateSHA256 = pin
        updated.extras[Self.pairedKey] = "1"
        if let address = wakeOnLANAddress {
            updated.extras[Self.macKey] = address.description.lowercased()
        }
        guard updated != stored else { return }
        do {
            try await dependencies.credentials.setCredentials(updated, for: device.id)
        } catch {
            throw error is CancellationError ? TVError.cancelled : Self.credentialsUnavailable
        }
    }

    /// `GET http://<ip>:8001/api/v2/`, retried once on a transport failure.
    func fetchDeviceInfo(attempts: Int = SamsungTiming.deviceInfoAttempts) async throws(TVError) -> SamsungDeviceInfo {
        guard let url = SamsungMessages.deviceInfoURL(host: device.host) else { throw .unreachable }
        let request = HTTPRequest(
            url: url,
            timeout: SamsungTiming.deviceInfo,
            maximumResponseBytes: SamsungDeviceInfo.maximumBodyBytes
        )
        var failure = TVError.unreachable
        for _ in 0..<max(1, attempts) {
            let response: HTTPResponse
            do {
                response = try await dependencies.http.send(request)
            } catch {
                failure = TVError(mapping: error)
                guard Self.isTransportFailure(failure) else { throw failure }
                continue
            }
            guard response.status == 200 else { throw .protocolViolation("Unexpected device info status") }
            let info = try SamsungDeviceInfo.parse(response.body)
            reportedInfo = info
            return info
        }
        throw failure
    }

    static func isTransportFailure(_ error: TVError) -> Bool {
        switch error {
        case .unreachable, .timedOut, .connectionRefused:
            true
        default:
            false
        }
    }
}
