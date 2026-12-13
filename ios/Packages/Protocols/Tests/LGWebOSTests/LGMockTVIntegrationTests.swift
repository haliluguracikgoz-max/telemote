#if os(macOS)
import Foundation
import ProtocolSupport
import RemoteCore
import Synchronization
import Testing
import Transport
import TransportTesting

@testable import LGWebOS

/// End-to-end tests against the mock LG TV (`tools/mock-tvs/lg`, profile webos26) through the real
/// Network.framework WebSocket and TLS transport. They run on macOS when `TELEMOTE_INTEGRATION=1`
/// is set:
///
///     TELEMOTE_INTEGRATION=1 swift test --package-path ios/Packages/Protocols \
///         --filter LGMockTVIntegrationTests
///
/// The mock listens on ports 13001 (wss) and 13000 (ws), away from the port 3000 that development
/// servers like. A mock already running there
/// (`node tools/mock-tvs/lg/server.mjs --wss-port 13001 --ws-port 13000 --wol-port off`) is reset
/// and used; otherwise each test starts its own (`node` must be on the PATH) and stops it at the
/// end. The tests run one at a time and never switch the TV off: the mock would stay dark until a
/// Wake-on-LAN packet arrives. Every wait on the mock ends by itself: the suite's time limit cannot
/// end a blocking wait, so without that a mock that hangs would stop the whole run, not one test.
@Suite(
    "LG webOS against the mock TV",
    .serialized,
    .enabled(if: MockLGTV.isEnabled, "Needs macOS and TELEMOTE_INTEGRATION=1"),
    .timeLimit(.minutes(1))
)
struct LGMockTVIntegrationTests {
    @Test func pairsThroughThePromptAndReconnectsWithTheKey() async throws {
        let mock = try await MockLGTV.start()
        defer { mock.stop() }
        let keysBefore = try await mock.state()["clientKeyCount"]?.intValue
        let store = InMemoryCredentialStore()
        let pairing = RecordingPairing()
        let controller = mock.controller(credentials: store)
        try await controller.connect(pairing: pairing)
        #expect(await controller.state.connection == .connected)
        #expect(pairing.events == ["show", "finish"])
        let stored = try #require(try await store.credentials(for: MockLGTV.deviceID))
        #expect(stored.clientKey.map(LGClientKey.isUsable) == true)
        let certificate = try Fixtures.pemCertificate(MockLGTV.certificate)
        #expect(stored.pinnedCertificateSHA256 == Hashing.sha256(certificate))
        await controller.disconnect()

        // The stored key connects at once: no prompt, no new key.
        let again = mock.controller(credentials: store)
        try await again.connect(pairing: nil)
        #expect(await again.state.connection == .connected)
        let keysAfter = try await mock.state()["clientKeyCount"]?.intValue
        #expect(keysAfter == keysBefore.map { $0 + 1 })
        await again.disconnect()
    }

    @Test func reportsWhatTheTVSupports() async throws {
        let mock = try await MockLGTV.start()
        defer { mock.stop() }
        let controller = try await mock.pairedController()
        let expected = LGConnectionTests.webOS26Capabilities
        let state = try await MockLGTV.settledState(of: controller) { $0.capabilities == expected }
        #expect(state.capabilities == expected)
        #expect(state.supportedKeys == LGConnectionTests.pointerKeys)
        #expect(state.holdableKeys.isEmpty)
        #expect(state.volume == VolumeState(level: 9, isMuted: false))
        #expect(state.foregroundAppID == LGForegroundApp.liveTV)
        let refreshed = await controller.refreshedDevice()
        #expect(refreshed?.model == "OLED65C25LB")
        #expect(refreshed?.macAddress == MACAddress("00:00:5E:00:53:01"))
        await controller.disconnect()
    }

    @Test func changesVolumeAppsAndInputs() async throws {
        let mock = try await MockLGTV.start()
        defer { mock.stop() }
        let controller = try await mock.pairedController()
        try await controller.perform(.key(.volumeUp, .tap))
        var state = try await MockLGTV.settledState(of: controller) { $0.volume?.level == 10 }
        #expect(state.volume?.level == 10)
        try await controller.perform(.setMute(true))
        state = try await MockLGTV.settledState(of: controller) { $0.volume?.isMuted == true }
        #expect(state.volume?.isMuted == true)
        try await controller.perform(.launchApp(id: "netflix", deepLink: nil))
        state = try await MockLGTV.settledState(of: controller) { $0.foregroundAppID == "netflix" }
        #expect(state.foregroundAppID == "netflix")
        try await controller.perform(.switchInput(id: "HDMI_2"))
        state = try await MockLGTV.settledState(of: controller) { $0.foregroundAppID == "com.webos.app.hdmi2" }
        #expect(state.foregroundAppID == "com.webos.app.hdmi2")
        let tv = try await mock.state()
        #expect(tv["volume"]?.intValue == 10)
        #expect(tv["muted"]?.boolValue == true)
        #expect(tv["foregroundAppId"]?.stringValue == "com.webos.app.hdmi2")
        await controller.disconnect()
    }

