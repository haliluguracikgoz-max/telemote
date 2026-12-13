import Foundation
import ProtocolSupport
import RemoteCore
import Synchronization
import Testing
import Transport
import TransportTesting

@testable import AndroidTVRemote

/// The labels the controller asked `clientIdentities` for.
final class IdentityRequests: Sendable {
    private let labels = Mutex<[String]>([])

    var all: [String] { labels.withLock { $0 } }

    func record(_ label: String) {
        labels.withLock { $0.append(label) }
    }
}

/// A controller wired to a `FakeAndroidTV`, an in-memory credential store and a manual clock.
struct ControllerHarness {
    let tv: FakeAndroidTV
    let clock: ManualClock
    let identityRequests: IdentityRequests
    let identities: FakeClientIdentityProvider
    let device: TVDevice
    let store: InMemoryCredentialStore
    let dependencies: AdapterDependencies
    let controller: AndroidTVRemoteController

    static let pin = Data(repeating: 0x5A, count: 32)
    static let paired = DeviceCredentials(pinnedCertificateSHA256: pin, extras: [CredentialKey.pairing: "polo-v2"])

    init(_ script: FakeAndroidTV.Script = FakeAndroidTV.Script(), credentials: DeviceCredentials? = nil) throws {
        let vector = try AndroidTVFixtures.vector("telemote_client__shield_style_tv")
        let tv = try FakeAndroidTV(vector: vector, script: script)
        let device = TVDevice(tvProtocol: .androidTVRemote, name: "Living room TV", host: "192.168.1.20", port: 6_466)
        let store = InMemoryCredentialStore(credentials.map { [device.id: $0] } ?? [:])
        let clientCertificate = try vector.clientCertificate
        let clock = ManualClock()
        let identityRequests = IdentityRequests()
        let identities = FakeClientIdentityProvider { label, _ in
            identityRequests.record(label)
            return FakeClientIdentity(certificateDER: clientCertificate)
        }
        let dependencies = AdapterDependencies(
            webSockets: FakeWebSocketConnector { _ in throw TransportError.unsupportedOnThisPlatform },
            http: FakeHTTPClient { _ in throw TransportError.unsupportedOnThisPlatform },
            streams: FakeStreamConnector { request in try await tv.connect(request) },
            datagrams: FakeDatagramSender(),
            clientIdentities: identities,
            credentials: store,
            clientName: "Telemote",
            clock: clock
        )
        self.tv = tv
        self.clock = clock
        self.identityRequests = identityRequests
        self.identities = identities
        self.device = device
        self.store = store
        self.dependencies = dependencies
        controller = AndroidTVRemoteController(device: device, dependencies: dependencies)
    }

    var connection: ConnectionState {
        get async { await controller.state.connection }
    }

    func storedCredentials() async throws -> DeviceCredentials? {
        try await store.credentials(for: device.id)
    }

    func control() throws -> FakeStreamConnection {
        try #require(tv.controlConnections.last)
    }
}
