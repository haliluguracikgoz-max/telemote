import Foundation
import ProtocolSupport
import RemoteCore
import Transport

/// One Roku device over ECP (docs/protocols/roku.md). ECP is stateless HTTP, so "connected" means:
/// device-info answered, "Control by mobile apps" allows control, and the capabilities are known.
///
/// - Commands go out one at a time, in the order `perform` was called (a FIFO gate), so presses
///   and characters are never reordered; queries may overlap them.
/// - Limited, Disabled and other refusals throw `TVError.limitedMode` and leave the controller in
///   `.failed(.limitedMode)` with no capabilities until a later `connect` succeeds; `controlMode`
///   says which refusal it was. A command that gets no answer drops the connection
///   (`.disconnected`).
/// - It never connects on its own: the session manager calls `connect` again (with backoff, or
///   after Wake-on-LAN). Until `connect` succeeds, commands, lists and queries throw
///   `TVError.unreachable`.
/// - `connect` honours task cancellation; `disconnect` ends a `connect` still running and cancels
///   the commands still waiting for their turn.
/// - Roku needs no pairing and keeps no credentials.
public actor RokuECPController: TVController {
    public nonisolated let device: TVDevice
    nonisolated let http: any HTTPClient
    /// `host:port` of the ECP server; nil when `device.host` cannot form a URL.
    nonisolated let authority: String?
    private let broadcaster: StateBroadcaster<ControllerState>

    public internal(set) var state = ControllerState() {
        didSet {
            if state != oldValue {
                broadcaster.send(state)
            }
        }
    }

    /// The latest device-info. Identifiers in it stay on the phone (it redacts its description).
    public internal(set) var deviceInfo: RokuDeviceInfo?
    /// "Control by mobile apps" as last seen: from device-info, the probe of firmware without the
    /// field, or a refusal (`.limited` after a Limited answer, `.disabled` after a 401). A bare 403
    /// leaves it unchanged.
    public internal(set) var controlMode: RokuControlMode = .unknown

    var isPoweredOn = true
    /// Roku names of keys sent with `keydown` and not released yet.
    var heldKeys: Set<String> = []
    /// `query/audio-device` answered at the last connection (Roku OS 16.1+).
    var hasAudioDevice = false
    /// Bumped by `disconnect`: work started before it no longer changes the state.
    var epoch = 0
    /// The connection attempt in progress; `disconnect` cancels it.
    private var connectTask: Task<Void, any Error>?
    private var gateIsBusy = false
    private var gateWaiters: [CheckedContinuation<Void, Never>] = []

    public init(device: TVDevice, http: any HTTPClient) {
        self.device = device
        self.http = http
        self.authority = EndpointURL.authority(host: device.host, port: device.port ?? RokuECPAdapter.defaultPort)
        self.broadcaster = StateBroadcaster(ControllerState())
    }

    public func stateUpdates() -> AsyncStream<ControllerState> {
        broadcaster.stream()
    }

    /// Reads device-info, checks "Control by mobile apps" and learns the capabilities; returns
    /// once the state is `.connected`. Throws `TVError.limitedMode` while control is not allowed,
    /// and `TVError.cancelled` when the task is cancelled or `disconnect` runs; `pairing` is never
    /// used. Calling it again while connected refreshes the capabilities.
    public func connect(pairing: (any PairingInteraction)?) async throws {
        let ticket = epoch
        await enterGate()
        defer { leaveGate() }
        try ensureCurrent(ticket)
        let task = Task { try await self.establish(ticket: ticket) }
        connectTask = task
        defer { connectTask = nil }
        try await withTaskCancellationHandler {
            try await task.value
        } onCancel: {
            task.cancel()
        }
        // `disconnect` or a refusal may have come in while this call was resuming.
        if ticket != epoch || state.connection != .connected {
            if case .failed(let error) = state.connection {
                throw error
            }
            throw TVError.cancelled
        }
    }

    /// Ends a `connect` still running, forgets the capabilities and releases held keys (best
    /// effort). Commands still waiting for their turn fail with `TVError.cancelled`.
    public func disconnect() async {
        epoch &+= 1
        connectTask?.cancel()
        state = ControllerState(connection: .disconnected)
        // Wait for the command in flight, so a releasing `keyup` cannot overtake its `keydown`.
        await enterGate()
        defer { leaveGate() }
        await releaseHeldKeys()
    }

    /// Sends one command, after the ones before it. Throws `TVError.unreachable` while not
    /// connected.
    public func perform(_ command: Command) async throws {
        let ticket = epoch
        try ensureConnected()
        await enterGate()
        defer { leaveGate() }
        try ensureCurrent(ticket)
        try ensureConnected()
        do {
            try await execute(command, ticket: ticket)
        } catch {
            let failure = TVError(mapping: error)
            if ticket == epoch {
                noteFailure(failure, duringConnect: false)
            }
            throw failure
        }
    }

    // MARK: - Connecting

    /// One connection attempt, in its own task so `disconnect` can cancel it; `connect` holds the
    /// gate. `ticket` is the epoch the attempt belongs to.
    func establish(ticket: Int) async throws {
        do {
            try ensureCurrent(ticket)
            if state.connection != .connected {
                state.connection = .connecting
            }
            let snapshot = try await probe()
            try ensureCurrent(ticket)
            apply(snapshot)
            await releaseHeldKeys()
            try ensureCurrent(ticket)
            state.connection = .connected
        } catch {
            // A cancelled request may surface as a transport error: cancellation wins.
            let failure = (Task.isCancelled || ticket != epoch) ? TVError.cancelled : TVError(mapping: error)
            if ticket == epoch {
                noteFailure(failure, duringConnect: true)
            }
            throw failure
        }
    }

    /// device-info and the mode check, then what the capabilities need, in parallel.
    func probe() async throws -> ECPSnapshot {
        let info = try ECPParser.deviceInfo(try await query(ECPTarget.deviceInfo))
        deviceInfo = info
        controlMode = info.controlMode
        guard !controlMode.refusesControl else {
            throw TVError.limitedMode
        }
        try Task.checkCancellation()
        async let appsAnswer = fetch(ECPTarget.apps)
        async let activeAppAnswer = fetch(ECPTarget.activeApp)
        async let channelsAnswer = fetch(ECPTarget.tvChannels, when: info.isTV)
        async let audioAnswer = fetch(ECPTarget.audioDevice, when: info.isSoftwareVersion(atLeast: 16, 1))
        let apps = try optionalAnswer(await appsAnswer, parse: ECPParser.apps)
        let activeApp = try optionalAnswer(await activeAppAnswer, parse: ECPParser.activeApp)
        let channels = try optionalAnswer(await channelsAnswer, parse: ECPParser.tvChannels)
        let audio = try optionalAnswer(await audioAnswer, parse: ECPParser.audioDevice)
        if controlMode == .unknown {
            try await probeControl(apps: apps)
        }
        return ECPSnapshot(info: info, apps: apps, activeApp: activeApp, channels: channels, audio: audio)
    }

    /// Firmware without `ecp-setting-mode` (Roku OS 14.1.4): Limited refused the app list on every
    /// device seen, so reaching this point means it answered. Roku documents icons as Enabled only,
    /// so an icon request settles it without changing anything on the TV (section 4.5).
    func probeControl(apps: [RokuApp]?) async throws {
        guard let apps, let sample = apps.first(where: { !$0.isInput }) ?? apps.first else {
            return
        }
        do {
            _ = try await send(.get, ECPTarget.icon(sample.id))
        } catch TVError.limitedMode {
            throw TVError.limitedMode
        } catch TVError.cancelled {
            throw TVError.cancelled
        } catch {
            // Any other answer (an app without an icon, a slow TV) is not a refusal.
        }
        controlMode = .enabled
    }

    func apply(_ snapshot: ECPSnapshot) {
        let features = ECPFeatures(deviceInfo: snapshot.info, apps: snapshot.apps, channels: snapshot.channels)
        isPoweredOn = snapshot.info.isPoweredOn
        hasAudioDevice = snapshot.audio != nil
        var next = state
        next.capabilities = features.capabilities
        next.supportedKeys = features.supportedKeys
        next.holdableKeys = features.holdableKeys
        next.volume = snapshot.audio.map { VolumeState(level: $0.volume, isMuted: $0.muted) }
        next.foregroundAppID = snapshot.activeApp?.appId
        next.currentInputID = ECPFeatures.inputID(next.foregroundAppID, capabilities: next.capabilities)
        next.isTextInputFocused = false
        state = next
    }

    /// Records the app or input in front while connected: `foregroundAppID`, and `currentInputID`
    /// when it is one of the TV's inputs (nil for an app or the home screen).
    func noteForeground(_ appID: String?) {
        guard state.connection == .connected else {
            return
        }
        var next = state
        next.foregroundAppID = appID
        next.currentInputID = ECPFeatures.inputID(appID, capabilities: next.capabilities)
        state = next
    }

    /// Updates the state after a failure. A refusal hides every control until the next successful
    /// connection (a permanent failure: the session manager stops and re-tests on foreground); a
    /// TV that does not answer drops the connection (the session manager reconnects or offers
    /// Wake TV). Other failures end a connection attempt but leave a working connection alone.
    func noteFailure(_ failure: TVError, duringConnect: Bool) {
        switch failure {
        case .limitedMode:
            state = ControllerState(connection: .failed(.limitedMode))
        case .unreachable, .timedOut, .connectionRefused:
            state.connection = .disconnected
        case .cancelled:
            if duringConnect {
                state.connection = .disconnected
            }
        default:
            if duringConnect {
                state.connection = .failed(failure)
            }
        }
    }

    /// Throws `TVError.cancelled` when `disconnect` ran since `ticket` was taken, or the task was
    /// cancelled.
    func ensureCurrent(_ ticket: Int) throws {
        guard ticket == epoch, !Task.isCancelled else {
            throw TVError.cancelled
        }
    }

    /// Commands, lists and queries need a connection; only `connect` makes one.
    func ensureConnected() throws {
        guard state.connection == .connected else {
            throw TVError.unreachable
        }
    }

    // MARK: - Command gate

    func enterGate() async {
        guard gateIsBusy else {
            gateIsBusy = true
            return
        }
        await withCheckedContinuation { continuation in
            gateWaiters.append(continuation)
        }
    }

    /// Hands the gate to the next waiter, in arrival order.
    func leaveGate() {
        if gateWaiters.isEmpty {
            gateIsBusy = false
        } else {
            gateWaiters.removeFirst().resume()
        }
    }
}

/// What one connection attempt learned.
struct ECPSnapshot: Sendable {
    var info: RokuDeviceInfo
    var apps: [RokuApp]?
    var activeApp: RokuActiveApp?
    var channels: [RokuTVChannel]?
    var audio: RokuAudioDevice?
}
