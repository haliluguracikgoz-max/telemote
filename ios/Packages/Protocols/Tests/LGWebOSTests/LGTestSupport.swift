import Foundation
import ProtocolSupport
import RemoteCore
import Synchronization
import Testing
import Transport
import TransportTesting

@testable import LGWebOS

/// Fixture files of this brand, under `shared/protocol-fixtures/lg/`.
enum LGFixtures {
    static let directory = "shared/protocol-fixtures/lg/"
    static let tvHost = "192.168.1.50"
    static let deviceUUID = "c0ffee00-0000-4000-8000-000000000001"
    /// The key the fixtures' TV issued to the test client.
    static let clientKey = "00112233445566778899aabbccddeeff"
    /// A key the TV does not know.
    static let unknownKey = "ffeeddccbbaa99887766554433221100"
    static let wiredMAC = "00:00:5E:00:53:01"
    static let wifiMAC = "00:00:5E:00:53:02"

    /// Parsed fixture files. Every fake TV replays dozens of cases, and parsing a file again for
    /// each of them kept a debug build on the Linux runner busy for half a minute.
    private static let parsedFiles = Mutex<[String: FixtureJSON]>([:])

    static func file(_ name: String) throws -> FixtureJSON {
        if let parsed = parsedFiles.withLock({ $0[name] }) {
            return parsed
        }
        let parsed = try Fixtures.json(directory + name)
        parsedFiles.withLock { $0[name] = parsed }
        return parsed
    }

    static func cases(_ file: String) throws -> [FixtureJSON] {
        try #require(try self.file(file)["cases"]?.arrayValue, "\(file) has cases")
    }

    static func fixtureCase(_ file: String, _ name: String) throws -> FixtureJSON {
        let all = try cases(file)
        return try #require(all.first { $0["name"]?.stringValue == name }, "\(file): \(name)")
    }

    static func steps(_ file: String, _ name: String) throws -> [FixtureJSON] {
        try fixtureCase(file, name)["steps"]?.arrayValue ?? []
    }

    /// The JSON frames one side sent on the main socket, in order.
    static func frames(_ file: String, _ name: String, from side: String) throws -> [FixtureJSON] {
        try steps(file, name).compactMap { step in
            guard step["from"]?.stringValue == side, (step["on"]?.stringValue ?? "main") == "main" else {
                return nil
            }
            return step["json"]
        }
    }

    /// The text frames one side sent on a channel (pointer messages), in order.
    static func texts(_ file: String, _ name: String, from side: String, on channel: String) throws -> [String] {
        try steps(file, name).compactMap { step in
            guard step["from"]?.stringValue == side, step["on"]?.stringValue == channel else { return nil }
            return step["text"]?.stringValue
        }
    }

    /// The first frame the TV sent in a case: the reply to the case's request.
    static func reply(_ file: String, _ name: String) throws -> FixtureJSON {
        try #require(try frames(file, name, from: "tv").first, "\(file): \(name) has a TV frame")
    }

    /// The first frame the client sent in a case.
    static func request(_ file: String, _ name: String) throws -> FixtureJSON {
        try #require(try frames(file, name, from: "client").first, "\(file): \(name) has a client frame")
    }

    /// The payload of `reply(_:_:)`, as the adapter decodes it.
    static func replyPayload(_ file: String, _ name: String) throws -> [String: JSONValue] {
        try #require(try SSAPCodec.decode(try reply(file, name).jsonText).testPayload, "\(file): \(name)")
    }
}

extension FixtureJSON {
    /// A copy of this object with `key` set to `value`.
    func setting(_ key: String, to value: FixtureJSON) -> FixtureJSON {
        guard case .object(var fields) = self else { return self }
        fields[key] = value
        return .object(fields)
    }

    /// A copy of this object without `key`.
    func removing(_ key: String) -> FixtureJSON {
        guard case .object(var fields) = self else { return self }
        fields[key] = nil
        return .object(fields)
    }

    /// This object, parsed as the adapter parses what the TV sends.
    func jsonObject() throws -> [String: JSONValue] {
        try #require(try JSONValue.parse(jsonText, limits: SSAPCodec.limits).objectValue, "an object")
    }

