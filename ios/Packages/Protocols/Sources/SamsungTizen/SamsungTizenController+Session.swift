import Foundation
import ProtocolSupport
import RemoteCore
import Transport

// The open channel: reading it, TV events, liveness, sending and the published state.
extension SamsungTizenController {
    // MARK: Reading

    /// The only consumer of `connection.messages`; it hands each message to the actor in order.
    func makeReader(_ connection: any WebSocketConnection, generation: Int) -> Task<Void, Never> {
        Task { [weak self] in
            do {
                for try await message in connection.messages {
                    guard let self else { return }
                    await self.receive(message, generation: generation)
                }
                await self?.channelEnded(generation: generation, error: nil)
            } catch {
                await self?.channelEnded(generation: generation, error: TVError(mapping: error))
            }
        }
    }

    private func receive(_ message: WebSocketMessage, generation: Int) {
        guard var current = session, current.generation == generation else { return }
        guard case .handshaking(var handshake) = current.phase else {
            handleEvent(message)
            return
        }
        let outcome = handshake.receive(message)
        current.phase = .handshaking(handshake)
        if let touchEnabled = handshake.touchEnabled {
            current.isTouchEnabled = touchEnabled
        }
        if case .connected = outcome {
            current.phase = .connected
        }
        session = current
        if let outcome {
            handshakeSignals?.yield(.finished(outcome))
        }
    }

    /// An event after `ms.channel.connect`. Malformed and oversized messages are dropped (docs §8).
    private func handleEvent(_ message: WebSocketMessage) {
        guard case .text(let text) = message, let event = try? SamsungEvent.decode(text) else { return }
        switch event {
        case .error(let reason):
            // A pre-Tizen set that slipped past the info check; other errors keep the session.
            if reason?.contains("ms.remote.control") == true {
                endSession(.failed(.unsupported))
            }
        case .installedApps(let apps):
            installedApps = apps
            replies.resolve(SamsungEvent.installedAppsEvent, with: event)
            publishConnected()
        case .invalidInstalledApps:
            replies.resolve(SamsungEvent.installedAppsEvent, with: event)
        case .launchResult:
            replies.resolve(SamsungEvent.launchEvent, with: event)
        case .textInputStarted, .textInputUpdated, .textInputEnded:
            handleTextEvent(event)
        case .touchEnabled, .touchDisabled:
            session?.isTouchEnabled = event == .touchEnabled
            publishConnected()
        case .appsChanged:
            guard let generation = session?.generation else { return }
            Task { [weak self] in
                try? await self?.send(SamsungMessages.installedAppsRequest(), generation: generation)
            }
        case .connected, .unauthorized, .pairingTimedOut, .ignored:
            break
        }
    }

    private func handleTextEvent(_ event: SamsungEvent) {
        guard var current = session else { return }
        switch event {
        case .textInputStarted:
            current.isTextFocused = true
            current.text = ""
            current.announcedText = false
        case .textInputUpdated(let text):
            current.text = text
        default:
            current.isTextFocused = false
            current.text = ""
        }
        session = current
        publishConnected()
    }

    /// The socket closed (`error` nil) or failed.
    func channelEnded(generation: Int, error: TVError?) {
        guard let current = session, current.generation == generation else { return }
        guard current.isConnected else {
            handshakeSignals?.yield(.closed(error))
            return
        }
        // After a power-off we sent, the TV is off: the session manager must not reconnect.
        endSession(current.expectsPowerOff ? .asleep : .disconnected)
    }

    // MARK: Liveness

    /// There is no silence watchdog (the TV may send nothing for minutes, #21): a dead socket ends
    /// through TCP keep-alive (about 25 s) or a failed send. A TV switched off with its own remote
    /// may keep the socket open in network standby: sets that report `PowerState` are asked every
    /// `SamsungTiming.standbyPoll`.
    func startStandbyWatch(generation: Int) {
        standbyTask?.cancel()
        standbyTask = nil
        guard session?.info.powerState != nil else { return }
        let clock = dependencies.clock
        standbyTask = Task { [weak self] in
            while true {
                do {
                    try await clock.sleep(for: SamsungTiming.standbyPoll)
                } catch {
                    return
                }
                guard let self, await self.isAwake(generation: generation) else { return }
            }
        }
    }

