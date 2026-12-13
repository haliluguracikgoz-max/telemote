import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import LGWebOS

/// The Source button (#27): the TV's own input picker, the input list and switching inputs
/// (docs/protocols/lg.md sections 7.3 and 9.3).
@Suite("LG inputs", .timeLimit(.minutes(1)))
struct LGInputTests {
    /// A switch the TV refuses, and what the remote gets: a `TVError` it shows as a toast.
    struct Refusal: Sendable, CustomTestStringConvertible {
        let file: String
        let name: String
        let error: TVError

        var testDescription: String { name }
    }

    static let failed = TVError.protocolViolation("SSAP request failed")
    static let refusals = [
        Refusal(file: "errors.json", name: "401.insufficient-permissions", error: .unsupported),
        Refusal(file: "errors.json", name: "404.no-such-service", error: .unsupported),
        Refusal(file: "ssap-tv.json", name: "switchInput.unknown-input", error: failed),
        Refusal(file: "errors.json", name: "response.returnValue-false", error: failed),
    ]

    /// `deviceOSReleaseVersion` values of the TVs where `INPUT_HUB` was seen working (2025, webOS 26).
    static let releasesWithTheHub = ["10.3.2", "11.2.0"]
    /// Values real TVs reported on releases where no source shows `INPUT_HUB` (webOS 3.5 to 22).
    static let releasesWithoutTheHub: [String?] = ["3.5.0", "4.4.3", "4.10.2", "5.6.2", "6.5.3", "7.0.0", nil]

    @Test(arguments: releasesWithTheHub)
    func theInputKeyOpensTheTVsInputPicker(release: String) async throws {
        let (tv, controller) = try await Self.connected(release: release)
        #expect(await controller.state.supportedKeys.contains(.input))
        try await controller.perform(.key(.input, .tap))
        let expected = try LGFixtures.texts("pointer.json", "session.input-hub", from: "client", on: "pointer")
        #expect(tv.core.pointerTexts == expected)
    }

