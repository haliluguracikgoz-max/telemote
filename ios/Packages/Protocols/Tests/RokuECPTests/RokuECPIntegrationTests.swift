import Foundation
import RemoteCore
import Testing
import Transport

@testable import RokuECP

/// End-to-end tests against the mock Roku (`tools/mock-tvs/roku`) through the real URLSession
/// client. They run on macOS when `TELEMOTE_INTEGRATION=1` is set and the mock is running:
///
///     node tools/mock-tvs/roku/server.mjs --port 8060 --ssdp-port off --quiet
///     TELEMOTE_INTEGRATION=1 swift test --package-path ios/Packages/Protocols \
///         --filter RokuECPIntegrationTests
///
/// `TELEMOTE_ROKU_MOCK` points them at another `host:port` (default `127.0.0.1:8060`). Each test
/// resets the mock first, so they run one at a time.
@Suite(.serialized, .enabled(if: MockRoku.isEnabled, "Needs macOS, TELEMOTE_INTEGRATION=1 and the mock Roku"))
struct RokuECPIntegrationTests {
    @Test func connectsAndListsAppsInputsAndChannels() async throws {
        let mock = try await MockRoku.reset()
        let controller = mock.controller()
        try await controller.connect(pairing: nil)
        let state = await controller.state
        #expect(state.connection == .connected)
        let expected: Set<Capability> = [.dpad, .keyboard, .volume, .inputSwitch, .channelList]
        #expect(state.capabilities.isSuperset(of: expected))
        #expect(state.volume?.level == 18)
        let apps = try await controller.apps()
        #expect(apps.contains { $0.id == "12" })
        let inputs = try await controller.inputs()
        #expect(inputs.contains { $0.id == "tvinput.hdmi1" })
        let channels = try await controller.channels()
        #expect(!channels.isEmpty)
        let icon = try await controller.iconData(forApp: "12")
        #expect(ECPImage.isImage(icon))
    }

    @Test func typesAndDeletesText() async throws {
        let mock = try await MockRoku.reset()
        let controller = mock.controller()
        try await controller.connect(pairing: nil)
        try await controller.perform(.text("Merhaba dünya €"))
        #expect(try await mock.state().textBuffer == "Merhaba dünya €")
        try await controller.perform(.deleteBackward(count: 2))
        #expect(try await mock.state().textBuffer == "Merhaba dünya")
    }

    @Test func disconnectReleasesHeldKeys() async throws {
        let mock = try await MockRoku.reset()
        let controller = mock.controller()
        try await controller.connect(pairing: nil)
        try await controller.perform(.key(.right, .down))
        #expect(try await mock.state().heldKeys == ["Right"])
        await controller.disconnect()
        #expect(try await mock.state().heldKeys.isEmpty)
    }

    @Test func limitedModeIsReportedAndTestedAgain() async throws {
        let mock = try await MockRoku.reset()
        try await mock.set("mode=limited")
        let controller = mock.controller()
        await #expect(throws: TVError.limitedMode) { try await controller.connect(pairing: nil) }
        #expect(await controller.controlMode == .limited)
        try await mock.set("mode=enabled")
        try await controller.connect(pairing: nil)
        #expect(await controller.state.connection == .connected)
    }

    @Test func disabledControlIsReported() async throws {
        let mock = try await MockRoku.reset()
        try await mock.set("mode=disabled")
        let controller = mock.controller()
        await #expect(throws: TVError.limitedMode) { try await controller.connect(pairing: nil) }
        #expect(await controller.controlMode == .disabled)
    }

    @Test func firmwareWithoutTheModeFieldIsProbed() async throws {
        let mock = try await MockRoku.reset()
        try await mock.set("ecpSettingModeField=false")
        let controller = mock.controller()
        try await controller.connect(pairing: nil)
        #expect(await controller.controlMode == .enabled)
        try await mock.set("mode=limited")
        await #expect(throws: TVError.limitedMode) { try await controller.connect(pairing: nil) }
        #expect(await controller.controlMode == .limited)
    }

    @Test func launchesAppsInputsAndChannels() async throws {
        let mock = try await MockRoku.reset()
        let controller = mock.controller()
        try await controller.connect(pairing: nil)
        try await controller.perform(.launchApp(id: "12", deepLink: "contentId=s1:e2&mediaType=episode"))
        #expect(try await mock.state().activeApp == "12")
        try await controller.perform(.switchInput(id: "tvinput.hdmi1"))
        #expect(try await mock.state().activeApp == "tvinput.hdmi1")
        // Switched with the TV's own remote: reading the inputs finds the one on screen.
        try await mock.set("activeApp=tvinput.hdmi2")
        #expect(try await controller.inputs().contains { $0.id == "tvinput.hdmi2" })
        #expect(await controller.state.currentInputID == "tvinput.hdmi2")
        let channels = try await controller.channels()
        let channel = try #require(channels.last)
        try await controller.perform(.openChannel(id: channel.id))
        let state = try await mock.state()
        #expect(state.activeApp == "tvinput.dtv")
        #expect(state.channel == channel.id)
        #expect(await controller.state.currentInputID == "tvinput.dtv")
    }

