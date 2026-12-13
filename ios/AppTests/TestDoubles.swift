import Foundation
import ProtocolSupport
import RemoteCore
import Synchronization
import Transport

/// Records every datagram; fails the sends whose port is in `failingPorts`.
final class RecordingDatagramSender: DatagramSending {
    struct Datagram: Hashable {
        var payload: Data
        var host: String
        var port: UInt16
    }

    let failingPorts: Set<UInt16>
    private let storage = Mutex<[Datagram]>([])

    init(failingPorts: Set<UInt16> = []) {
        self.failingPorts = failingPorts
    }

    var sent: [Datagram] { storage.withLock { $0 } }

    func send(_ payload: Data, to host: String, port: UInt16) async throws {
        if failingPorts.contains(port) {
            throw TransportError.connectionFailed
        }
        storage.withLock { $0.append(Datagram(payload: payload, host: host, port: port)) }
    }
}

/// A transport for tests that never open a connection: every call fails.
struct UnusedTransport: WebSocketConnecting, HTTPClient, StreamConnecting, DatagramSending, ClientIdentityProviding {
    func connect(_ request: WebSocketRequest) async throws -> any WebSocketConnection {
        throw TransportError.unsupportedOnThisPlatform
    }

    func send(_ request: HTTPRequest) async throws -> HTTPResponse {
        throw TransportError.unsupportedOnThisPlatform
    }

    func connect(_ request: StreamRequest) async throws -> any StreamConnection {
        throw TransportError.unsupportedOnThisPlatform
    }

    func send(_ payload: Data, to host: String, port: UInt16) async throws {
        throw TransportError.unsupportedOnThisPlatform
    }

    func identity(label: String, commonName: String) async throws -> any ClientIdentity {
        throw TransportError.unsupportedOnThisPlatform
    }

    func deleteIdentity(label: String) async throws {
        throw TransportError.unsupportedOnThisPlatform
    }
}

/// Records which client identities were deleted; creating one fails (these tests never connect).
actor RecordingClientIdentities: ClientIdentityProviding {
    private(set) var deletedLabels: [String] = []

    func identity(label: String, commonName: String) async throws -> any ClientIdentity {
        throw TransportError.unsupportedOnThisPlatform
    }

    func deleteIdentity(label: String) async throws {
        deletedLabels.append(label)
    }
}

extension AdapterDependencies {
    /// Dependencies whose transports always fail, for factory tests.
    static var unused: AdapterDependencies {
        let transport = UnusedTransport()
        return AdapterDependencies(
            webSockets: transport,
            http: transport,
            streams: transport,
            datagrams: transport,
            clientIdentities: transport,
            credentials: InMemoryCredentialStore(),
            clientName: "Telemote (Test)"
        )
    }
}

/// A controller that only remembers which device it was made for.
actor FakeController: TVController {
    nonisolated let device: TVDevice
    private(set) var state = ControllerState()

    init(device: TVDevice) {
        self.device = device
    }

    func stateUpdates() -> AsyncStream<ControllerState> {
        let current = state
        return AsyncStream { continuation in
            continuation.yield(current)
            continuation.finish()
        }
    }

    func connect(pairing: (any PairingInteraction)?) async throws {}

    func disconnect() async {}

    func perform(_ command: Command) async throws {}
}

enum FakeSamsungAdapter: TVAdapter {
    static let tvProtocol = TVProtocol.samsungTizen

    static func makeController(for device: TVDevice, dependencies: AdapterDependencies) -> any TVController {
        FakeController(device: device)
    }
}

enum FakeDemoAdapter: TVAdapter {
    static let tvProtocol = TVProtocol.demo

    static func makeController(for device: TVDevice, dependencies: AdapterDependencies) -> any TVController {
        FakeController(device: device)
    }
}