    /// The `payload` of this frame (an empty object when it has none), parsed as the adapter does.
    func payloadObject() throws -> [String: JSONValue] {
        try (self["payload"] ?? [:]).jsonObject()
    }
}

extension SSAPInbound {
    /// The frame's id, for tests.
    var testID: String? {
        switch self {
        case .response(let id, _), .invalid(let id, _):
            return id
        case .registered(let id, _), .error(let id, _):
            return id
        case .hello, .ignored:
            return nil
        }
    }

    /// The frame's payload, for tests.
    var testPayload: [String: JSONValue]? {
        switch self {
        case .hello(let payload), .response(_, let payload), .registered(_, let payload):
            return payload
        case .error(_, let error):
            return error.payload
        case .invalid, .ignored:
            return nil
        }
    }
}

/// SplitMix64: a small deterministic generator, so fuzz runs repeat exactly.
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

/// Records what the controller asks of the pairing screen.
final class RecordingPairing: PairingInteraction {
    let prompts: AsyncStream<PairingPrompt>
    private let continuation: AsyncStream<PairingPrompt>.Continuation
    private let log = Mutex<[String]>([])

    init() {
        let (stream, continuation) = AsyncStream.makeStream(of: PairingPrompt.self)
        prompts = stream
        self.continuation = continuation
    }

    /// `show`, `code` and `finish`, in order.
    var events: [String] { log.withLock { $0 } }

    func show(_ prompt: PairingPrompt) async {
        log.withLock { $0.append("show") }
        continuation.yield(prompt)
    }

    func requestCode(_ format: CodeFormat, attempt: Int) async throws -> String {
        log.withLock { $0.append("code") }
        throw TVError.cancelled
    }

    func finish() async {
        log.withLock { $0.append("finish") }
    }
}

/// Waits until the controller publishes a state that satisfies `condition` (the suite's time
/// limit ends a wait that never succeeds).
func waitForState(
    _ controller: LGWebOSController,
    where condition: (ControllerState) -> Bool
) async -> ControllerState? {
    for await state in await controller.stateUpdates() where condition(state) {
        return state
    }
    return nil
}

/// An LG TV played from the fixtures behind `FakeWebSocketConnection`s: requests get the reply of a
/// fixture case (with the request's id), `register` follows `Options`, and every frame is kept.
final class FakeLGTV: Sendable {
    enum PromptAnswer: Sendable {
        case accept
        case decline
        /// The test answers with `answerPrompt(accepting:)`.
        case later
    }

    struct Options: Sendable {
        var knownKeys: Set<String> = [LGFixtures.clientKey]
        var promptAnswer: PromptAnswer = .accept
        /// Registrations answered with `400 prevent registering` first.
        var booting = 0
        /// Keys answered with `401 … (not registered)` at `register` (seen with the signed manifest).
        var refusedKeys: Set<String> = []
        /// `register` gets no answer at all.
        var ignoresRegister = false
        /// SSAP frame types (`hello`, `register`) whose send fails with `.timedOut`, as `PendingReplies`
        /// reports a send that does not complete in time.
        var sendTimesOut: Set<String> = []
        var refusesSecurePort = false
        var certificateSHA256 = Data(repeating: 0xAB, count: 32)
        /// URIs the TV records but never answers.
        var silentURIs: Set<String> = []
        var hello: FixtureJSON
        var replies: [String: FixtureJSON]

