import Foundation
import ProtocolSupport
import RemoteCore
import Synchronization
import Testing
import Transport
import TransportTesting

@testable import SamsungTizen

/// End-to-end tests against the mock Samsung TV (`tools/mock-tvs/samsung`, profile 2020) through
/// the real WebSocket, URLSession and UDP transports. They run on macOS when
/// `TELEMOTE_INTEGRATION=1` is set:
///
///     TELEMOTE_INTEGRATION=1 swift test --package-path ios/Packages/Protocols \
///         --filter SamsungMockIntegrationTests
///
/// The adapter always uses ports 8001 and 8002, so the mock runs on its default ports: a mock
/// already running there (`node tools/mock-tvs/samsung/server.mjs`) is reset and used, otherwise
/// each test starts its own (`node` must be on the PATH) and stops it at the end. The tests run one
/// at a time; the last one switches the TV off until it goes dark and wakes it with Wake-on-LAN.
/// The limit is two minutes because one test keeps a silent channel open for 70 s (#21).
@Suite(
    "Samsung against the mock TV",
    .serialized,
    .enabled(if: MockSamsungTV.isEnabled, "Needs macOS and TELEMOTE_INTEGRATION=1"),
    .timeLimit(.minutes(2))
)
struct SamsungMockIntegrationTests {
    @Test func pairsThroughTheAllowPromptAndReconnectsWithTheToken() async throws {
        let mock = try await MockSamsungTV.start()
        defer { mock.stop() }
        try await mock.control("/__mock/config", ["prompt": "manual"])
        let store = InMemoryCredentialStore()
        let controller = mock.controller(credentials: store)
        let pairing = RecordingPairing()
        // Structured, so the time limit that cancels the test cancels the connection attempt too.
        async let connecting: Void = controller.connect(pairing: pairing)
        try await waitForState(of: controller) { $0.connection == .pairing(.acceptOnTV) }
        #expect(try await mock.answerPrompt("accept"))
        try await connecting
        #expect(await pairing.prompts == [.acceptOnTV])
        let stored = try #require(try await store.credentials(for: MockSamsungTV.deviceID))
        #expect(stored.token?.isEmpty == false)
        #expect(stored.pinnedCertificateSHA256?.count == 32)
        #expect(stored.extras["mac"] == "02:00:00:12:34:56")
        await controller.disconnect()
        // The stored token skips the prompt.
        let again = mock.controller(credentials: store)
        try await again.connect(pairing: nil)
        #expect(await again.state.connection == .connected)
        #expect(try await mock.state().promptsShown == 1)
        await again.disconnect()
    }

