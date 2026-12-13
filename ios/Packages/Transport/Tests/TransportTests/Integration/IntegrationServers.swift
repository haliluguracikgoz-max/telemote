#if canImport(Network) && os(macOS)
import Darwin
import Foundation
import Network
import Security
import Testing
import TransportTesting

@testable import Transport

/// An in-process WebSocket or TCP server on NWListener (loopback) that echoes what it receives.
/// With an identity it speaks TLS; it can require and record a client certificate.
final class EchoServer: @unchecked Sendable {
    // @unchecked: NWListener and NWConnection are thread-safe; mutable state is lock-protected.
    enum Kind {
        case webSocket
        case stream
    }

    struct Configuration {
        var kind: Kind
        var identity: SecIdentity?
        var requiresClientCertificate = false
        /// Accept and keep connections, but never answer (pings are still answered).
        var silent = false
    }

    let requestHeaders: Locked<[String: String]>
    let clientCertificates: Locked<[Data]>
    /// What the server side saw, for failure messages: accepted connections, how they ended, and
    /// verify blocks whose metadata had no peer chain.
    let events: Locked<[String]>
    private let configuration: Configuration
    private let listener: NWListener
    private let queue: DispatchQueue
    private let connections = Locked<[NWConnection]>([])
    private let created = ContinuousClock.now

    init(_ configuration: Configuration) throws {
        let queue = DispatchQueue(label: "app.telemote.tests.echo")
        let headers = Locked<[String: String]>([:])
        let certificates = Locked<[Data]>([])
        let events = Locked<[String]>([])
        let parameters = NWParameters(
            tls: try Self.tlsOptions(configuration, queue: queue, record: certificates, events: events)
        )
        if configuration.kind == .webSocket {
            let webSocket = NWProtocolWebSocket.Options()
            webSocket.autoReplyPing = true
            webSocket.setClientRequestHandler(queue) { _, additionalHeaders in
                var recorded: [String: String] = [:]
                for header in additionalHeaders {
                    recorded[header.name.lowercased()] = header.value
                }
                headers.set(recorded)
                return NWProtocolWebSocket.Response(status: .accept, subprotocol: nil)
            }
            parameters.defaultProtocolStack.applicationProtocols.insert(webSocket, at: 0)
        }
        self.configuration = configuration
        self.queue = queue
        requestHeaders = headers
        clientCertificates = certificates
        self.events = events
        listener = try NWListener(using: parameters, on: .any)
    }

    var port: UInt16 { listener.port?.rawValue ?? 0 }

    func start() async throws {
        let ready = OneShot<Void>()
        listener.stateUpdateHandler = { state in
            switch state {
            case .ready:
                ready.resolve(.success(()))
            case .failed(let error):
                ready.resolve(.failure(error))
            case .cancelled:
                ready.resolve(.failure(TransportError.closed))
            default:
                break
            }
        }
        listener.newConnectionHandler = { [weak self] connection in
            self?.accept(connection)
        }
        listener.start(queue: queue)
        try await ready.value()
    }

    func stop() {
        listener.cancel()
        for connection in connections.value {
            connection.cancel()
        }
    }

    /// Runs `body`; when it throws, records what the server saw, so a failed connection shows why.
    func reportingEvents<T>(
        sourceLocation: SourceLocation = #_sourceLocation,
        _ body: () async throws -> T
    ) async throws -> T {
        do {
            return try await body()
        } catch {
            Issue.record("\(error); the server saw \(events.value)", sourceLocation: sourceLocation)
            throw error
        }
    }

    /// Pings the first client; true when its pong arrives.
    func pingFirstClient() async -> Bool {
        guard let connection = connections.value.first else { return false }
        let answered = OneShot<Bool>()
        let metadata = NWProtocolWebSocket.Metadata(opcode: .ping)
        metadata.setPongHandler(queue) { error in
            answered.resolve(.success(error == nil))
        }
        let context = NWConnection.ContentContext(identifier: "ping", metadata: [metadata])
        connection.send(content: Data("tv".utf8), contentContext: context, isComplete: true, completion: .idempotent)
        return (try? await answered.value()) ?? false
    }

    /// Records `event` with the milliseconds since the server was created.
    private func note(_ event: String) {
        let elapsed = Int(created.duration(to: .now) / .milliseconds(1))
        events.withLock { $0.append("\(elapsed) ms \(event)") }
    }

    private func accept(_ connection: NWConnection) {
        connections.withLock { $0.append(connection) }
        note("accepted")
        connection.stateUpdateHandler = { [weak self, weak connection] state in
            switch state {
            case .ready:
                self?.note("ready")
            case .waiting(let error), .failed(let error):
                // Cancelled at once, so the client sees the end instead of waiting for its timeout.
                self?.note("\(error)")
                connection?.cancel()
            case .cancelled:
                self?.note("cancelled")
            default:
                break
            }
        }
        connection.start(queue: queue)
        switch configuration.kind {
        case .webSocket:
            receiveMessage(on: connection)
        case .stream:
            receiveBytes(on: connection)
        }
    }