        /// Requests and the fixture case whose TV frame answers them.
        static let replyCases: [(file: String, name: String)] = [
            ("ssap-system.json", "getServiceList"),
            ("handshake.json", "getSystemInfo.before-register"),
            ("ssap-power.json", "getPowerState"),
            ("ssap-apps.json", "getForegroundAppInfo"),
            ("ssap-audio.json", "getVolume.webos5"),
            ("ssap-tv.json", "getExternalInputList"),
            ("ssap-apps.json", "listLaunchPoints"),
            ("pointer.json", "getPointerInputSocket.wss"),
            ("ssap-system.json", "getinfo"),
            ("ssap-audio.json", "volumeUp"),
            ("ssap-audio.json", "volumeDown"),
            ("ssap-audio.json", "setVolume"),
            ("ssap-audio.json", "setMute"),
            ("ssap-apps.json", "launch"),
            ("ssap-tv.json", "channelUp"),
            ("ssap-tv.json", "channelDown"),
            ("ssap-tv.json", "openChannel.by-id"),
            ("ssap-tv.json", "switchInput"),
            ("ssap-tv.json", "getChannelList"),
            ("ssap-ime.json", "registerRemoteKeyboard"),
            ("ssap-ime.json", "insertText"),
            ("ssap-ime.json", "deleteCharacters"),
            ("ssap-ime.json", "sendEnterKey"),
            ("ssap-power.json", "turnOff"),
            ("ssap-power.json", "turnOffScreen"),
            ("ssap-power.json", "turnOnScreen"),
            ("ssap-system.json", "media.controls.play"),
            ("ssap-system.json", "media.controls.pause"),
            ("ssap-system.json", "media.controls.stop"),
            ("ssap-system.json", "media.controls.rewind"),
            ("ssap-system.json", "media.controls.fastForward"),
        ]

        /// A webOS 26 TV as the fixtures describe it.
        static func webOS26() throws -> Options {
            let hello = try LGFixtures.reply("handshake.json", "hello.webos26")
            var replies: [String: FixtureJSON] = [:]
            for entry in replyCases {
                let request = try LGFixtures.request(entry.file, entry.name)
                let uri = try #require(request["uri"]?.stringValue)
                replies[uri] = try LGFixtures.reply(entry.file, entry.name)
            }
            return Options(hello: hello["payload"] ?? [:], replies: replies)
        }
    }

    /// The key the TV issues when the user accepts the prompt.
    static let issuedKey = "0123456789abcdef0123456789abcdef"
    static let deviceID = DeviceID(rawValue: "lg-test-tv")
    static let pin = Data(repeating: 0xAB, count: 32)

    let core: FakeLGTVCore
    let connector: FakeWebSocketConnector
    let datagrams = FakeDatagramSender()
    let store: InMemoryCredentialStore

    /// - Parameters:
    ///   - options: The TV; nil for `Options.webOS26()`.
    ///   - credentials: What the store holds for the TV before connecting.
    init(_ options: Options? = nil, credentials: DeviceCredentials? = nil) throws {
        let core = FakeLGTVCore(options: try options ?? Options.webOS26())
        self.core = core
        connector = FakeWebSocketConnector { request in
            try core.connect(request)
        }
        var initial: [DeviceID: DeviceCredentials] = [:]
        initial[Self.deviceID] = credentials
        store = InMemoryCredentialStore(initial)
    }

    /// Credentials of a TV paired before, over TLS.
    static func paired(key: String = LGFixtures.clientKey) -> DeviceCredentials {
        DeviceCredentials(
            clientKey: key,
            pinnedCertificateSHA256: pin,
            extras: [LGCredentialKey.transport: "wss", LGCredentialKey.deviceUUID: LGFixtures.deviceUUID]
        )
    }

    /// `paired(key:)` after the TV refused that key on a connect without a pairing screen.
    static func refused(key: String = LGFixtures.clientKey) -> DeviceCredentials {
        var credentials = paired(key: key)
        credentials.extras[LGCredentialKey.keyRefused] = "1"
        return credentials
    }

    static func device(host: String = LGFixtures.tvHost, port: Int? = 3_001, macAddress: String? = nil) -> TVDevice {
        TVDevice(
            id: deviceID,
            tvProtocol: .lgWebOS,
            manufacturer: "LG",
            name: "LG TV",
            host: host,
            port: port,
            macAddress: macAddress.flatMap { MACAddress($0) }
        )
    }

    /// A TV paired before and a controller connected to it.
    static func connected(
        _ options: Options? = nil,
        device: TVDevice = FakeLGTV.device(),
        timing: LGTiming = .standard
    ) async throws -> (tv: FakeLGTV, controller: LGWebOSController) {
        let tv = try FakeLGTV(options, credentials: paired())
        let controller = tv.controller(device: device, timing: timing)
        try await controller.connect(pairing: nil)
        return (tv, controller)
    }