    @Test func aDeniedPromptStopsPairing() async throws {
        let mock = try await MockSamsungTV.start()
        defer { mock.stop() }
        try await mock.control("/__mock/config", ["prompt": "deny"])
        let controller = mock.controller()
        await #expect(throws: TVError.pairingRejected) {
            try await controller.connect(pairing: RecordingPairing())
        }
        #expect(try await mock.state().denied == ["Telemote"])
    }

    @Test func sendsKeysAndChannelNumbers() async throws {
        let mock = try await MockSamsungTV.start()
        defer { mock.stop() }
        let controller = try await mock.pairedController()
        try await controller.perform(.key(.volumeUp, .tap))
        try await controller.perform(.key(.right, .down))
        try await controller.perform(.key(.right, .up))
        try await controller.perform(.openChannel(id: "12"))
        let state = try await mock.state { $0.keys.count >= 6 }
        let keys = state.keys.map { "\($0.cmd) \($0.key)" }
        let expected = [
            "Click KEY_VOLUP", "Press KEY_RIGHT", "Release KEY_RIGHT", "Click KEY_1", "Click KEY_2", "Click KEY_ENTER",
        ]
        #expect(keys == expected)
        await controller.disconnect()
    }

    @Test func typesIntoTheFocusedField() async throws {
        let mock = try await MockSamsungTV.start()
        defer { mock.stop() }
        let controller = try await mock.pairedController()
        try await mock.control("/__mock/ime", ["action": "start", "text": ""])
        try await waitForState(of: controller) { $0.isTextInputFocused }
        try await controller.perform(.text("Merhaba"))
        try await controller.perform(.deleteBackward(count: 1))
        try await controller.perform(.text("a dünya €"))
        try await controller.perform(.submitText)
        let state = try await mock.state { $0.ime.ended }
        #expect(state.ime.text == "Merhaba dünya €")
        #expect(state.texts.compactMap(\.text) == ["Merhaba", "Merhab", "Merhaba dünya €"])
        #expect(state.textReceived == 1)
        try await waitForState(of: controller) { !$0.isTextInputFocused }
        await controller.disconnect()
    }

    @Test func movesThePointerWhileTouchIsOn() async throws {
        let mock = try await MockSamsungTV.start()
        defer { mock.stop() }
        let controller = try await mock.pairedController()
        try await mock.control("/__mock/touch", ["enabled": true])
        try await waitForState(of: controller) { $0.capabilities.contains(.pointer) }
        try await controller.perform(.pointerMove(dx: 12.4, dy: -3))
        try await controller.perform(.pointerClick)
        let state = try await mock.state { $0.mouse.count >= 2 }
        #expect(state.mouse.map(\.cmd) == ["Move", "LeftClick"])
        #expect(state.mouse.first?.x == 12)
        #expect(state.mouse.first?.y == -3)
        #expect(state.mouse.allSatisfy { !$0.ignored })
        try await mock.control("/__mock/touch", ["enabled": false])
        try await waitForState(of: controller) { !$0.capabilities.contains(.pointer) }
        await controller.disconnect()
    }

    @Test func listsAndLaunchesApps() async throws {
        let mock = try await MockSamsungTV.start()
        defer { mock.stop() }
        try await mock.control("/__mock/config", ["appList": true])
        let controller = try await mock.pairedController()
        try await waitForState(of: controller) { $0.capabilities.contains(.appList) }
        #expect(try await controller.apps().map(\.name) == ["YouTube", "Netflix", "Prime Video", "Internet"])
        try await controller.perform(.launchApp(id: "111299001912", deepLink: nil))
        try await controller.perform(.launchApp(id: "org.tizen.browser", deepLink: "https://example.com/"))
        await #expect(throws: TVError.unsupported) {
            try await controller.perform(.launchApp(id: "3201901017640", deepLink: nil))
        }
        let state = try await mock.state { $0.launches.count >= 3 }
        #expect(state.launches.map(\.actionType) == ["DEEP_LINK", "NATIVE_LAUNCH", "DEEP_LINK"])
        #expect(state.launches.map(\.ok) == [true, true, false])
        await controller.disconnect()
    }

    @Test func reconnectsAfterTheTVDropsTheChannel() async throws {
        let mock = try await MockSamsungTV.start()
        defer { mock.stop() }
        let controller = try await mock.pairedController()
        try await mock.control("/__mock/disconnect", ["mode": "eof"])
        try await waitForState(of: controller) { $0.connection == .disconnected }
        // A known token connects at once, so a denying prompt never comes up.
        try await mock.control("/__mock/config", ["prompt": "deny"])
        try await controller.connect(pairing: nil)
        #expect(await controller.state.connection == .connected)
        await controller.disconnect()
    }

    /// A TV that never pings and sends nothing: the channel stays open well past 60 s of silence,
    /// and a key still reaches the TV afterwards (#21).
    @Test func staysConnectedThroughLongSilence() async throws {
        let mock = try await MockSamsungTV.start()
        defer { mock.stop() }
        try await mock.control("/__mock/config", ["pingIntervalMs": 0])
        let controller = try await mock.pairedController()
        // The adapter never reconnects by itself: a drop now would still show at the end.
        try await Task.sleep(for: .seconds(70))
        #expect(await controller.state.connection == .connected)
        try await controller.perform(.key(.home, .tap))
        let state = try await mock.state { $0.keys.contains { $0.key == "KEY_HOME" } }
        #expect(state.keys.map(\.key) == ["KEY_HOME"])
        await controller.disconnect()
    }

    /// A TV that answers the stored token only after 3 s: the reconnect waits for it, without a
    /// pairing screen and without a prompt (#21).
    @Test func reconnectsWithoutPairingWhenTheTVAnswersLate() async throws {
        let mock = try await MockSamsungTV.start()
        defer { mock.stop() }
        let store = InMemoryCredentialStore()
        let paired = mock.controller(credentials: store)
        try await paired.connect(pairing: RecordingPairing())
        await paired.disconnect()
        // A prompt would now be denied.
        try await mock.control("/__mock/config", ["connectDelayMs": 3_000, "prompt": "deny"])
        let controller = mock.controller(credentials: store)
        let started = ContinuousClock.now
        try await controller.connect(pairing: nil)
        #expect(ContinuousClock.now - started >= .seconds(3))
        #expect(await controller.state.connection == .connected)
        #expect(try await mock.state().promptsShown == 1)
        await controller.disconnect()
    }

    @Test func switchesOffAndBackOnFromNetworkStandby() async throws {
        let mock = try await MockSamsungTV.start()
        defer { mock.stop() }
        try await mock.control("/__mock/config", ["powerOffDelayMs": 100])
        let controller = try await mock.pairedController()
        try await controller.perform(.powerOff)
        try await waitForState(of: controller) { $0.connection == .asleep }
        #expect(try await mock.state().power == "standby")
        try await controller.perform(.powerOn)
        #expect(await controller.state.connection == .connected)
        let state = try await mock.state { $0.power == "on" }
        #expect(state.power == "on")
        await controller.disconnect()
    }

    /// Runs last: the TV is unreachable until the magic packet arrives.
    @Test func wakesADarkTVWithWakeOnLAN() async throws {
        let mock = try await MockSamsungTV.start()
        defer { mock.stop() }
        try await mock.control("/__mock/config", ["powerOffDelayMs": 100, "standbyWindowMs": 300, "bootDelayMs": 500])
        let controller = try await mock.pairedController()
        try await controller.perform(.powerOff)
        try await waitForState(of: controller) { $0.connection == .asleep }
        try await mock.waitUntilDark()
        try await controller.perform(.powerOn)
        let state = try await mock.waitUntilAwake()
        #expect(!state.wol.isEmpty)
        #expect(state.wol.allSatisfy { $0.valid })
        try await controller.connect(pairing: nil)
        #expect(await controller.state.connection == .connected)
        await controller.disconnect()
    }
}

