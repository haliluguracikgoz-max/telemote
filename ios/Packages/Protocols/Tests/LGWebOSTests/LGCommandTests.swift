import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import LGWebOS

/// A command and the fixture case whose client frame it must send.
struct FrameCase: Sendable, CustomTestStringConvertible {
    var command: Command
    var file: String
    var name: String

    var testDescription: String { "\(command) sends \(name)" }
}

@Suite("LG commands", .timeLimit(.minutes(1)))
struct LGCommandTests {
    static let youTubeLink = "https://www.youtube.com/watch?v=aqz-KE-bpKQ"

    static let frameCases: [FrameCase] = [
        FrameCase(command: .key(.volumeUp, .tap), file: "ssap-audio.json", name: "volumeUp"),
        FrameCase(command: .key(.volumeDown, .tap), file: "ssap-audio.json", name: "volumeDown"),
        FrameCase(command: .setVolume(12), file: "ssap-audio.json", name: "setVolume"),
        FrameCase(command: .setMute(true), file: "ssap-audio.json", name: "setMute"),
        // The TV reported the sound on: mute toggles it off.
        FrameCase(command: .key(.mute, .tap), file: "ssap-audio.json", name: "setMute"),
        FrameCase(command: .launchApp(id: "netflix", deepLink: nil), file: "ssap-apps.json", name: "launch"),
        FrameCase(
            command: .launchApp(id: "youtube.leanback.v4", deepLink: youTubeLink),
            file: "ssap-apps.json",
            name: "launch.with-params"
        ),
        FrameCase(command: .switchInput(id: "HDMI_2"), file: "ssap-tv.json", name: "switchInput"),
        FrameCase(command: .openChannel(id: "1_31_16_16_3_516_8443"), file: "ssap-tv.json", name: "openChannel.by-id"),
        FrameCase(command: .text("abc"), file: "ssap-ime.json", name: "insertText"),
        FrameCase(command: .text("İstanbul çğıöşü مرحبا"), file: "ssap-ime.json", name: "insertText.unicode"),
        FrameCase(command: .deleteBackward(count: 3), file: "ssap-ime.json", name: "deleteCharacters"),
        FrameCase(command: .submitText, file: "ssap-ime.json", name: "sendEnterKey"),
        FrameCase(command: .screenOff, file: "ssap-power.json", name: "turnOffScreen"),
        FrameCase(command: .powerOff, file: "ssap-power.json", name: "turnOff"),
        FrameCase(command: .key(.power, .tap), file: "ssap-power.json", name: "turnOff"),
        FrameCase(command: .key(.powerOff, .tap), file: "ssap-power.json", name: "turnOff"),
    ]

    @Test(arguments: LGCommandTests.frameCases)
    func sendsTheFixtureFrame(_ testCase: FrameCase) async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        let before = tv.core.received.count
        try await controller.perform(testCase.command)
        let requests = tv.core.received.dropFirst(before).filter { $0["type"]?.stringValue == "request" }
        let expected = try LGFixtures.request(testCase.file, testCase.name)
        #expect(requests.count == 1)
        #expect(requests.last?.removing("id") == expected.removing("id"))
    }

    @Test func refusesWhatTheTVCannotDo() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        let before = tv.core.received.count
        let commands: [Command] = [
            .key(.up, .down),
            .key(.search, .tap),
            .key(.playPause, .tap),
            .deleteBackward(count: 0),
            .text(String(repeating: "a", count: 1_001)),
            .launchApp(id: "", deepLink: nil),
            .switchInput(id: "bad\u{7}id"),
            .openChannel(id: String(repeating: "1", count: 513)),
        ]
        for command in commands {
            await #expect(throws: TVError.unsupported, "\(command)") {
                try await controller.perform(command)
            }
        }
        #expect(tv.core.received.count == before)
        #expect(tv.core.pointerTexts.isEmpty)
    }

    @Test func mapsFailedRequests() async throws {
        var timing = LGTiming()
        timing.commandTimeout = .milliseconds(200)
        let (tv, controller) = try await FakeLGTV.connected(timing: timing)
        let missing = try LGFixtures.reply("errors.json", "404.no-such-service")
        let refused = try LGFixtures.reply("errors.json", "response.returnValue-false")
        tv.core.update { options in
            options.replies[LGURI.launch] = missing
            options.replies[LGURI.setMute] = refused
            options.silentURIs = [LGURI.switchInput]
        }
        await #expect(throws: TVError.unsupported) {
            try await controller.perform(.launchApp(id: "netflix", deepLink: nil))
        }
        await #expect(throws: TVError.protocolViolation("SSAP request failed")) {
            try await controller.perform(.setMute(true))
        }
        await #expect(throws: TVError.timedOut) {
            try await controller.perform(.switchInput(id: "HDMI_2"))
        }
        #expect(await controller.state.connection == .connected)
    }
}