    @Test func sendsButtonsPointerMovesAndText() async throws {
        let mock = try await MockLGTV.start()
        defer { mock.stop() }
        let controller = try await mock.pairedController()
        let mark = try await mock.lastEventSequence()
        try await controller.perform(.key(.home, .tap))
        try await controller.perform(.key(.right, .tap))
        try await controller.perform(.pointerMove(dx: 3, dy: -2))
        try await controller.perform(.pointerClick)
        try await controller.perform(.text("Merhaba"))
        try await controller.perform(.deleteBackward(count: 1))
        try await controller.perform(.text("a dünya €"))
        try await controller.perform(.submitText)
        let events = try await mock.events(since: mark) { Self.pointerMessages(in: $0).count >= 4 }
        #expect(Self.pointerMessages(in: events) == ["button HOME", "button RIGHT", "move 3 -2", "click"])
        let tv = try await mock.state()
        #expect(tv["imeText"]?.stringValue == "Merhaba dünya €")
        await controller.disconnect()
    }

    @Test func listsAppsInputsAndChannels() async throws {
        let mock = try await MockLGTV.start()
        defer { mock.stop() }
        let controller = try await mock.pairedController()
        let apps = try await controller.apps()
        #expect(apps.map(\.id) == ["com.webos.app.livetv", "netflix", "youtube.leanback.v4", "com.webos.app.browser"])
        let icons = "http://\(MockLGTV.host):\(MockLGTV.plainPort)/resources/"
        #expect(apps.allSatisfy { $0.iconURL?.absoluteString.hasPrefix(icons) == true })
        let inputs = try await controller.inputs()
        #expect(inputs.map(\.name) == ["PC", "HDMI 2", "HDMI 3", "HDMI 4"])
        let channels = try await controller.channels()
        #expect(channels.map(\.number) == ["14", "15", "16"])
        let last = try #require(channels.last)
        try await controller.perform(.openChannel(id: last.id))
        let tv = try await mock.state { $0["channelId"]?.stringValue == last.id }
        #expect(tv["channelId"]?.stringValue == last.id)
        await controller.disconnect()
    }

    /// The pointer-socket messages the mock decoded, as `button HOME`, `move 3 -2` or `click`.
    static func pointerMessages(in events: [[String: JSONValue]]) -> [String] {
        events.filter { $0["type"]?.stringValue == "pointer" }.map { event in
            let message = event["message"]?.objectValue ?? [:]
            let type = message["type"]?.stringValue ?? "?"
            switch type {
            case "button":
                return "button " + (message["name"]?.stringValue ?? "?")
            case "move", "scroll":
                let dx = message["dx"]?.intValue.map { String($0) } ?? "?"
                let dy = message["dy"]?.intValue.map { String($0) } ?? "?"
                return "\(type) \(dx) \(dy)"
            default:
                return type
            }
        }
    }
}

/// The mock LG TV on this Mac: controllers for it and its test-only control requests
/// (`ssap://mock/*`, never part of the TV protocol).
struct MockLGTV {
    enum Failure: Error {
        case refused(String)
        case closed
        case notStarted(String)
        case timedOut(String)
    }

    static let host = "127.0.0.1"
    static let securePort = 13_001
    static let plainPort = 13_000
    static let deviceID = DeviceID(rawValue: "lg-mock")
    /// The mock's TEST-ONLY certificate, which trust on first use pins.
    static let certificate = "tools/mock-tvs/lg/certs/mock-tv.cert.pem"

    static var isEnabled: Bool {
        ProcessInfo.processInfo.environment["TELEMOTE_INTEGRATION"] == "1"
    }

    let webSockets: any WebSocketConnecting
    /// The mock this test started; nil when it uses one that was already running.
    let process: MockLGProcess?

