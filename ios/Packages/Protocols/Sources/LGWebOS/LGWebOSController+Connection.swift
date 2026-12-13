import Foundation
import ProtocolSupport
import RemoteCore
import Transport

/// Signals inside the handshake.
enum LGHandshakeError: Error {
    /// `400 prevent registering your device with TV`: the TV is still booting.
    case booting
    /// The TV answered the stored key with `401` while the user pairs: pair again without it.
    case keyRefusedWhilePairing
}

extension LGWebOSController {
    /// Opens the main socket and registers, again while the TV boots, then starts the services.
    func establish(pairing: (any PairingInteraction)?, ticket: Int) async throws {
        let credentials = try await dependencies.credentials.credentials(for: device.id) ?? DeviceCredentials()
        try checkTicket(ticket)
        if pairing == nil, credentials.extras[LGCredentialKey.keyRefused] != nil {
            // The TV refused the stored key: only the user's pairing registers again (issue #21).
            throw TVError.pairingRequired
        }
        var retries = 0
        var skipStoredKey = false
        while true {
            try await openMainSocket(credentials: credentials, ticket: ticket)
            do {
                try await handshake(pairing: pairing, skipStoredKey: skipStoredKey, ticket: ticket)
                break
            } catch LGHandshakeError.keyRefusedWhilePairing {
                // The refused key stays stored until the new pairing replaces it (issue #21).
                skipStoredKey = true
                await tearDown()
            } catch LGHandshakeError.booting {
                guard retries < timing.bootRetries else {
                    throw TVError.connectionRefused
                }
                retries += 1
                await tearDown()
                let clock = dependencies.clock
                try await clock.sleep(for: timing.bootRetryDelay)
                try checkTicket(ticket)
            }
        }
        try checkTicket(ticket)
        await startServices(ticket: ticket)
        try checkTicket(ticket)
        guard link != nil else {
            throw TVError.unreachable
        }
        state = snapshot(.connected)
    }

    // MARK: - Main socket

    /// Opens the main socket: wss on 3001 first; ws on 3000 only for a TV never seen on wss, and
    /// only when 3001 did not answer at all (never after a certificate problem).
    func openMainSocket(credentials: DeviceCredentials, ticket: Int) async throws {
        // Only addresses on the local network: TOFU and the client key never go anywhere else.
        guard HostAddress.isPrivateLiteral(device.host) else {
            throw TVError.untrustedHost
        }
        let trust = ServerTrust.trustOnFirstUse(pinnedSHA256: credentials.pinnedCertificateSHA256)
        do {
            let endpoint = LGEndpoint(usesTLS: true, port: securePort)
            try await open(endpoint, trust: trust, credentials: credentials, ticket: ticket)
        } catch {
            let failure = TVError(mapping: error)
            guard Self.mayFallBackToPlain(after: failure, credentials: credentials) else {
                throw failure
            }
            let endpoint = LGEndpoint(usesTLS: false, port: LGWebOSAdapter.plainPort)
            try await open(endpoint, trust: .system, credentials: credentials, ticket: ticket)
        }
    }

    static func mayFallBackToPlain(after failure: TVError, credentials: DeviceCredentials) -> Bool {
        guard credentials.pinnedCertificateSHA256 == nil,
            credentials.extras[LGCredentialKey.transport] != "wss"
        else { return false }
        switch failure {
        case .connectionRefused, .unreachable, .timedOut:
            return true
        default:
            return false
        }
    }

    /// 3001, or the port discovery found (3000 is the plain port, never TLS).
    var securePort: Int {
        guard let port = device.port, port != LGWebOSAdapter.plainPort else {
            return LGWebOSAdapter.securePort
        }
        return port
    }

    private func open(
        _ endpoint: LGEndpoint,
        trust: ServerTrust,
        credentials: DeviceCredentials,
        ticket: Int
    ) async throws {
        let scheme = endpoint.usesTLS ? "wss" : "ws"
        guard let url = EndpointURL.make(scheme: scheme, host: device.host, port: endpoint.port, path: "/") else {
            throw TVError.unreachable
        }
        // No Origin header: webOS 26 closes connections from on-TV web apps with 1008 (section 3.3).
        let request = WebSocketRequest(url: url, trust: trust, connectTimeout: timing.connectTimeout)
        let connection = try await dependencies.webSockets.connect(request)
        guard ticket == epoch else {
            await connection.close()
            throw TVError.cancelled
        }
        linkCounter += 1
        var opened = LGLink(id: linkCounter, connection: connection, endpoint: endpoint, clock: dependencies.clock)
        opened.credentials = credentials
        opened.macAddresses = LGCredentialKey.storedMACAddresses(credentials)
        opened.receiveTask = receive(from: connection, link: linkCounter)
        link = opened
    }