/// Returns once `controller` publishes a state that satisfies `condition`. Throws after ten
/// seconds, or when the updates end first.
private func waitForState(
    of controller: SamsungTizenController,
    _ condition: @escaping @Sendable (ControllerState) -> Bool
) async throws {
    let reached = try await withThrowingTaskGroup(of: Bool.self) { group in
        group.addTask {
            for await state in await controller.stateUpdates() where condition(state) {
                return true
            }
            return false
        }
        group.addTask {
            try await Task.sleep(for: .seconds(10))
            return false
        }
        defer { group.cancelAll() }
        return try await group.next() ?? false
    }
    guard reached else { throw MockSamsungTV.Failure.timedOut("The controller never reached the state") }
}

/// The mock Samsung TV on this Mac: controllers for it and its control API (`/__mock/*`, test
/// control only, never part of the TV protocol).
struct MockSamsungTV {
    struct Key: Decodable {
        var cmd: String
        var key: String
    }

    struct Text: Decodable {
        var text: String?
        var ignored: Bool
    }

    struct Field: Decodable {
        var active: Bool
        var text: String
        var ended: Bool
    }

    struct Mouse: Decodable {
        var cmd: String
        var x: Int?
        var y: Int?
        var ignored: Bool
    }

    struct Launch: Decodable {
        var appId: String
        var actionType: String?
        var ok: Bool
    }

    struct Wake: Decodable {
        var valid: Bool
    }

    struct State: Decodable {
        var power: String
        var promptsShown: Int
        var denied: [String]
        var keys: [Key]
        var texts: [Text]
        var textReceived: Int
        var ime: Field
        var mouse: [Mouse]
        var launches: [Launch]
        var wol: [Wake]
    }

    struct PromptAnswer: Decodable {
        var resolved: Bool
    }

    enum Failure: Error {
        case badPath(String)
        case status(Int)
        case timedOut(String)
    }

    static let host = "127.0.0.1"
    static let controlURL = "http://127.0.0.1:8001"
    /// The mock's Wake-on-LAN port (`--wol-port`); real TVs listen on 9.
    static let wakeOnLANPort: UInt16 = 40_009
    static let deviceID = DeviceID(rawValue: "samsung-mock")
    /// The runtime options tests change, at the mock's defaults, except for an Allow prompt that the
    /// simulated user accepts at once.
    static let options: JSONValue = [
        "prompt": "accept", "promptDelayMs": 0, "connectDelayMs": 0, "appList": nil, "launchAck": nil,
        "standbyWindowMs": 20_000, "bootDelayMs": 3_000, "powerOffDelayMs": 200, "pingIntervalMs": 5_000,
    ]

