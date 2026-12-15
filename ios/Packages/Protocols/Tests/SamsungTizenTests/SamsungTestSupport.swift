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
        /// Makes the credential store fail reads or writes (a locked or broken Keychain).
        var failsCredentialReads = false
        var failsCredentialWrites = false
    }

    static let host = "192.168.1.20"
    static let token = "48213750"
    static let rotatedToken = "73920516"
    static let mac = "02:00:00:12:34:56"
    static let infoURL = "http://192.168.1.20:8001/api/v2/"
    /// How long a test waits for the controller (real time) before it fails.
    static let patience: Duration = .seconds(10)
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

    convenience init(
        info: String? = "rest-device-info-2017",
        credentials stored: DeviceCredentials? = nil,
        macAddress: MACAddress? = nil
    ) throws {
        let device = TVDevice(
            id: SamsungTestTV.deviceID,
            tvProtocol: .samsungTizen,
            name: "Test TV",
            host: SamsungTestTV.host,
            macAddress: macAddress
        )
        let keychain = InMemoryCredentialStore(stored.map { [SamsungTestTV.deviceID: $0] } ?? [:])
        try self.init(info: info, device: device, keychain: keychain)
    }

    /// The TV the app knows as `device`, whose secrets are in `keychain`. Test TVs that share
    /// `keychain` are one TV across installations of the app, since the Keychain outlives the app
    /// (#29). The fakes answer only at `SamsungTestTV.host`, so `device.host` must be that address.
    init(info: String?, device: TVDevice, keychain: InMemoryCredentialStore) throws {
        let body = try info.map(SamsungFixtures.infoBody)
        let configuration = Locked(Configuration(info: body))
        let clock = ManualClock()
        let datagrams = FakeDatagramSender()
        let sockets = Locked<[FakeWebSocketConnection]>([])
        let http = FakeHTTPClient { request in
            // `URL.path` drops the trailing slash, so the whole URL is compared.
            guard request.url.absoluteString == SamsungTestTV.infoURL, let body = configuration.value.info else {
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
        self.credentials = keychain
        self.http = http
        self.connector = connector
        let dependencies = AdapterDependencies(
            webSockets: connector,
            http: http,
            streams: FakeStreamConnector { _ in throw TransportError.unsupportedOnThisPlatform },
            datagrams: datagrams,
            clientIdentities: FakeClientIdentityProvider { _, _ in throw TransportError.unsupportedOnThisPlatform },
            credentials: SamsungTestCredentialStore(base: keychain, configuration: configuration),
            clientName: "Telemote",
            clock: clock
        )
        controller = SamsungTizenController(device: device, dependencies: dependencies)
    }

    var socketCount: Int { sockets.value.count }

    /// The socket of connection attempt `index`, once the controller opened it.
    func socket(_ index: Int = 0) async throws -> FakeWebSocketConnection {
        try await waitUntil("connection attempt \(index + 1)") { self.sockets.value.count > index }
        return sockets.value[index]
    }

    func storedCredentials() async throws -> DeviceCredentials? {
        try await credentials.credentials(for: controller.device.id)
    }

    /// Connects with the stored credentials: the TV answers at once with the TV frames that open
    /// `fixture`. `pairing` is the pairing screen when the app connects from one, nil for a
    /// reconnect.
    @discardableResult
    func connectPaired(
        fixture: String = "ws-connect-token-reuse",
        pairing: (any PairingInteraction)? = nil
    ) async throws -> FakeWebSocketConnection {
        let frames = try SamsungFixtures.handshakeFrames(SamsungFixtures.load(fixture))
        let controller = self.controller
        let index = socketCount
        let task = Task { try await controller.connect(pairing: pairing) }
        let socket = try await socket(index)
        for frame in frames {
            socket.receive(.text(frame))
        }
        try await finish(task)
        return socket
    }

    /// Returns once the controller's state satisfies `condition`.
    func waitForState(_ condition: (ControllerState) -> Bool) async throws {
        try await waitUntil("the controller state") {
            let state = await self.controller.state
            return condition(state)
        }
    }

    func waitForConnection(_ connection: ConnectionState) async throws {
        try await waitForState { $0.connection == connection }
    }

    /// Returns once `socket` carries at least `count` frames from the app.
    func waitForSent(_ count: Int, on socket: FakeWebSocketConnection) async throws {
        try await waitUntil("\(count) frames from the app") { socket.sentText.count >= count }
    }

    /// Returns once the controller holds the text `text` for the focused field.
    func waitForText(_ text: String) async throws {
        try await waitUntil("the field text") { await self.controller.session?.text == text }
    }

    /// Returns once at least `count` tasks sleep on the manual clock. Unlike
    /// `ManualClock.waitForSleepers`, it gives up after `patience`.
    func waitForSleepers(_ count: Int = 1) async throws {
        try await waitUntil("\(count) sleepers") { self.clock.sleeperCount >= count }
    }

    /// The result of `task`, which runs controller work. The task is cancelled when it runs longer
    /// than `patience`, so a controller that waits for a clock nobody advances fails the test.
    @discardableResult
    func finish<Success: Sendable>(_ task: Task<Success, any Error>) async throws -> Success {
        let watchdog = Task {
            try await Task.sleep(for: SamsungTestTV.patience)
            task.cancel()
        }
        defer { watchdog.cancel() }
        return try await task.value
    }

    /// Checks `condition` every millisecond (real time) until it holds. Throws `WaitTimeout` after
    /// `patience` and `CancellationError` when the test is cancelled, so a test never hangs.
    func waitUntil(_ what: String, _ condition: () async -> Bool) async throws {
        let deadline = ContinuousClock.now + Self.patience
        while true {
            if await condition() {
                return
            }
            guard ContinuousClock.now < deadline else { throw WaitTimeout(description: "Gave up waiting for \(what)") }
            try await Task.sleep(for: .milliseconds(1))
        }
    }
}

/// A test waited longer than `SamsungTestTV.patience` for the controller.
struct WaitTimeout: Error, CustomStringConvertible {
    let description: String
}

/// The test TV's credential store: the in-memory one, failing reads or writes while the
/// configuration says so.
struct SamsungTestCredentialStore: CredentialStore {
    /// Carries a token on purpose: the adapter must never pass the store's error on.
    struct Failure: Error, CustomStringConvertible {
        var description: String { "keychain item for token \(SamsungTestTV.token)" }
    }

    let base: InMemoryCredentialStore
    let configuration: Locked<SamsungTestTV.Configuration>

    func credentials(for device: DeviceID) async throws -> DeviceCredentials? {
        guard !configuration.value.failsCredentialReads else { throw Failure() }
        return try await base.credentials(for: device)
    }

    func setCredentials(_ credentials: DeviceCredentials?, for device: DeviceID) async throws {
        guard !configuration.value.failsCredentialWrites else { throw Failure() }
        try await base.setCredentials(credentials, for: device)
    }
}