    /// The mock for one test, reset to its start-up state with a pairing prompt the simulated user
    /// accepts after 100 ms: the one already answering on the test ports, else a new one that
    /// `stop()` ends.
    static func start() async throws -> MockLGTV {
        let webSockets = NWWebSocketConnector(options: .init(maximumMessageSize: 8 << 20))
        var mock = MockLGTV(webSockets: webSockets, process: nil)
        if (try? await mock.control("state")) == nil {
            let process = try await MockLGProcess.start()
            mock = MockLGTV(webSockets: webSockets, process: process)
        }
        do {
            try await mock.control("reset")
            try await mock.control("configure", ["prompt": "accept", "promptDelayMs": 100])
        } catch {
            mock.stop()
            throw error
        }
        return mock
    }

    /// Ends the mock if this test started it.
    func stop() {
        process?.stop()
    }

    func controller(credentials: InMemoryCredentialStore = InMemoryCredentialStore()) -> LGWebOSController {
        let dependencies = AdapterDependencies(
            webSockets: webSockets,
            http: FakeHTTPClient { _ in throw TransportError.unsupportedOnThisPlatform },
            streams: FakeStreamConnector { _ in throw TransportError.unsupportedOnThisPlatform },
            datagrams: FakeDatagramSender(),
            clientIdentities: FakeClientIdentityProvider { _, _ in throw TransportError.unsupportedOnThisPlatform },
            credentials: credentials,
            clientName: "Telemote"
        )
        let device = TVDevice(
            id: Self.deviceID,
            tvProtocol: .lgWebOS,
            name: "Mock TV",
            host: Self.host,
            port: Self.securePort
        )
        return LGWebOSController(device: device, dependencies: dependencies)
    }

    /// A connected controller, paired through the prompt the mock accepts.
    func pairedController() async throws -> LGWebOSController {
        let paired = controller()
        try await paired.connect(pairing: RecordingPairing())
        return paired
    }

    /// What the mock TV is doing: power, volume, foreground app, channel, text field, known keys.
    func state() async throws -> [String: JSONValue] {
        try await control("state")["state"]?.objectValue ?? [:]
    }

    /// Polls the mock's state until `condition` holds; see `poll`.
    func state(until condition: ([String: JSONValue]) -> Bool) async throws -> [String: JSONValue] {
        try await Self.poll({ try await state() }, until: condition)
    }

    /// What happened on the mock after event number `sequence`, oldest first.
    func events(since sequence: Int) async throws -> [[String: JSONValue]] {
        let payload = try await control("events", ["since": .number(Double(sequence))])
        return (payload["events"]?.arrayValue ?? []).compactMap(\.objectValue)
    }

    /// Polls the events after `sequence` until `condition` holds; see `poll`.
    func events(
        since sequence: Int,
        until condition: ([[String: JSONValue]]) -> Bool
    ) async throws -> [[String: JSONValue]] {
        try await Self.poll({ try await events(since: sequence) }, until: condition)
    }

    /// The number of the latest event, so a test reads only what it caused.
    func lastEventSequence() async throws -> Int {
        try await events(since: 0).compactMap { $0["seq"]?.intValue }.max() ?? 0
    }

    /// Polls the controller's state until `condition` holds; see `poll`.
    static func settledState(
        of controller: LGWebOSController,
        until condition: (ControllerState) -> Bool
    ) async throws -> ControllerState {
        try await poll({ await controller.state }, until: condition)
    }

    /// Reads until `condition` holds, for up to five seconds, then returns the last value either
    /// way: a failed expectation then shows what was there.
    static func poll<Value>(
        _ read: () async throws -> Value,
        until condition: (Value) -> Bool
    ) async throws -> Value {
        let deadline = ContinuousClock.now + .seconds(5)
        var current = try await read()
        while !condition(current), ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(20))
            current = try await read()
        }
        return current
    }

    /// One control request on a connection of its own, answered within five seconds. Returns the
    /// response payload.
    @discardableResult
    func control(_ command: String, _ payload: [String: JSONValue] = [:]) async throws -> [String: JSONValue] {
        guard let url = URL(string: "wss://\(Self.host):\(Self.securePort)/") else { throw Failure.closed }
        let request = WebSocketRequest(
            url: url,
            trust: .trustOnFirstUse(pinnedSHA256: nil),
            connectTimeout: .seconds(2)
        )
        let connection = try await webSockets.connect(request)
        do {
            let answer = try await Self.exchange(command, payload, on: connection, within: .seconds(5))
            await connection.close()
            return answer
        } catch {
            await connection.close()
            throw error
        }
    }

    /// Sends the request and returns its answer; throws `timedOut` when none comes within `limit`.
    private static func exchange(
        _ command: String,
        _ payload: [String: JSONValue],
        on connection: any WebSocketConnection,
        within limit: Duration
    ) async throws -> [String: JSONValue] {
        try await withThrowingTaskGroup(of: [String: JSONValue].self) { group in
            group.addTask { try await MockLGTV.request(command, payload, on: connection) }
            group.addTask {
                try await Task.sleep(for: limit)
                // Closing also ends a send that is still pending: cancelling the request does not.
                await connection.close()
                throw Failure.timedOut("The mock TV did not answer \(command)")
            }
            // Cancelling the request ends its wait for messages: the stream ends on cancellation.
            defer { group.cancelAll() }
            guard let answer = try await group.next() else { throw Failure.closed }
            return answer
        }
    }

    private static func request(
        _ command: String,
        _ payload: [String: JSONValue],
        on connection: any WebSocketConnection
    ) async throws -> [String: JSONValue] {
        let id = "control"
        let text = try SSAPCodec.request(id: id, uri: "ssap://mock/" + command, payload: payload)
        try await connection.send(.text(text))
        for try await message in connection.messages {
            guard case .text(let reply) = message else { continue }
            switch try SSAPCodec.decode(reply) {
            case .response(let replyID, let answer) where replyID == id:
                return answer
            case .error(let replyID, let error) where replyID == id:
                throw Failure.refused(error.message)
            default:
                continue
            }
        }
        throw Failure.closed
    }
}