    static var isEnabled: Bool {
        #if canImport(Network) && canImport(Security) && canImport(Darwin)
        return ProcessInfo.processInfo.environment["TELEMOTE_INTEGRATION"] == "1"
        #else
        return false
        #endif
    }

    let http: any HTTPClient
    /// The mock this test started; nil when it uses one that was already running.
    let process: MockSamsungProcess?

    /// The mock for one test, in its start-up state: the one already answering on the default
    /// ports, else a new one that `stop()` ends.
    static func start() async throws -> MockSamsungTV {
        let http = makeHTTPClient()
        let process: MockSamsungProcess?
        if await isRunning(http) {
            process = nil
        } else {
            process = try await MockSamsungProcess.start()
        }
        let mock = MockSamsungTV(http: http, process: process)
        do {
            try await mock.reset()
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

    /// Puts the mock back in its start-up state: power on, records and pairing cleared, no focused
    /// text field, touch off and the default options.
    func reset() async throws {
        try await control("/__mock/power", ["state": "on"])
        try await control("/__mock/reset", ["pairing": true])
        try await control("/__mock/config", Self.options)
        try await control("/__mock/ime", ["action": "end"])
        try await control("/__mock/touch", ["enabled": false])
    }

    func controller(credentials: InMemoryCredentialStore = InMemoryCredentialStore()) -> SamsungTizenController {
        let dependencies = AdapterDependencies(
            webSockets: Self.makeWebSockets(),
            http: http,
            streams: FakeStreamConnector { _ in throw TransportError.unsupportedOnThisPlatform },
            datagrams: MockWakeOnLANPort(base: Self.makeDatagrams()),
            clientIdentities: FakeClientIdentityProvider { _, _ in throw TransportError.unsupportedOnThisPlatform },
            credentials: credentials,
            clientName: "Telemote"
        )
        let device = TVDevice(id: Self.deviceID, tvProtocol: .samsungTizen, name: "Mock TV", host: Self.host)
        return SamsungTizenController(device: device, dependencies: dependencies)
    }

    /// A connected controller, paired through the prompt the mock accepts at once.
    func pairedController() async throws -> SamsungTizenController {
        let paired = controller()
        try await paired.connect(pairing: RecordingPairing())
        return paired
    }

    func state() async throws -> State {
        let body = try await control("/__mock/state")
        return try JSONDecoder().decode(State.self, from: body)
    }

    /// Polls the state until `condition` holds, for up to five seconds, then returns the last
    /// state either way: a failed expectation then shows what the mock recorded.
    func state(until condition: (State) -> Bool) async throws -> State {
        let deadline = ContinuousClock.now + .seconds(5)
        var current = try await state()
        while !condition(current), ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(20))
            current = try await state()
        }
        return current
    }

    /// Answers the pending Allow prompt (prompt mode `manual`); false when none was pending.
    func answerPrompt(_ decision: String) async throws -> Bool {
        let body = try await control("/__mock/prompt", ["decision": .string(decision)])
        return try JSONDecoder().decode(PromptAnswer.self, from: body).resolved
    }

    /// Returns once the TV stopped answering: switched off past its network standby window.
    func waitUntilDark() async throws {
        let deadline = ContinuousClock.now + .seconds(5)
        while (try? await state()) != nil {
            guard ContinuousClock.now < deadline else { throw Failure.timedOut("The TV still answers") }
            try await Task.sleep(for: .milliseconds(50))
        }
    }

    /// Returns the state once the TV answers again, switched on.
    func waitUntilAwake() async throws -> State {
        let deadline = ContinuousClock.now + .seconds(10)
        while true {
            if let current = try? await state(), current.power == "on" {
                return current
            }
            guard ContinuousClock.now < deadline else { throw Failure.timedOut("The TV did not wake up") }
            try await Task.sleep(for: .milliseconds(100))
        }
    }