    /// Reads the main socket until it closes, then ends the link.
    private func receive(from connection: any WebSocketConnection, link id: Int) -> Task<Void, Never> {
        Task { [weak self] in
            do {
                for try await message in connection.messages {
                    guard let self else {
                        await connection.close()
                        return
                    }
                    await self.handle(message, link: id)
                }
            } catch {
                // A failed socket ends like a closed one.
            }
            await self?.linkEnded(id)
        }
    }

    /// One message from the main socket of link `id`.
    func handle(_ message: WebSocketMessage, link id: Int) async {
        guard let current = link, current.id == id else { return }
        current.keepAlive?.noteActivity()
        // SSAP is JSON text; anything else, and any frame that is not SSAP, is ignored (section 4).
        guard case .text(let text) = message, let inbound = try? SSAPCodec.decode(text) else { return }
        dispatch(inbound, on: current)
    }

    /// Hands a frame to whoever waits for it; subscription frames update the link first.
    func dispatch(_ inbound: SSAPInbound, on current: LGLink) {
        switch inbound {
        case .hello:
            current.replies.resolve(LGLink.helloID, with: inbound)
        case .response(let id, let payload):
            if let subscription = current.subscriptions[id] {
                apply(subscription, payload: payload)
            }
            current.replies.resolve(id, with: inbound)
        case .registered:
            resolve(LGLink.registerID, with: inbound, on: current)
        case .error(let id?, _), .invalid(let id, _):
            resolve(id, with: inbound, on: current)
        case .error(nil, _), .ignored:
            break
        }
    }

    /// Resolves the waiter for `id`; a final frame for the register id also ends registration.
    private func resolve(_ id: String, with inbound: SSAPInbound, on current: LGLink) {
        current.replies.resolve(id, with: inbound)
        if id == LGLink.registerID {
            current.replies.resolve(LGLink.registerResultKey, with: inbound)
        }
    }

    /// The main socket of link `id` closed or went silent. A drop after connecting publishes
    /// `.disconnected`; during a connect, the step that waits fails instead.
    func linkEnded(_ id: Int) async {
        guard link?.id == id else { return }
        let ticket = epoch
        let wasConnected = state.connection == .connected
        await tearDown()
        if wasConnected, ticket == epoch {
            state = ControllerState(connection: .disconnected)
        }
    }

    // MARK: - Requests

    /// Sends `frame` and waits for the reply resolved under `key`.
    func exchange(_ key: String, frame: String, timeout: Duration) async throws -> SSAPInbound {
        guard let replies = link?.replies, let connection = link?.connection else {
            throw TVError.unreachable
        }
        return try await replies.request(key, timeout: timeout) {
            try await connection.send(.text(frame))
        }
    }

    /// Sends a request and waits for its reply.
    func request(_ uri: String, payload: [String: JSONValue] = [:], timeout: Duration) async throws -> SSAPInbound {
        let id = nextRequestID()
        let frame = try SSAPCodec.request(id: id, uri: uri, payload: payload)
        return try await exchange(id, frame: frame, timeout: timeout)
    }

    /// The payload of a successful reply; a failed one throws the matching `TVError`.
    func query(
        _ uri: String,
        payload: [String: JSONValue] = [:],
        timeout: Duration
    ) async throws -> [String: JSONValue] {
        switch try await request(uri, payload: payload, timeout: timeout).outcome {
        case .success(let result):
            return result
        case .failure(let error):
            throw await failure(error)
        }
    }

    /// The error for a failed request. `401 … (not registered)` after the TV accepted our key is no
    /// refusal of it: the link ends like a drop and the key stays. The session manager reconnects,
    /// and `register` then shows whether the TV still knows the key (issue #21).
    func failure(_ error: SSAPError) async -> TVError {
        if error.isNotRegistered, state.connection == .connected, let id = link?.id {
            await linkEnded(id)
        }
        return error.requestFailure
    }
}