    func dependencies() -> AdapterDependencies {
        AdapterDependencies(
            webSockets: connector,
            http: FakeHTTPClient { _ in throw TransportError.unsupportedOnThisPlatform },
            streams: FakeStreamConnector { _ in throw TransportError.unsupportedOnThisPlatform },
            datagrams: datagrams,
            clientIdentities: FakeClientIdentityProvider { _, _ in throw TransportError.unsupportedOnThisPlatform },
            credentials: store,
            clientName: "Telemote (Test)"
        )
    }

    func controller(device: TVDevice = FakeLGTV.device(), timing: LGTiming = .standard) -> LGWebOSController {
        LGWebOSController(device: device, dependencies: dependencies(), timing: timing)
    }

    var credentials: DeviceCredentials? {
        get async { try? await store.credentials(for: Self.deviceID) }
    }
}

/// The TV side of `FakeLGTV`: decides every reply under one lock.
final class FakeLGTVCore: Sendable {
    private struct State {
        var options: FakeLGTV.Options
        var bootingLeft: Int
        var mains: [FakeWebSocketConnection] = []
        var pointers: [FakeWebSocketConnection] = []
        var urls: [URL] = []
        var registered = false
        /// Subscription ids by URI, on the latest main socket.
        var subscriptions: [String: String] = [:]
        var promptID: FixtureJSON?
        var received: [FixtureJSON] = []
    }

    private let state: Mutex<State>

    init(options: FakeLGTV.Options) {
        state = Mutex(State(options: options, bootingLeft: options.booting))
    }

    /// Every URL the controller connected to, refused attempts included, in order.
    var urls: [URL] { state.withLock { $0.urls } }

    /// Every frame the controller sent on main sockets, in order.
    var received: [FixtureJSON] { state.withLock { $0.received } }

    /// Requests and subscriptions for `uri`, in order.
    func requests(_ uri: String) -> [FixtureJSON] {
        received.filter { $0["uri"]?.stringValue == uri }
    }

    /// Frames of one type (`register`, `request`, ...), in order.
    func frames(ofType type: String) -> [FixtureJSON] {
        received.filter { $0["type"]?.stringValue == type }
    }

    var mainCount: Int { state.withLock { $0.mains.count } }

    var pointerCount: Int { state.withLock { $0.pointers.count } }

    /// Text the controller sent on every pointer socket, in order.
    var pointerTexts: [String] {
        state.withLock { $0.pointers }.flatMap(\.sentText)
    }

    var latestMain: FakeWebSocketConnection? { state.withLock { $0.mains.last } }

    var latestPointer: FakeWebSocketConnection? { state.withLock { $0.pointers.last } }

    func update(_ change: (inout FakeLGTV.Options) -> Void) {
        state.withLock { change(&$0.options) }
    }

    func connect(_ request: WebSocketRequest) throws -> any WebSocketConnection {
        let url = request.url
        if url.path.hasSuffix("netinput.pointer.sock") {
            let pointer = FakeWebSocketConnection()
            state.withLock { state in
                state.urls.append(url)
                state.pointers.append(pointer)
            }
            return pointer
        }
        let secure = url.scheme == "wss"
        let (refused, fingerprint) = state.withLock { state in
            state.urls.append(url)
            return (secure && state.options.refusesSecurePort, state.options.certificateSHA256)
        }
        if refused {
            throw TransportError.connectionRefused
        }
        let certificate = secure ? PeerCertificate(der: Data([0x30, 0x00]), sha256: fingerprint) : nil
        let main = FakeWebSocketConnection(peerCertificate: certificate) { [weak self] message in
            self?.answer(message) ?? []
        }
        let timingOut = state.withLock { state in
            state.mains.append(main)
            state.registered = false
            state.subscriptions = [:]
            return state.options.sendTimesOut
        }
        guard !timingOut.isEmpty else { return main }
        return TimingOutSendConnection(main, timingOut: timingOut)
    }