    /// A control API call: a POST with `body`, else a GET. Returns the answer body.
    @discardableResult
    func control(_ path: String, _ body: JSONValue? = nil) async throws -> Data {
        guard let url = URL(string: Self.controlURL + path) else { throw Failure.badPath(path) }
        var request = HTTPRequest(url: url, timeout: .seconds(2))
        if let body {
            request.method = .post
            request.headers = ["content-type": "application/json"]
            request.body = try body.jsonData()
        }
        let response = try await http.send(request)
        guard (200..<300).contains(response.status) else { throw Failure.status(response.status) }
        return response.body
    }

    /// Whether a mock answers on the control port.
    private static func isRunning(_ http: any HTTPClient) async -> Bool {
        guard let url = URL(string: controlURL + "/__mock/state") else { return false }
        let response = try? await http.send(HTTPRequest(url: url, timeout: .seconds(1)))
        return response?.status == 200
    }

    private static func makeHTTPClient() -> any HTTPClient {
        #if canImport(Network) && canImport(Security) && canImport(Darwin)
        return URLSessionHTTPClient()
        #else
        return FakeHTTPClient { _ in throw TransportError.unsupportedOnThisPlatform }
        #endif
    }

    private static func makeWebSockets() -> any WebSocketConnecting {
        #if canImport(Network) && canImport(Security) && canImport(Darwin)
        return NWWebSocketConnector()
        #else
        return FakeWebSocketConnector { _ in throw TransportError.unsupportedOnThisPlatform }
        #endif
    }

    private static func makeDatagrams() -> any DatagramSending {
        #if canImport(Network) && canImport(Security) && canImport(Darwin)
        return NWDatagramSender()
        #else
        return FakeDatagramSender()
        #endif
    }
}

/// Sends the magic packets for port 9 to the mock's Wake-on-LAN port and drops the copies for
/// port 7.
private struct MockWakeOnLANPort: DatagramSending {
    let base: any DatagramSending

    func send(_ payload: Data, to host: String, port: UInt16) async throws {
        guard port == 9 else { return }
        try await base.send(payload, to: host, port: MockSamsungTV.wakeOnLANPort)
    }
}

#if os(macOS)
/// A mock Samsung TV process for one test (`node tools/mock-tvs/samsung/server.mjs --quiet` on the
/// default ports), stopped with SIGTERM, or SIGKILL when that does not end it. Every wait here has a
/// limit and no test thread blocks on a read, so a mock that hangs fails its test, not the run.
final class MockSamsungProcess: @unchecked Sendable {
    // @unchecked: the process is only touched from the test task that owns this object.
    private let process = Process()
    /// Drained by its readability handler for the life of the process, so the mock never writes
    /// to a full or closed pipe.
    private let output = Pipe()
    private let printed = PrintedBytes()

    /// Starts the mock and returns once it listens on every port.
    static func start() async throws -> MockSamsungProcess {
        let mock = MockSamsungProcess()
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
        process.arguments = ["node", Fixtures.url("tools/mock-tvs/samsung/server.mjs").path, "--quiet"]
        process.standardInput = FileHandle.nullDevice
        process.standardOutput = output
        process.standardError = FileHandle.nullDevice
        // Read on a dispatch queue: a blocking read would hold a thread of the test pool.
        output.fileHandleForReading.readabilityHandler = { [printed] handle in
            let data = handle.availableData
            if data.isEmpty {
                handle.readabilityHandler = nil  // the end of the output
            }
            printed.append(data)
        }
        try process.run()
        // The banner ends with the control API line, printed once every port listens.
        let deadline = ContinuousClock.now + .seconds(15)
        while !printed.contains("control API") {
            guard process.isRunning, ContinuousClock.now < deadline else {
                throw MockSamsungTV.Failure.timedOut("The mock TV did not start")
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

/// The bytes the mock printed so far, appended by the pipe's readability handler.
private final class PrintedBytes: Sendable {
    private let bytes = Mutex(Data())

    func append(_ data: Data) {
        bytes.withLock { $0.append(data) }
    }

    func contains(_ text: String) -> Bool {
        bytes.withLock { $0.range(of: Data(text.utf8)) != nil }
    }
}
#else
/// Starting the mock needs `Process` and macOS; elsewhere the suite never runs.
final class MockSamsungProcess: Sendable {
    static func start() async throws -> MockSamsungProcess {
        throw TransportError.unsupportedOnThisPlatform
    }

    func stop() {}
}
#endif
