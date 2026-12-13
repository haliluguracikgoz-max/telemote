import Foundation
import ProtocolSupport
import RemoteCore
import Synchronization
import Transport
import TransportTesting

@testable import SamsungTizen

/// A deterministic random number generator (SplitMix64), so fuzz runs are repeatable.
struct SplitMix64: RandomNumberGenerator {
    private var state: UInt64

    init(seed: UInt64) {
        state = seed
    }

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var mixed = state
        mixed = (mixed ^ (mixed >> 30)) &* 0xBF58_476D_1CE4_E5B9
        mixed = (mixed ^ (mixed >> 27)) &* 0x94D0_49BB_1331_11EB
        return mixed ^ (mixed >> 31)
    }
}

/// A value shared between a test and the fakes it configures.
final class Locked<Value: Sendable>: Sendable {
    private let mutex: Mutex<Value>

    init(_ value: Value) {
        mutex = Mutex(value)
    }

    var value: Value {
        mutex.withLock { $0 }
    }

    func update(_ change: (inout Value) -> Void) {
        mutex.withLock { change(&$0) }
    }
}

struct FixtureError: Error, CustomStringConvertible {
    var description: String
}

/// `shared/protocol-fixtures/samsung`.
enum SamsungFixtures {
    static func load(_ name: String) throws -> JSONValue {
        try JSONValue.parse(Fixtures.data("shared/protocol-fixtures/samsung/\(name).json"), limits: .document)
    }

    /// The `json` frames sent by `sender` ("tv" or "app"), in order, as text.
    static func frames(_ fixture: JSONValue, from sender: String) throws -> [String] {
        var result: [String] = []
        for frame in fixture["frames"]?.arrayValue ?? [] {
            guard frame["from"]?.stringValue == sender, let json = frame["json"] else { continue }
            result.append(try json.jsonString())
        }
        return result
    }

    /// The TV frames before the app's first frame (the handshake and what follows it at once).
    static func handshakeFrames(_ fixture: JSONValue) throws -> [String] {
        var result: [String] = []
        for frame in fixture["frames"]?.arrayValue ?? [] {
            if frame["from"]?.stringValue == "app" {
                break
            }
            guard frame["from"]?.stringValue == "tv", let json = frame["json"] else { continue }
            let text = try json.jsonString()
            result += Array(repeating: text, count: frame["repeat"]?.intValue ?? 1)
        }
        return result
    }

    /// The first TV frame of fixture `name` whose event is `event`.
    static func tvFrame(_ name: String, event: String) throws -> String {
        for frame in try frames(load(name), from: "tv") where json(frame)?["event"]?.stringValue == event {
            return frame
        }
        throw FixtureError(description: "no \(event) in \(name)")
    }

    /// The body of the device info answer in a `rest-device-info-*` fixture.
    static func infoBody(_ name: String) throws -> Data {
        guard let body = try load(name)["exchanges"]?[0]?["response"]?["json"] else {
            throw FixtureError(description: "no info body in \(name)")
        }
        return try body.jsonData()
    }

    /// The text of a fuzz case: `text`, or its `generate` recipe expanded (fixtures README,
    /// "Generated cases").
    static func payload(_ fuzzCase: JSONValue) -> String {
        if let text = fuzzCase["text"]?.stringValue {
            return text
        }
        let recipe = fuzzCase["generate"]
        let parts = recipe?["parts"]?.arrayValue ?? []
        var fixedBytes = 0
        for part in parts where part["fill"] != .bool(true) {
            fixedBytes += (part["text"]?.stringValue ?? "").utf8.count * (part["times"]?.intValue ?? 1)
        }
        var result = ""
        for part in parts {
            let text = part["text"]?.stringValue ?? ""
            if part["fill"] == .bool(true), let total = recipe?["totalBytes"]?.intValue, !text.isEmpty {
                result += String(repeating: text, count: max(0, (total - fixedBytes) / text.utf8.count))
            } else {
                result += String(repeating: text, count: part["times"]?.intValue ?? 1)
            }
        }
        return result
    }

    /// Parses JSON text for comparisons that ignore key order and spacing.
    static func json(_ text: String) -> JSONValue? {
        try? JSONValue.parse(text, limits: .document)
    }
}

/// Records what the controller asks of the pairing screen.
actor RecordingPairing: PairingInteraction {
    private(set) var prompts: [PairingPrompt] = []
    private(set) var finishCount = 0

    func show(_ prompt: PairingPrompt) async {
        prompts.append(prompt)
    }

    func requestCode(_ format: CodeFormat, attempt: Int) async throws -> String {
        throw TVError.cancelled
    }

    func finish() async {
        finishCount += 1
    }
}

/// A fake Samsung TV for controller tests: the device info comes from a fixture through the fake
/// HTTP client, every connection attempt gets a new fake socket, time is a `ManualClock` and the
/// credentials live in memory. The default 2017 info has no `PowerState`, so no standby poll
/// sleeps on the clock.
final class SamsungTestTV: Sendable {
    struct Configuration: Sendable {
        /// The device info body; nil when the TV does not answer.
        var info: Data?
        var certificate = SamsungTestTV.certificate
        /// Makes every `wss://` attempt fail.
        var secureFailure: TransportError?
        /// Answers the app's frames on every new socket.
        var responder: @Sendable (WebSocketMessage) -> [WebSocketMessage] = { _ in [] }
    }