    /// Ends a prompt shown with `.later`: the user accepts or declines on the TV.
    func answerPrompt(accepting: Bool) {
        let delivery = state.withLock { state -> (connection: FakeWebSocketConnection?, frame: FixtureJSON) in
            let id = state.promptID ?? .null
            state.promptID = nil
            guard accepting else {
                return (state.mains.last, Self.error(id, "403 cancelled"))
            }
            state.registered = true
            state.options.knownKeys.insert(FakeLGTV.issuedKey)
            return (state.mains.last, Self.registered(id, key: FakeLGTV.issuedKey))
        }
        delivery.connection?.receive(.text(delivery.frame.jsonText))
    }

    /// A subscription update, with the id the controller subscribed with.
    func push(_ uri: String, payload: FixtureJSON) {
        let target = state.withLock { state -> (connection: FakeWebSocketConnection, id: String)? in
            guard let id = state.subscriptions[uri], let main = state.mains.last else { return nil }
            return (main, id)
        }
        guard let target else {
            Issue.record("No subscription to \(uri)")
            return
        }
        let frame: FixtureJSON = ["type": "response", "id": .string(target.id), "payload": payload]
        target.connection.receive(.text(frame.jsonText))
    }

    /// A raw text frame on the latest main socket.
    func send(_ text: String) {
        latestMain?.receive(.text(text))
    }

    /// The latest main socket drops.
    func drop() {
        latestMain?.fail(TransportError.closed)
    }

    private func answer(_ message: WebSocketMessage) -> [WebSocketMessage] {
        guard case .text(let text) = message, let frame = FixtureJSON(parsing: text) else { return [] }
        let replies = state.withLock { state in
            state.received.append(frame)
            return Self.replies(to: frame, state: &state)
        }
        return replies.map { .text($0.jsonText) }
    }

    private static func replies(to frame: FixtureJSON, state: inout State) -> [FixtureJSON] {
        let id = frame["id"] ?? .null
        let type = frame["type"]?.stringValue ?? ""
        switch type {
        case "hello":
            return [["type": "hello", "payload": state.options.hello]]
        case "register":
            return register(frame, id: id, state: &state)
        case "request", "subscribe":
            guard state.registered else {
                return [error(id, "401 insufficient permissions (not registered)")]
            }
            let uri = frame["uri"]?.stringValue ?? ""
            if type == "subscribe" {
                state.subscriptions[uri] = id.stringValue
            }
            if state.options.silentURIs.contains(uri) {
                return []
            }
            guard let reply = state.options.replies[uri] else {
                return [error(id, "404 no such service or method")]
            }
            return [reply.setting("id", to: id)]
        default:
            return []
        }
    }

    private static func register(_ frame: FixtureJSON, id: FixtureJSON, state: inout State) -> [FixtureJSON] {
        if state.bootingLeft > 0 {
            state.bootingLeft -= 1
            return [error(id, "400 prevent registering your device with TV")]
        }
        if state.options.ignoresRegister {
            return []
        }
        let key = frame["payload"]?["client-key"]?.stringValue
        if let key, state.options.refusedKeys.contains(key) {
            return [error(id, "401 insufficient permissions (not registered)")]
        }
        if let key, state.options.knownKeys.contains(key) {
            state.registered = true
            return [registered(id, key: key)]
        }
        let acknowledgement: FixtureJSON = [
            "type": "response",
            "id": id,
            "payload": ["pairingType": "PROMPT", "returnValue": true],
        ]
        switch state.options.promptAnswer {
        case .accept:
            state.registered = true
            state.options.knownKeys.insert(FakeLGTV.issuedKey)
            return [acknowledgement, registered(id, key: FakeLGTV.issuedKey)]
        case .decline:
            return [acknowledgement, error(id, "403 cancelled")]
        case .later:
            state.promptID = id
            return [acknowledgement]
        }
    }

    private static func registered(_ id: FixtureJSON, key: String) -> FixtureJSON {
        ["type": "registered", "id": id, "payload": ["client-key": .string(key)]]
    }

    private static func error(_ id: FixtureJSON, _ text: String) -> FixtureJSON {
        ["type": "error", "id": id, "error": .string(text), "payload": [:]]
    }
}