@Suite("LG pointer commands", .timeLimit(.minutes(1)))
struct LGPointerCommandTests {
    @Test func buttonsGoToThePointerSocket() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        let before = tv.core.received.count
        let keys: [RemoteKey] = [.up, .down, .left, .right, .select, .back, .home, .digit5, .red]
        for key in keys {
            try await controller.perform(.key(key, .tap))
        }
        let expected = try LGFixtures.texts("pointer.json", "session.buttons", from: "client", on: "pointer")
        #expect(tv.core.pointerTexts == expected)
        #expect(tv.core.received.count == before)
    }

    @Test func movesClicksAndScrolls() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        try await controller.perform(.pointerMove(dx: 10, dy: -5))
        try await controller.perform(.pointerClick)
        try await controller.perform(.pointerScroll(dx: 0, dy: 3))
        let session = try LGFixtures.texts("pointer.json", "session.pointer", from: "client", on: "pointer")
        // The fixture's second move drags; commands never do.
        let expected = session.enumerated().filter { $0.offset != 1 }.map(\.element)
        #expect(tv.core.pointerTexts == expected)
    }

    @Test func fractionsWaitForWholePixels() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        try await controller.perform(.pointerMove(dx: 0.5, dy: 0.25))
        try await controller.perform(.pointerMove(dx: 0.75, dy: 0.25))
        try await controller.perform(.pointerScroll(dx: 0.25, dy: -0.25))
        #expect(tv.core.pointerTexts == [LGPointerMessage.move(dx: 1, dy: 0, drag: false).text])
    }

    @Test func reopensAClosedPointerSocket() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        let first = try #require(tv.core.latestPointer)
        await first.close()
        while await controller.link?.pointer != nil {
            await Task.yield()
        }
        try await controller.perform(.key(.home, .tap))
        #expect(tv.core.pointerCount == 2)
        #expect(tv.core.latestPointer?.sentText == [LGPointerMessage.button("HOME").text])
        #expect(tv.core.requests(LGURI.getPointerInputSocket).count == 2)
    }

    @Test func withoutThePointerSocketSomeKeysUseSSAP() async throws {
        var options = try FakeLGTV.Options.webOS26()
        let refused = try LGFixtures.reply("pointer.json", "getPointerInputSocket.missing-permission")
        options.replies[LGURI.getPointerInputSocket] = refused
        let (tv, controller) = try await FakeLGTV.connected(options)
        let state = await controller.state
        #expect(!state.capabilities.contains(.dpad))
        #expect(!state.capabilities.contains(.pointer))
        #expect(state.capabilities.isSuperset(of: [.channel, .mediaTransport]))
        let keys: Set<RemoteKey> = [
            .volumeUp, .volumeDown, .mute, .power, .powerOff, .channelUp, .channelDown, .play, .pause, .stop,
            .rewind, .fastForward,
        ]
        #expect(state.supportedKeys == keys)
        try await controller.perform(.key(.play, .tap))
        try await controller.perform(.key(.channelUp, .tap))
        #expect(tv.core.requests(LGURI.mediaPlay).count == 1)
        #expect(tv.core.requests(LGURI.channelUp).count == 1)
        await #expect(throws: TVError.unsupported) {
            try await controller.perform(.key(.home, .tap))
        }
        await #expect(throws: TVError.unsupported) {
            try await controller.perform(.pointerClick)
        }
        #expect(tv.core.requests(LGURI.getPointerInputSocket).count == 1)
        #expect(tv.core.pointerCount == 0)
    }

    @Test func ignoresAPointerSocketOnAnotherHost() async throws {
        var options = try FakeLGTV.Options.webOS26()
        let reply = try LGFixtures.reply("pointer.json", "getPointerInputSocket.wss")
        let elsewhere: FixtureJSON = [
            "returnValue": true,
            "socketPath": "wss://203.0.113.7:3001/resources/0123456789abcdef/netinput.pointer.sock",
        ]
        options.replies[LGURI.getPointerInputSocket] = reply.setting("payload", to: elsewhere)
        let (tv, controller) = try await FakeLGTV.connected(options)
        let state = await controller.state
        #expect(!state.capabilities.contains(.pointer))
        #expect(tv.core.pointerCount == 0)
        #expect(tv.core.urls.allSatisfy { $0.absoluteString.hasPrefix("wss://192.168.1.50:") })
    }

    @Test func mutesWithTheButtonWhenTheStateIsUnknown() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.replies[LGURI.getVolume] = nil
        let (tv, controller) = try await FakeLGTV.connected(options)
        let state = await controller.state
        #expect(state.volume == nil)
        try await controller.perform(.key(.mute, .tap))
        #expect(tv.core.pointerTexts == [LGPointerMessage.button("MUTE").text])
        #expect(tv.core.requests(LGURI.setMute).isEmpty)
    }
}