    private func receiveMessage(on connection: NWConnection) {
        connection.receiveMessage { [weak self] content, context, isComplete, error in
            guard let self else { return }
            if let error {
                note("receive failed: \(error)")
                return
            }
            let metadata =
                context?.protocolMetadata(definition: NWProtocolWebSocket.definition) as? NWProtocolWebSocket.Metadata
            switch metadata?.opcode {
            case .text, .binary:
                if !configuration.silent, let opcode = metadata?.opcode {
                    let reply = NWProtocolWebSocket.Metadata(opcode: opcode)
                    let echo = NWConnection.ContentContext(identifier: "echo", metadata: [reply])
                    connection.send(content: content, contentContext: echo, isComplete: true, completion: .idempotent)
                }
            case .close, nil:
                let frame = metadata.map { "a \($0.opcode) frame" } ?? "no WebSocket frame"
                note("received \(frame) (complete: \(isComplete)), closing")
                connection.cancel()
                return
            default:
                break
            }
            receiveMessage(on: connection)
        }
    }

    private func receiveBytes(on connection: NWConnection) {
        connection.receive(
            minimumIncompleteLength: 1,
            maximumLength: 65_536
        ) { [weak self] content, _, isComplete, error in
            guard let self, error == nil else { return }
            if let content, !content.isEmpty, !configuration.silent {
                connection.send(content: content, completion: .idempotent)
            }
            if isComplete {
                connection.cancel()
            } else {
                receiveBytes(on: connection)
            }
        }
    }

    private static func tlsOptions(
        _ configuration: Configuration,
        queue: DispatchQueue,
        record: Locked<[Data]>,
        events: Locked<[String]>
    ) throws -> NWProtocolTLS.Options? {
        guard let identity = configuration.identity else { return nil }
        let options = NWProtocolTLS.Options()
        guard let secIdentity = sec_identity_create(identity) else { throw TransportError.tlsHandshakeFailed }
        sec_protocol_options_set_local_identity(options.securityProtocolOptions, secIdentity)
        if configuration.requiresClientCertificate {
            sec_protocol_options_set_peer_authentication_required(options.securityProtocolOptions, true)
            sec_protocol_options_set_verify_block(
                options.securityProtocolOptions,
                { metadata, trust, complete in
                    if PeerCertificates.leafDER(in: metadata) == nil {
                        events.withLock { $0.append("verify: no peer chain in the metadata") }
                    }
                    if let leaf = PeerCertificates.leafDER(metadata: metadata, trust: trust) {
                        record.withLock { $0.append(leaf) }
                    }
                    complete(true)
                },
                queue
            )
        }
        return options
    }
}

/// Receives UDP datagrams on a loopback port.
final class DatagramSink: @unchecked Sendable {
    // @unchecked: NWListener is thread-safe; the received payloads are lock-protected.
    let received = Locked<[Data]>([])
    private let listener: NWListener
    private let queue = DispatchQueue(label: "app.telemote.tests.udp")

    init() throws {
        listener = try NWListener(using: .udp, on: .any)
    }

    var port: UInt16 { listener.port?.rawValue ?? 0 }

    func start() async throws {
        let ready = OneShot<Void>()
        listener.stateUpdateHandler = { state in
            if case .ready = state {
                ready.resolve(.success(()))
            } else if case .failed(let error) = state {
                ready.resolve(.failure(error))
            }
        }
        listener.newConnectionHandler = { [weak self] connection in
            guard let self else { return }
            connection.start(queue: queue)
            receive(on: connection)
        }
        listener.start(queue: queue)
        try await ready.value()
    }

    func stop() {
        listener.cancel()
    }

    private func receive(on connection: NWConnection) {
        connection.receiveMessage { [weak self] content, _, _, error in
            guard let self, error == nil else { return }
            if let content {
                received.withLock { $0.append(content) }
            }
            receive(on: connection)
        }
    }
}

/// A loopback TCP port that refuses connections: a socket is bound to it but never listens, so a
/// connection gets a reset, and no other server can take the port until `close`. (A port freed by a
/// stopped server can go to a parallel test's listener at once.)
enum RefusingPort {
    static func open() throws -> (descriptor: Int32, port: UInt16) {
        let descriptor = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP)
        guard descriptor >= 0 else { throw POSIXError(.EBADF) }
        var address = sockaddr_in()
        address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        address.sin_family = sa_family_t(AF_INET)
        address.sin_addr = in_addr(s_addr: UInt32(0x7F00_0001).bigEndian)
        var length = socklen_t(MemoryLayout<sockaddr_in>.size)
        let named = withUnsafeMutablePointer(to: &address) { pointer in
            pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { socketAddress -> Bool in
                guard bind(descriptor, socketAddress, length) == 0 else { return false }
                return getsockname(descriptor, socketAddress, &length) == 0
            }
        }
        guard named else {
            close(descriptor)
            throw POSIXError(.EADDRNOTAVAIL)
        }
        return (descriptor, UInt16(bigEndian: address.sin_port))
    }

    static func close(_ descriptor: Int32) {
        _ = Darwin.close(descriptor)
    }
}

