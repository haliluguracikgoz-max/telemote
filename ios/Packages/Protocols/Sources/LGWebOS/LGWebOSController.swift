import Foundation
import ProtocolSupport
import RemoteCore
import Transport

/// One LG webOS TV over SSAP (docs/protocols/lg.md).
///
/// - Connecting opens `wss://<tv>:3001` with the TV's self-signed certificate pinned on first use,
///   or `ws://<tv>:3000` for firmware from before 2018 that never answered on 3001. `hello` and
///   `register` follow: with a stored client key the TV accepts at once; without one it shows a
///   prompt (`PairingPrompt.acceptOnTV`) and sends a new key when the user accepts. The key and the
///   pin go to the `CredentialStore`.
/// - Then it reads the service list, subscribes to power, the foreground app, volume, inputs and
///   apps, opens the pointer input socket (buttons and the pointer) and learns the MAC addresses.
///   Capabilities and keys follow what the TV answered.
/// - A request every 10 s keeps the socket alive; 15 s of silence closes it. A drop publishes
///   `.disconnected` (the session manager reconnects).
/// - Pair once (issue #21): a reconnect without a pairing screen fails with a pairing error only
///   when the TV refuses the stored key. After that such connects do not register until the user
///   pairs again, so the TV shows no prompt because of the app. The key is never deleted: a new
///   pairing replaces it.
/// - `perform` needs a connection: without one it throws `TVError.unreachable`.
public actor LGWebOSController: TVController {
    public nonisolated let device: TVDevice
    let dependencies: AdapterDependencies
    let timing: LGTiming
    private let broadcaster: StateBroadcaster<ControllerState>

    public internal(set) var state = ControllerState() {
        didSet {
            if state != oldValue {
                broadcaster.send(state)
            }
        }
    }

    /// The live connection; nil while disconnected.
    var link: LGLink?
    /// Bumped by every connect and disconnect: a connect that started earlier stops.
    var epoch = 0
    /// Numbers links, so callbacks from a closed socket are recognized.
    var linkCounter = 0
    /// Request ids are never reused: the TV ignores an id it has already seen (section 3.3).
    var requestCounter = 0
    /// Started when the TV showed the pairing prompt; nil while it shows none.
    var prompt: Stopwatch?

    public init(device: TVDevice, dependencies: AdapterDependencies, timing: LGTiming = .standard) {
        self.device = device
        self.dependencies = dependencies
        self.timing = timing
        broadcaster = StateBroadcaster(ControllerState())
    }

    deinit {
        guard let link else { return }
        link.keepAlive?.stop()
        link.receiveTask?.cancel()
        link.pointerTask?.cancel()
        link.replies.failAll(.cancelled)
        let connection = link.connection
        let pointer = link.pointer
        Task {
            await pointer?.close()
            await connection.close()
        }
    }

    public func stateUpdates() -> AsyncStream<ControllerState> {
        broadcaster.stream()
    }

    /// Connects, pairing first through `pairing` when the TV has no key for us. Throws
    /// `TVError.pairingRequired` instead of prompting on the TV when `pairing` is nil.
    public func connect(pairing: (any PairingInteraction)?) async throws {
        if state.connection == .connected, link != nil {
            return
        }
        epoch &+= 1
        let ticket = epoch
        await tearDown()
        state = ControllerState(connection: .connecting)
        do {
            try await establish(pairing: pairing, ticket: ticket)
        } catch {
            guard ticket == epoch else {
                throw TVError.cancelled
            }
            let failure = TVError(mapping: error)
            await tearDown()
            if ticket == epoch {
                state = ControllerState(connection: failure == .cancelled ? .disconnected : .failed(failure))
            }
            throw failure
        }
    }

    public func disconnect() async {
        epoch &+= 1
        let ticket = epoch
        await tearDown()
        if ticket == epoch {
            state = ControllerState(connection: .disconnected)
        }
    }

    public func perform(_ command: Command) async throws {
        try requireConnection()
        do {
            try await execute(command)
        } catch {
            throw TVError(mapping: error)
        }
    }

    /// The launch points, kept current by the subscription.
    public func apps() async throws -> [TVApp] {
        try requireConnection()
        if let apps = link?.apps {
            return apps
        }
        let payload = try await query(LGURI.listLaunchPoints, timeout: timing.queryTimeout)
        guard let apps = LGLaunchPoints.apps(from: payload, tvHost: device.host) else {
            throw TVError.protocolViolation("No launch points")
        }
        link?.apps = apps
        refresh()
        return apps
    }

    /// The external inputs, kept current by the subscription.
    public func inputs() async throws -> [TVInput] {
        try requireConnection()
        if let inputs = link?.inputs {
            return inputs.map(\.input)
        }
        let payload = try await query(LGURI.getExternalInputList, timeout: timing.queryTimeout)
        guard let inputs = LGInputs.devices(from: payload) else {
            throw TVError.protocolViolation("No inputs")
        }
        link?.inputs = inputs
        refresh()
        return inputs.map(\.input)
    }

    /// The channel list, only while Live TV is in front: on a TV without tuned channels the
    /// request closes the socket (docs/protocols/lg.md section 7.3).
    public func channels() async throws -> [TVChannel] {
        try requireConnection()
        guard state.capabilities.contains(.channelList) else {
            throw TVError.unsupported
        }
        let payload = try await query(LGURI.getChannelList, timeout: timing.queryTimeout)
        guard let channels = LGChannels.channels(from: payload) else {
            throw TVError.protocolViolation("No channel list")
        }
        return channels
    }

    /// `device` with what the TV reported while connecting: its model, a Wake-on-LAN address and
    /// the capabilities. The session manager wakes a TV that closed the socket with
    /// `device.macAddress` alone, so one address is chosen: the wired one first, as `getinfo` lists
    /// them, and an address chosen before stays while the TV still reports it.
    public func refreshedDevice() -> TVDevice? {
        guard let link else { return nil }
        var updated = device
        updated.model = link.model ?? updated.model
        let chosen = updated.macAddress.flatMap { link.macAddresses.contains($0) ? $0 : nil }
        updated.macAddress = chosen ?? link.macAddresses.first ?? updated.macAddress
        if state.connection == .connected {
            updated.capabilities = state.capabilities
        }
        return updated == device ? nil : updated
    }

    func requireConnection() throws {
        guard link != nil, state.connection == .connected else {
            throw TVError.unreachable
        }
    }

    func checkTicket(_ ticket: Int) throws {
        guard ticket == epoch else {
            throw TVError.cancelled
        }
    }

    /// A new request id.
    func nextRequestID() -> String {
        requestCounter += 1
        return String(requestCounter)
    }

    /// Closes the sockets of the current link and fails every request still waiting.
    func tearDown() async {
        guard let current = link else { return }
        link = nil
        current.keepAlive?.stop()
        current.receiveTask?.cancel()
        current.pointerTask?.cancel()
        current.replies.failAll(.unreachable)
        if let pointer = current.pointer {
            await pointer.close()
        }
        await current.connection.close()
    }

    /// The state the current link describes.
    func snapshot(_ connection: ConnectionState) -> ControllerState {
        guard let link else {
            return ControllerState(connection: connection)
        }
        let capabilities = LGCapabilities.capabilities(of: link, device: device)
        return ControllerState(
            connection: connection,
            capabilities: capabilities,
            supportedKeys: LGCapabilities.keys(of: link, capabilities: capabilities),
            holdableKeys: [],
            volume: link.volume.map { VolumeState(level: $0.level, isMuted: $0.isMuted) },
            foregroundAppID: link.foregroundAppID,
            currentInputID: LGInputs.current(in: link.inputs, foregroundAppID: link.foregroundAppID),
            isTextInputFocused: link.isTextInputFocused
        )
    }

    /// Publishes what the TV reported, once connected; while connecting it waits in the link.
    func refresh() {
        guard state.connection == .connected else { return }
        state = snapshot(.connected)
    }
}