@Suite("LG power", .timeLimit(.minutes(1)))
struct LGPowerTests {
    @Test func wakesATVInStandby() async throws {
        let device = FakeLGTV.device(macAddress: LGFixtures.wiredMAC)
        let (tv, controller) = try await FakeLGTV.connected(device: device)
        let standby = try LGFixtures.frames("subscriptions.json", "power-state.quick-start", from: "tv")
        tv.core.push(LGURI.getPowerState, payload: try #require(standby.last?["payload"]))
        try await controller.perform(.setMute(false))
        let before = tv.core.received.count
        try await controller.perform(.key(.power, .tap))
        #expect(tv.core.received.count == before)
        let wired = try Self.magicPacket("magic-packet.wired")
        let wifi = try Self.magicPacket("magic-packet.wifi")
        let sent = tv.datagrams.sent
        #expect(sent.map(\.payload) == Array(repeating: wired, count: 6) + Array(repeating: wifi, count: 6))
        #expect(sent.allSatisfy { $0.host == LGFixtures.tvHost })
        let ports: [UInt16] = [9, 7, 9, 7, 9, 7]
        #expect(sent.map(\.port) == ports + ports)
        #expect(tv.datagrams.broadcasts.isEmpty)
    }

    @Test func needsAnAddressToWake() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.replies[LGURI.getNetworkInfo] = nil
        let (tv, controller) = try await FakeLGTV.connected(options)
        let standby = try LGFixtures.frames("subscriptions.json", "power-state.turn-off", from: "tv")
        tv.core.push(LGURI.getPowerState, payload: try #require(standby.last?["payload"]))
        try await controller.perform(.setMute(false))
        await #expect(throws: TVError.unsupported) {
            try await controller.perform(.powerOn)
        }
        #expect(tv.datagrams.sent.isEmpty)
        let state = await controller.state
        #expect(!state.capabilities.contains(.powerOn))
    }

    @Test func turnsTheScreenBackOn() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        try await controller.perform(.powerOn)
        #expect(tv.core.requests(LGURI.turnOnScreen).isEmpty)
        try await controller.perform(.screenOff)
        try await controller.perform(.powerOn)
        #expect(tv.core.requests(LGURI.turnOnScreen).count == 1)
        // A screen that is already on answers -102: still a success.
        let alreadyOn = try LGFixtures.reply("ssap-power.json", "turnOnScreen.already-on")
        tv.core.update { $0.replies[LGURI.turnOnScreen] = alreadyOn }
        try await controller.perform(.screenOff)
        try await controller.perform(.powerOn)
        try await controller.perform(.powerOn)
        #expect(tv.core.requests(LGURI.turnOnScreen).count == 2)
        #expect(tv.datagrams.sent.isEmpty)
    }

    @Test func usesTheOlderScreenServiceOnWebOS4() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.hello = options.hello.setting("deviceOSReleaseVersion", to: "4.4.3")
        options.replies[LGURI.turnOffScreen] = try LGFixtures.reply("ssap-power.json", "turnOffScreen.legacy-404")
        options.replies[LGURI.legacyTurnOffScreen] = try LGFixtures.reply("ssap-power.json", "tv.power.turnOffScreen")
        let (tv, controller) = try await FakeLGTV.connected(options)
        try await controller.perform(.screenOff)
        try await controller.perform(.screenOff)
        #expect(tv.core.requests(LGURI.turnOffScreen).count == 1)
        let legacy = tv.core.requests(LGURI.legacyTurnOffScreen)
        let expected = try LGFixtures.request("ssap-power.json", "tv.power.turnOffScreen")
        #expect(legacy.count == 2)
        #expect(legacy.first?.removing("id") == expected.removing("id"))
    }

    @Test func noScreenOffBeforeWebOS4() async throws {
        var options = try FakeLGTV.Options.webOS26()
        options.hello = options.hello.setting("deviceOSReleaseVersion", to: "3.5.0")
        let (tv, controller) = try await FakeLGTV.connected(options)
        let state = await controller.state
        #expect(!state.capabilities.contains(.screenOff))
        await #expect(throws: TVError.unsupported) {
            try await controller.perform(.screenOff)
        }
        #expect(tv.core.requests(LGURI.turnOffScreen).isEmpty)
    }

    static func magicPacket(_ name: String) throws -> Data {
        let step = try #require(try LGFixtures.steps("wol.json", name).first)
        return try Fixtures.bytes(hex: try #require(step["hex"]?.stringValue))
    }
}