/// Runs a blocking call on a dispatch queue; nil when it has not returned within `limit` (the
/// call then keeps its thread until it returns).
func blockingCall<T: Sendable>(within limit: Duration, _ body: @escaping @Sendable () -> T) async -> T? {
    let result = OneShot<T?>()
    DispatchQueue.global().async {
        result.resolve(.success(body()))
    }
    let timer = Task {
        try? await Task.sleep(for: limit)
        result.resolve(.success(nil))
    }
    defer { timer.cancel() }
    guard let outcome = try? await result.value() else { return nil }
    return outcome
}

/// Keychain identities for the tests, in the macOS file-based keychain.
enum TestIdentities {
    static let provider = KeychainClientIdentityProvider(
        accessGroup: nil,
        labelPrefix: "app.telemote.transport-tests.",
        usesDataProtectionKeychain: false
    )

    /// A fresh identity under `label`.
    static func make(_ label: String) async throws -> KeychainClientIdentity {
        try await provider.deleteIdentity(label: label)
        let identity = try await provider.identity(label: label, commonName: "Telemote test \(label)")
        guard let keychainIdentity = identity as? KeychainClientIdentity else {
            throw TransportError.tlsHandshakeFailed
        }
        return keychainIdentity
    }

    static func remove(_ labels: String..., sourceLocation: SourceLocation = #_sourceLocation) async {
        for label in labels {
            do {
                try await provider.deleteIdentity(label: label)
            } catch {
                Issue.record("deleting \(label): \(error)", sourceLocation: sourceLocation)
            }
        }
    }
}

/// A Node mock TV from `tools/mock-tvs`, started for one test and stopped with SIGTERM.
final class MockTVProcess: @unchecked Sendable {
    // @unchecked: Process is only touched from the test task that owns this object.
    private let process = Process()
    private let input = Pipe()
    private let output = Pipe()

    /// Whether `node` (>= 22) can be started.
    static let nodeAvailable: Bool = {
        let probe = Process()
        probe.executableURL = URL(fileURLWithPath: "/usr/bin/env")
        probe.arguments = ["node", "--version"]
        probe.standardOutput = Pipe()
        probe.standardError = Pipe()
        do {
            try probe.run()
        } catch {
            return false
        }
        probe.waitUntilExit()
        return probe.terminationStatus == 0
    }()

    /// Starts `node <script> <arguments>` and returns the first stdout line that contains `marker`.
    func start(script: String, arguments: [String], marker: String) async throws -> String {
        process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
        process.arguments = ["node", Fixtures.url(script).path] + arguments
        process.standardInput = input
        process.standardOutput = output
        process.standardError = FileHandle.nullDevice
        try process.run()
        for try await line in output.fileHandleForReading.bytes.lines where line.contains(marker) {
            return line
        }
        throw TransportError.connectionFailed
    }

    func stop() {
        if process.isRunning {
            process.terminate()
            process.waitUntilExit()
        }
    }
}

/// Reads a WebSocket's messages in the background, so that a test can tell how and when the
/// connection ended while it was quiet.
final class MessageWatcher: Sendable {
    /// How the stream ended, and how long after the watcher started; nil while it is open.
    let ending = Locked<String?>(nil)
    private let firstText = OneShot<String>()
    private let reader = Locked<Task<Void, Never>?>(nil)

    init(_ connection: any WebSocketConnection) {
        let ending = self.ending
        let firstText = self.firstText
        let clock = ContinuousClock()
        let start = clock.now
        let task = Task {
            do {
                for try await message in connection.messages {
                    if case .text(let text) = message {
                        firstText.resolve(.success(text))
                    }
                }
                ending.set("finished after \(start.duration(to: clock.now))")
                firstText.resolve(.failure(TransportError.closed))
            } catch {
                ending.set("failed with \(error) after \(start.duration(to: clock.now))")
                firstText.resolve(.failure(error))
            }
        }
        reader.set(task)
    }

    deinit {
        reader.value?.cancel()
    }

    /// The first text message; throws when the stream ends before one arrives. Call it once.
    func text() async throws -> String {
        try await firstText.value()
    }

    /// How the stream ended, waiting up to `limit` for the reader to see the end.
    func ended(within limit: Duration) async -> String? {
        let deadline = ContinuousClock.now.advanced(by: limit)
        while ContinuousClock.now < deadline {
            if let ending = ending.value {
                return ending
            }
            try? await Task.sleep(for: .milliseconds(20))
        }
        return ending.value
    }
}
#endif