/// A mock LG TV process for one test (`node tools/mock-tvs/lg/server.mjs` on the test ports, with
/// Wake-on-LAN off), stopped with SIGTERM, or SIGKILL when that does not end it. Every wait here has
/// a limit and no test thread blocks on a read (a time limit cannot end either), so a mock that
/// hangs fails its test, not the run.
final class MockLGProcess: @unchecked Sendable {
    // @unchecked: the process is only touched from the test task that owns this object.
    private let process = Process()
    /// The mock's stdout and stderr, drained by its readability handler for the life of the
    /// process, so the mock never writes to a full or closed pipe.
    private let output = Pipe()
    private let printed = PrintedText()

    /// Starts the mock and returns once it listens on both ports, within 15 seconds.
    static func start() async throws -> MockLGProcess {
        let mock = MockLGProcess()
        do {
            try await mock.run()
        } catch {
            mock.stop()
            throw error
        }
        return mock
    }

    /// Ends the mock: SIGTERM, then SIGKILL when it still runs three seconds later.
    func stop() {
        if process.isRunning {
            process.terminate()
            if !waitForExit(within: .seconds(3)) {
                kill(process.processIdentifier, SIGKILL)
                _ = waitForExit(within: .seconds(2))
            }
        }
        output.fileHandleForReading.readabilityHandler = nil
    }

    private func run() async throws {
        process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
        process.arguments = [
            "node", Fixtures.url("tools/mock-tvs/lg/server.mjs").path,
            "--wss-port", String(MockLGTV.securePort),
            "--ws-port", String(MockLGTV.plainPort),
            "--wol-port", "off",
        ]
        process.standardInput = FileHandle.nullDevice
        process.standardOutput = output
        process.standardError = output
        // Read on a dispatch queue: a blocking read would hold a thread of the test pool.
        output.fileHandleForReading.readabilityHandler = { [printed] handle in
            let data = handle.availableData
            if data.isEmpty {
                handle.readabilityHandler = nil  // the end of the output
            }
            printed.append(data)
        }
        try process.run()
        // The start-up banner ends with the console commands, printed once both ports listen.
        let deadline = ContinuousClock.now + .seconds(15)
        while !printed.contains("Type a command") {
            guard process.isRunning else {
                throw MockLGTV.Failure.notStarted("The mock TV ended: \(printed.tail)")
            }
            guard ContinuousClock.now < deadline else {
                throw MockLGTV.Failure.timedOut("The mock TV did not start: \(printed.tail)")
            }
            try await Task.sleep(for: .milliseconds(20))
        }
    }

    /// Polls for the end of the process; false when it still runs at the limit.
    private func waitForExit(within limit: Duration) -> Bool {
        let deadline = ContinuousClock.now + limit
        while process.isRunning {
            guard ContinuousClock.now < deadline else { return false }
            usleep(10_000)
        }
        return true
    }
}

/// What the mock printed so far, appended by the pipe's readability handler.
private final class PrintedText: Sendable {
    private let bytes = Mutex(Data())

    func append(_ data: Data) {
        bytes.withLock { $0.append(data) }
    }

    func contains(_ text: String) -> Bool {
        bytes.withLock { $0.range(of: Data(text.utf8)) != nil }
    }

    /// The end of the output, for a failure message.
    var tail: String {
        String(decoding: bytes.withLock { $0.suffix(500) }, as: UTF8.self)
    }
}
#endif