    /// Without the key, the Source button still has the TV's input list and switches inputs.
    @Test(arguments: releasesWithoutTheHub)
    func olderFirmwareKeepsTheInputList(release: String?) async throws {
        let (tv, controller) = try await Self.connected(release: release)
        let state = await controller.state
        #expect(!state.supportedKeys.contains(.input))
        #expect(state.supportedKeys.contains(.home))
        #expect(state.capabilities.isSuperset(of: [.inputList, .inputSwitch]))
        await #expect(throws: TVError.unsupported) {
            try await controller.perform(.key(.input, .tap))
        }
        #expect(tv.core.pointerTexts.isEmpty)
        let inputs = try await controller.inputs()
        #expect(inputs.map(\.id) == ["HDMI_1", "HDMI_2", "HDMI_3", "HDMI_4"])
        try await controller.perform(.switchInput(id: "HDMI_2"))
        let switched: FixtureJSON = ["inputId": "HDMI_2"]
        #expect(tv.core.requests(LGURI.switchInput).compactMap { $0["payload"] } == [switched])
    }

    /// Names are the TV's labels: what the user sees and may change on the TV, in any script. An
    /// input without a label is named by its id. The TV's order is kept.
    @Test func inputsAreNamedByTheTVsLabels() async throws {
        var options = try FakeLGTV.Options.webOS26()
        let renamed = try LGFixtures.reply("ssap-tv.json", "getExternalInputList.renamed")
        options.replies[LGURI.getExternalInputList] = renamed
        let (_, controller) = try await FakeLGTV.connected(options)
        let inputs = try await controller.inputs()
        let names = ["PlayStation 5", "Oturma odası – Apple TV", "جهاز الألعاب", "HDMI_4"]
        #expect(inputs.map(\.id) == ["HDMI_1", "HDMI_2", "HDMI_3", "HDMI_4"])
        #expect(inputs.map(\.name) == names)
    }

    /// Every refusal reaches the remote as a `TVError` it shows as a toast, and the link stays.
    @Test(arguments: refusals)
    func aRefusedSwitchIsReported(refusal: Refusal) async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        let reply = try LGFixtures.reply(refusal.file, refusal.name)
        tv.core.update { $0.replies[LGURI.switchInput] = reply }
        await #expect(throws: refusal.error) {
            try await controller.perform(.switchInput(id: "HDMI_2"))
        }
        #expect(await controller.state.connection == .connected)
        try await controller.perform(.setMute(false))
        #expect(tv.core.requests(LGURI.switchInput).count == 1)
    }

    /// A link that ends while the switch waits for its answer gives `unreachable` (no answer in
    /// time gives `timedOut`: `LGCommandTests.mapsFailedRequests`).
    @Test func aSwitchCutOffByADropIsUnreachable() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        tv.core.update { $0.silentURIs = [LGURI.switchInput] }
        let switching = Task { try await controller.perform(.switchInput(id: "HDMI_3")) }
        let deadline = ContinuousClock.now + .seconds(10)
        while tv.core.requests(LGURI.switchInput).isEmpty, ContinuousClock.now < deadline {
            await Task.yield()
        }
        #expect(tv.core.requests(LGURI.switchInput).count == 1)
        tv.core.drop()
        let result = await switching.result
        #expect(throws: TVError.unreachable) { try result.get() }
    }

    /// The input on screen is the input whose `appId` is the foreground app. Any other app, an app
    /// id no input has, or the home screen (no app id) gives nil (lg.md section 7.3).
    @Test func theInputOnScreenIsCurrent() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        #expect(await controller.state.currentInputID == nil)
        let frames = try LGFixtures.frames("subscriptions.json", "foreground-app.after-switchInput", from: "tv")
        let onHDMI2 = try #require(frames.last?["payload"])
        tv.core.push(LGURI.getForegroundAppInfo, payload: onHDMI2)
        try await controller.perform(.setMute(false))
        #expect(await controller.state.currentInputID == "HDMI_2")
        let inputs = try await controller.inputs()
        #expect(inputs.map(\.id).contains("HDMI_2"))
        for appID in ["netflix", "com.webos.app.hdmi9", ""] {
            tv.core.push(LGURI.getForegroundAppInfo, payload: onHDMI2.setting("appId", to: .string(appID)))
            try await controller.perform(.setMute(false))
            let state = await controller.state
            let shown: String? = appID.isEmpty ? nil : appID
            #expect(state.foregroundAppID == shown)
            #expect(state.currentInputID == nil, "\(appID)")
        }
    }

    /// Only an input's own app id makes it current: one without an app id, or with one that is not
    /// a usable identifier, never is.
    @Test func theCurrentInputComesFromTheList() throws {
        let payload = try LGFixtures.replyPayload("ssap-tv.json", "getExternalInputList")
        let devices = try #require(LGInputs.devices(from: payload))
        let apps = (1...4).map { Optional("com.webos.app.hdmi\($0)") }
        #expect(devices.map(\.appID) == apps)
        #expect(LGInputs.current(in: devices, foregroundAppID: "com.webos.app.hdmi3") == "HDMI_3")
        #expect(LGInputs.current(in: devices, foregroundAppID: "com.webos.app.hdmi9") == nil)
        #expect(LGInputs.current(in: devices, foregroundAppID: nil) == nil)
        #expect(LGInputs.current(in: nil, foregroundAppID: "com.webos.app.hdmi1") == nil)
        let bare: JSONValue = [["id": "HDMI_1", "label": "PC"], ["id": "HDMI_2", "appId": "bad\u{7}app"]]
        let unusable = try #require(LGInputs.devices(from: ["devices": bare]))
        #expect(unusable.map(\.input.id) == ["HDMI_1", "HDMI_2"])
        #expect(unusable.allSatisfy { $0.appID == nil })
        #expect(LGInputs.current(in: unusable, foregroundAppID: "bad\u{7}app") == nil)
    }

    /// A TV paired before whose `hello` reports `release` (nil: no `deviceOSReleaseVersion`).
    static func connected(release: String?) async throws -> (tv: FakeLGTV, controller: LGWebOSController) {
        var options = try FakeLGTV.Options.webOS26()
        if let release {
            options.hello = options.hello.setting("deviceOSReleaseVersion", to: .string(release))
        } else {
            options.hello = options.hello.removing("deviceOSReleaseVersion")
        }
        return try await FakeLGTV.connected(options)
    }
}