    static let host = "192.168.1.20"
    static let token = "48213750"
    static let rotatedToken = "73920516"
    static let mac = "02:00:00:12:34:56"
    static let certificate = PeerCertificate(
        der: Data([0x30, 0x03, 0x02, 0x01, 0x01]),
        sha256: Data(repeating: 0xAB, count: 32)
    )
    static let deviceID = DeviceID(rawValue: "samsung-test")
    /// What a TV paired over port 8002 has in the Keychain.
    static let pairedCredentials = DeviceCredentials(
        token: token,
        pinnedCertificateSHA256: certificate.sha256,
        extras: ["paired": "1", "mac": mac]
    )

    let clock: ManualClock
    let credentials: InMemoryCredentialStore
    let http: FakeHTTPClient
    let connector: FakeWebSocketConnector
    let datagrams: FakeDatagramSender
    let pairing = RecordingPairing()
    let controller: SamsungTizenController
    let configuration: Locked<Configuration>
    private let sockets: Locked<[FakeWebSocketConnection]>

    init(
        info: String? = "rest-device-info-2017",
        credentials stored: DeviceCredentials? = nil,
        macAddress: MACAddress? = nil
    ) throws {
        let body = try info.map(SamsungFixtures.infoBody)
        let configuration = Locked(Configuration(info: body))
        let clock = ManualClock()
        let datagrams = FakeDatagramSender()
        let sockets = Locked<[FakeWebSocketConnection]>([])
        let device = TVDevice(
            id: Self.deviceID,
            tvProtocol: .samsungTizen,
            name: "Test TV",
            host: Self.host,
            macAddress: macAddress
        )
        let credentials = InMemoryCredentialStore(stored.map { [Self.deviceID: $0] } ?? [:])
        let http = FakeHTTPClient { request in
            guard request.url.path == "/api/v2/", let body = configuration.value.info else {
                throw TransportError.timedOut
            }
            return HTTPResponse(status: 200, headers: ["content-type": "application/json"], body: body)
        }
        let connector = FakeWebSocketConnector { request in
            let current = configuration.value
            let secure = request.url.scheme == "wss"
            if secure, let failure = current.secureFailure {
                throw failure
            }
            let socket = FakeWebSocketConnection(
                peerCertificate: secure ? current.certificate : nil,
                responder: current.responder
            )
            sockets.update { $0.append(socket) }
            return socket
        }
        self.clock = clock
        self.datagrams = datagrams
        self.configuration = configuration
        self.sockets = sockets
        self.credentials = credentials
        self.http = http
        self.connector = connector
        let dependencies = AdapterDependencies(
            webSockets: connector,
            http: http,
            streams: FakeStreamConnector { _ in throw TransportError.unsupportedOnThisPlatform },
            datagrams: datagrams,
            clientIdentities: FakeClientIdentityProvider { _, _ in throw TransportError.unsupportedOnThisPlatform },
            credentials: credentials,
            clientName: "Telemote",
            clock: clock
        )
        controller = SamsungTizenController(device: device, dependencies: dependencies)
    }

    var socketCount: Int { sockets.value.count }

    /// The socket of connection attempt `index`, once the controller opened it.
    func socket(_ index: Int = 0) async -> FakeWebSocketConnection {
        while true {
            let all = sockets.value
            if all.count > index {
                return all[index]
            }
            await Task.yield()
        }
    }

    func storedCredentials() async throws -> DeviceCredentials? {
        try await credentials.credentials(for: Self.deviceID)
    }

    /// Connects with the stored credentials: the TV answers at once with the TV frames that open
    /// `fixture`.
    @discardableResult
    func connectPaired(fixture: String = "ws-connect-token-reuse") async throws -> FakeWebSocketConnection {
        let frames = try SamsungFixtures.handshakeFrames(SamsungFixtures.load(fixture))
        let controller = self.controller
        let index = socketCount
        let task = Task { try await controller.connect(pairing: nil) }
        let socket = await socket(index)
        for frame in frames {
            socket.receive(.text(frame))
        }
        try await task.value
        return socket
    }

    /// Returns once the controller publishes a state that satisfies `condition`.
    func waitForState(_ condition: @Sendable (ControllerState) -> Bool) async {
        for await state in await controller.stateUpdates() where condition(state) {
            return
        }
    }

    func waitForConnection(_ connection: ConnectionState) async {
        await waitForState { $0.connection == connection }
    }

    /// Returns once `socket` carries at least `count` frames from the app.
    func waitForSent(_ count: Int, on socket: FakeWebSocketConnection) async {
        while socket.sentText.count < count {
            await Task.yield()
        }
    }

    /// Returns once the controller holds the text `text` for the focused field.
    func waitForText(_ text: String) async {
        while await controller.session?.text != text {
            await Task.yield()
        }
    }
}