    /// False once the session ended, or when the TV reports standby (the session then ends as
    /// `.asleep`). An unanswered request proves nothing: the socket decides.
    private func isAwake(generation: Int) async -> Bool {
        guard session?.generation == generation else { return false }
        guard let info = try? await fetchDeviceInfo(attempts: 1) else { return true }
        guard let current = session, current.generation == generation else { return false }
        // A session opened for power on starts in standby; only a switch to standby counts.
        guard info.powerState == .standby, current.info.powerState != .standby else { return true }
        mutateSession(generation) { $0.expectsPowerOff = true }
        channelEnded(generation: generation, error: nil)
        return false
    }

    // MARK: Teardown

    /// Forgets the current session and returns its socket for the caller to close. Late messages
    /// from that socket no longer match a session and are dropped.
    func detachSession() -> (any WebSocketConnection)? {
        guard let current = session else { return nil }
        session = nil
        readerTask?.cancel()
        readerTask = nil
        holdTask?.cancel()
        holdTask = nil
        standbyTask?.cancel()
        standbyTask = nil
        handshakeSignals?.finish()
        handshakeSignals = nil
        replies.failAll(.unreachable)
        return current.connection
    }

    func endSession(_ connection: ConnectionState) {
        let closing = detachSession()
        publishDisconnected(connection)
        if let closing {
            Task { await closing.close() }
        }
    }

    // MARK: Sending

    func connectedSession() throws(TVError) -> SamsungSession {
        guard let current = session, current.isConnected else { throw .unreachable }
        return current
    }

    func send(_ frame: String, generation: Int) async throws(TVError) {
        guard let current = session, current.generation == generation else { throw .unreachable }
        try await send(frame, on: current)
    }

    /// Sends one text frame. A failed send means the socket is gone: the session ends.
    func send(_ frame: String, on current: SamsungSession) async throws(TVError) {
        do {
            try await current.connection.send(.text(frame))
        } catch {
            let failure = TVError(mapping: error)
            if failure != .cancelled {
                channelEnded(generation: current.generation, error: failure)
            }
            throw failure
        }
    }

    func mutateSession(_ generation: Int, _ change: (inout SamsungSession) -> Void) {
        guard var current = session, current.generation == generation else { return }
        change(&current)
        session = current
    }

    func pause(_ duration: Duration) async throws(TVError) {
        let clock = dependencies.clock
        do {
            try await clock.sleep(for: duration)
        } catch {
            throw .cancelled
        }
    }

    // MARK: State

    func update(_ change: (inout ControllerState) -> Void) {
        var next = state
        change(&next)
        state = next
    }

    /// Publishes what the connected TV supports right now.
    func publishConnected() {
        guard let current = session, current.isConnected else { return }
        var capabilities = Self.baseCapabilities
        if wakeOnLANAddress != nil {
            capabilities.insert(.powerOn)
        }
        if current.isTouchEnabled {
            capabilities.insert(.pointer)
        }
        if installedApps != nil {
            capabilities.insert(.appList)
        }
        update {
            $0.connection = .connected
            $0.capabilities = capabilities
            $0.supportedKeys = SamsungKeys.supported
            $0.holdableKeys = SamsungKeys.supported
            $0.isTextInputFocused = current.isTextFocused
        }
    }

    /// Without a connection only power on (Wake-on-LAN) remains.
    func publishDisconnected(_ connection: ConnectionState) {
        state = ControllerState(connection: connection, capabilities: wakeOnLANAddress == nil ? [] : [.powerOn])
    }
}