    @Test func powersOffAndOnAgain() async throws {
        let mock = try await MockRoku.reset()
        let controller = mock.controller()
        try await controller.connect(pairing: nil)
        try await controller.perform(.powerOff)
        #expect(try await mock.state().power == "standby")
        // The power key reads power-mode first, so it turns the TV on.
        try await controller.perform(.key(.power, .tap))
        #expect(try await mock.state().power == "on")
    }

    @Test func changesVolumeAndMute() async throws {
        let mock = try await MockRoku.reset()
        let controller = mock.controller()
        try await controller.connect(pairing: nil)
        try await controller.perform(.key(.volumeUp, .tap))
        #expect(try await mock.state().volume == 19)
        #expect(await controller.state.volume?.level == 19)
        try await controller.perform(.setMute(true))
        #expect(try await mock.state().muted == true)
        #expect(await controller.state.volume?.isMuted == true)
    }

    @Test func aTVInDeepStandbyDropsTheConnection() async throws {
        let mock = try await MockRoku.reset()
        let controller = mock.controller()
        try await controller.connect(pairing: nil)
        try await mock.set("power=deep")
        await #expect(throws: TVError.self) { try await controller.perform(.key(.home, .tap)) }
        #expect(await controller.state.connection == .disconnected)
        try await mock.set("power=on")
        try await controller.connect(pairing: nil)
        #expect(await controller.state.connection == .connected)
    }

    @Test func streamingStickHasNoInputsOrChannels() async throws {
        let mock = try await MockRoku.reset(profile: "stick")
        let controller = mock.controller()
        try await controller.connect(pairing: nil)
        let state = await controller.state
        #expect(state.connection == .connected)
        let tvOnly: Set<Capability> = [.inputList, .inputSwitch, .channel, .channelList]
        #expect(state.capabilities.isDisjoint(with: tvOnly))
        #expect(state.capabilities.contains(.appLaunch))
    }
}

/// The mock Roku: its address, a controller for it and its admin API (`/__mock/*`, test control
/// only, never ECP).
struct MockRoku {
    struct State: Decodable {
        var mode: String
        var power: String
        var activeApp: String?
        var volume: Int?
        var muted: Bool?
        var channel: String?
        var textBuffer: String
        var heldKeys: [String]
    }

    enum Failure: Error {
        case badAddress(String)
        case status(Int)
    }

    static var isEnabled: Bool {
        #if canImport(Network) && canImport(Security) && canImport(Darwin)
        return ProcessInfo.processInfo.environment["TELEMOTE_INTEGRATION"] == "1"
        #else
        return false
        #endif
    }

    let host: String
    let port: Int
    let http: any HTTPClient

    /// Puts the mock back in its start-up state (`profile`: `tv` or `stick`).
    static func reset(profile: String = "tv") async throws -> MockRoku {
        let address = ProcessInfo.processInfo.environment["TELEMOTE_ROKU_MOCK"] ?? "127.0.0.1:8060"
        guard let colon = address.lastIndex(of: ":"), let port = Int(address[address.index(after: colon)...]) else {
            throw Failure.badAddress(address)
        }
        let mock = MockRoku(host: String(address[..<colon]), port: port, http: makeClient())
        _ = try await mock.admin(.post, "/__mock/reset?profile=\(profile)")
        return mock
    }

    private static func makeClient() -> any HTTPClient {
        #if canImport(Network) && canImport(Security) && canImport(Darwin)
        return URLSessionHTTPClient()
        #else
        return UnavailableHTTPClient()
        #endif
    }

    func controller() -> RokuECPController {
        RokuECPController(device: TVDevice(tvProtocol: .rokuECP, name: "Mock Roku", host: host, port: port), http: http)
    }

    /// Changes mock settings, for example `mode=limited` or `power=deep`.
    func set(_ query: String) async throws {
        _ = try await admin(.post, "/__mock/set?" + query)
    }

    func state() async throws -> State {
        try JSONDecoder().decode(State.self, from: try await admin(.get, "/__mock/state"))
    }

    private func admin(_ method: HTTPRequest.Method, _ target: String) async throws -> Data {
        guard let url = URL(string: "http://\(host):\(port)\(target)") else {
            throw Failure.badAddress(target)
        }
        let response = try await http.send(HTTPRequest(method: method, url: url, body: method == .post ? Data() : nil))
        guard (200..<300).contains(response.status) else {
            throw Failure.status(response.status)
        }
        return response.body
    }
}

/// Where URLSession is not available the suite is disabled; this keeps it compiling.
private struct UnavailableHTTPClient: HTTPClient {
    func send(_ request: HTTPRequest) async throws -> HTTPResponse {
        throw TransportError.unsupportedOnThisPlatform
    }
}