@Suite("LG lists and updates", .timeLimit(.minutes(1)))
struct LGListTests {
    @Test func listsAppsInputsAndChannels() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        let apps = try await controller.apps()
        #expect(apps.map(\.id) == ["com.webos.app.livetv", "netflix", "youtube.leanback.v4", "com.webos.app.browser"])
        let inputs = try await controller.inputs()
        #expect(inputs.map(\.name) == ["PC", "HDMI 2", "HDMI 3", "HDMI 4"])
        let channels = try await controller.channels()
        #expect(channels.map(\.number) == ["14", "15", "16"])
        #expect(tv.core.requests(LGURI.listLaunchPoints).count == 1)
        #expect(tv.core.requests(LGURI.getExternalInputList).count == 1)
        #expect(tv.core.requests(LGURI.getChannelList).count == 1)
    }

    @Test func asksForChannelsOnlyInLiveTV() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        let frames = try LGFixtures.frames("subscriptions.json", "foreground-app.after-launch", from: "tv")
        tv.core.push(LGURI.getForegroundAppInfo, payload: try #require(frames.last?["payload"]))
        try await controller.perform(.setMute(false))
        let state = await controller.state
        #expect(state.foregroundAppID == "netflix")
        #expect(!state.capabilities.contains(.channelList))
        await #expect(throws: TVError.unsupported) {
            _ = try await controller.channels()
        }
        #expect(tv.core.requests(LGURI.getChannelList).isEmpty)
    }

    @Test func followsLaunchPointChanges() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        let delta = try LGFixtures.frames("subscriptions.json", "launch-points.delta", from: "tv")
        tv.core.push(LGURI.listLaunchPoints, payload: try #require(delta.last?["payload"]))
        try await controller.perform(.setMute(false))
        let apps = try await controller.apps()
        #expect(apps.map(\.id) == ["com.webos.app.livetv", "netflix", "com.webos.app.browser"])
        let added: FixtureJSON = ["id": "com.example.tv", "title": "Example", "change": "added", "returnValue": true]
        tv.core.push(LGURI.listLaunchPoints, payload: added)
        try await controller.perform(.setMute(false))
        #expect(try await controller.apps().last == TVApp(id: "com.example.tv", name: "Example"))
    }

    @Test func followsTheVolume() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        let updates = try LGFixtures.frames("subscriptions.json", "volume.updates", from: "tv")
        tv.core.push(LGURI.getVolume, payload: try #require(updates.dropFirst().first?["payload"]))
        let state = await waitForState(controller) { $0.volume?.level == 10 }
        #expect(state?.volume == VolumeState(level: 10, isMuted: false))
    }

    @Test func externalSpeakersOnlyStep() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        let status: FixtureJSON = ["volume": -1, "muteStatus": false, "adjustVolume": false, "maxVolume": 100]
        tv.core.push(LGURI.getVolume, payload: ["volumeStatus": status, "returnValue": true])
        try await controller.perform(.key(.volumeUp, .tap))
        let state = await controller.state
        #expect(state.volume == VolumeState(level: nil, isMuted: false))
        #expect(!state.capabilities.contains(.absoluteVolume))
        await #expect(throws: TVError.unsupported) {
            try await controller.perform(.setVolume(20))
        }
    }

    @Test func followsTextFocusOnceTheKeyboardIsUsed() async throws {
        let (tv, controller) = try await FakeLGTV.connected()
        #expect(tv.core.requests(LGURI.registerRemoteKeyboard).isEmpty)
        try await controller.perform(.text("abc"))
        try await controller.perform(.submitText)
        #expect(tv.core.requests(LGURI.registerRemoteKeyboard).count == 1)
        let frames = try LGFixtures.frames("ssap-ime.json", "registerRemoteKeyboard", from: "tv")
        tv.core.push(LGURI.registerRemoteKeyboard, payload: try #require(frames.last?["payload"]))
        let state = await waitForState(controller) { $0.isTextInputFocused }
        #expect(state?.isTextInputFocused == true)
    }
}
