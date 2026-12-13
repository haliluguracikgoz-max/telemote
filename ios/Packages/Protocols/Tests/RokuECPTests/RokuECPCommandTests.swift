import Foundation
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import RokuECP

/// Commands, lists and icons against a connected Roku TV.
@Suite struct RokuECPCommandTests {
    private static func audioDevice(volume: Int, muted: Bool) -> FixtureTV.Answer {
        let body = "<audio-device><global><muted>\(muted)</muted><volume>\(volume)</volume></global></audio-device>"
        return .body(status: 200, body: body)
    }

    @Test func keysUseKeypressAndNativeHolds() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        try await controller.perform(.key(.select, .tap))
        try await controller.perform(.key(.right, .down))
        try await controller.perform(.key(.right, .up))
        try await controller.perform(.key(.playPause, .tap))
        try await controller.perform(.key(.skipBackward, .tap))
        try await controller.perform(.key(.info, .tap))
        let expected = [
            "POST /keypress/Select", "POST /keydown/Right", "POST /keyup/Right", "POST /keypress/Play",
            "POST /keypress/InstantReplay", "POST /keypress/Info",
        ]
        #expect(tv.log == expected)
    }

    @Test func refusesKeysTheTVDoesNotHave() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        for key in [RemoteKey.digit1, .red, .search, .menu, .stop, .pause, .buttonA, .guide] {
            await #expect(throws: TVError.unsupported) { try await controller.perform(.key(key, .tap)) }
        }
        // Select has no native hold.
        await #expect(throws: TVError.unsupported) { try await controller.perform(.key(.select, .down)) }
        #expect(tv.log.isEmpty)
        #expect(await controller.state.connection == .connected)
    }

    @Test func aKeyTheTVRejectsIsWithdrawn() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        tv.respond(to: "POST /keypress/InstantReplay", with: .fixture("keypress-unknown-key"))
        await #expect(throws: TVError.unsupported) { try await controller.perform(.key(.skipBackward, .tap)) }
        let state = await controller.state
        #expect(!state.supportedKeys.contains(.skipBackward))
        #expect(state.connection == .connected)
    }

    @Test func typesTextOneCharacterAtATime() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        try await controller.perform(.text("e\u{301}€ a"))
        try await controller.perform(.deleteBackward(count: 2))
        try await controller.perform(.submitText)
        let expected = [
            "POST /keypress/Lit_%C3%A9", "POST /keypress/Lit_%E2%82%AC", "POST /keypress/Lit_%20",
            "POST /keypress/Lit_a", "POST /keypress/Backspace", "POST /keypress/Backspace", "POST /keypress/Enter",
        ]
        #expect(tv.log == expected)
        let tooLong = String(repeating: "a", count: Command.Limits.maximumTextLength + 1)
        await #expect(throws: TVError.unsupported) { try await controller.perform(.text(tooLong)) }
        await #expect(throws: TVError.unsupported) { try await controller.perform(.deleteBackward(count: 0)) }
        #expect(tv.log.count == expected.count)
    }

    @Test func launchesAppsWithDeepLinks() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        try await controller.perform(.launchApp(id: "837", deepLink: nil))
        let reserved = "contentId=s1%3Ae2%20%26%20more%2Fx%3Fy%3Dz&mediaType=series"
        try await controller.perform(.launchApp(id: "12", deepLink: reserved))
        try await controller.perform(.launchApp(id: "151908", deepLink: "a1b2c3d4e5f60718"))
        let expected = [
            "POST /launch/837", "POST /launch/12?" + reserved, "POST /launch/151908?contentId=a1b2c3d4e5f60718",
        ]
        #expect(tv.log == expected)
        #expect(await controller.state.foregroundAppID == "151908")
        try await controller.perform(.key(.home, .tap))
        #expect(await controller.state.foregroundAppID == nil)
    }

    @Test func launchingAnAppThatIsNotInstalledIsUnsupported() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        tv.respond(to: "POST /launch/99999", with: .fixture("launch-not-installed"))
        let notInstalled = Command.launchApp(id: "99999", deepLink: nil)
        await #expect(throws: TVError.unsupported) { try await controller.perform(notInstalled) }
        await #expect(throws: TVError.unsupported) { try await controller.perform(.launchApp(id: "", deepLink: nil)) }
        #expect(await controller.state.connection == .connected)
    }

    @Test func listsAppsInputsAndChannels() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        let apps = try await controller.apps()
        #expect(apps.map(\.id) == ["12", "837", "13", "151908", "41468", "74519", "600001"])
        let netflix = TVApp(id: "12", name: "Netflix", iconURL: URL(string: FixtureTV.origin + "/query/icon/12"))
        #expect(apps.first == netflix)
        #expect(apps.map(\.name).contains("Tubi - Free Movies & TV"))
        #expect(apps.last?.name == "Müzik Dünyası")
        let inputs = try await controller.inputs()
        let expectedInputs = [
            TVInput(id: "tvinput.dtv", name: "Live TV"),
            TVInput(id: "tvinput.hdmi1", name: "Game console"),
            TVInput(id: "tvinput.hdmi2", name: "HDMI 2"),
            TVInput(id: "tvinput.hdmi3", name: "HDMI 3"),
            TVInput(id: "tvinput.cvbs", name: "AV"),
        ]
        #expect(inputs == expectedInputs)
        let channels = try await controller.channels()
        // 9.1 is hidden by the user.
        let expectedChannels = [
            TVChannel(id: "2.1", number: "2.1", name: "WTLM-HD"),
            TVChannel(id: "2.2", number: "2.2", name: "WTLM-SD"),
            TVChannel(id: "7.1", number: "7.1", name: "Metro News"),
            TVChannel(id: "11.1", number: "11.1", name: "Arts & Science"),
        ]
        #expect(channels == expectedChannels)
        #expect(tv.log == ["GET /query/apps", "GET /query/apps", "GET /query/tv-channels"])
    }

    @Test func switchesInputsAndChannels() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        try await controller.perform(.switchInput(id: "tvinput.hdmi2"))
        #expect(await controller.state.foregroundAppID == "tvinput.hdmi2")
        try await controller.perform(.openChannel(id: "7.1"))
        #expect(tv.log == ["POST /launch/tvinput.hdmi2", "POST /launch/tvinput.dtv?ch=7.1"])
        #expect(await controller.state.foregroundAppID == "tvinput.dtv")
        await #expect(throws: TVError.unsupported) { try await controller.perform(.switchInput(id: "12")) }
    }

    @Test func setsMuteFromTheReportedState() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        tv.respond(to: "GET /query/audio-device", with: Self.audioDevice(volume: 23, muted: true))
        try await controller.perform(.setMute(true))
        // Already muted: nothing to send.
        try await controller.perform(.setMute(true))
        #expect(tv.log == ["POST /keypress/VolumeMute", "GET /query/audio-device"])
        #expect(await controller.state.volume == VolumeState(level: 23, isMuted: true))
        // ECP has no volume level.
        await #expect(throws: TVError.unsupported) { try await controller.perform(.setVolume(40)) }
    }

    @Test func readsTheVolumeAgainAfterVolumeKeys() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        tv.respond(to: "GET /query/audio-device", with: Self.audioDevice(volume: 24, muted: false))
        try await controller.perform(.key(.volumeUp, .down))
        try await controller.perform(.key(.volumeUp, .up))
        #expect(tv.log == ["POST /keydown/VolumeUp", "POST /keyup/VolumeUp", "GET /query/audio-device"])
        #expect(await controller.state.volume?.level == 24)
    }

    @Test func unsupportedCommandsSendNothing() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        let commands: [Command] = [
            .setVolume(10), .screenOff, .pointerMove(dx: 1, dy: 1), .pointerClick, .pointerScroll(dx: 0, dy: 1),
        ]
        for command in commands {
            await #expect(throws: TVError.unsupported) { try await controller.perform(command) }
        }
        #expect(tv.log.isEmpty)
    }

    @Test func fetchesAppIconsAsImages() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        let icon = try await controller.iconData(forApp: "12")
        #expect(icon.prefix(4) == Data([0x89, 0x50, 0x4E, 0x47]))
        await #expect(throws: TVError.unsupported) { try await controller.iconData(forApp: "99999") }
        tv.respond(to: "GET /query/icon/837", with: .body(status: 200, body: "<html></html>"))
        let error = await #expect(throws: TVError.self) { try await controller.iconData(forApp: "837") }
        #expect(error?.isProtocolViolation == true)
        #expect(await controller.state.connection == .connected)
    }

    @Test func readsTheActiveAppAndMediaPlayer() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        tv.respond(to: "GET /query/active-app", with: .fixture("active-app-input"))
        tv.respond(to: "GET /query/media-player", with: .fixture("media-player-play"))
        let activeApp = try await controller.activeApp()
        #expect(activeApp.appId == "tvinput.hdmi1")
        #expect(await controller.state.foregroundAppID == "tvinput.hdmi1")
        let player = try await controller.mediaPlayer()
        #expect(player.state == .play)
    }

    @Test func requestsUseTheIPLiteralAndEmptyCommandBodies() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        try await controller.perform(.key(.home, .tap))
        let command = try #require(tv.http.requests.last)
        #expect(command.method == .post)
        #expect(command.url.absoluteString == FixtureTV.origin + "/keypress/Home")
        #expect(command.body == Data())
        #expect(command.headers.isEmpty)
        #expect(command.timeout == .seconds(2))
        let query = try #require(tv.http.requests.first)
        #expect(query.method == .get)
        #expect(query.body == nil)
        #expect(query.timeout == .seconds(3))
        #expect(query.maximumResponseBytes == 1_048_576)
    }

    @Test func performConnectsFirstWhenNeeded() async throws {
        let tv = try FixtureTV()
        let controller = tv.controller()
        try await controller.perform(.key(.home, .tap))
        #expect(await controller.state.connection == .connected)
        #expect(tv.log.first == "GET /query/device-info")
        #expect(tv.log.last == "POST /keypress/Home")
    }

    @Test func sendsOneCommandAtATime() async throws {
        let tv = try FixtureTV(.init(latency: .milliseconds(3)))
        let controller = try await tv.connectedController()
        try await withThrowingTaskGroup(of: Void.self) { group in
            for _ in 0..<8 {
                group.addTask {
                    try await controller.perform(.key(.select, .tap))
                }
            }
            try await group.waitForAll()
        }
        #expect(tv.log.count == 8)
        #expect(tv.maximumConcurrentRequests == 1)
    }

    @Test func disconnectReleasesHeldKeys() async throws {
        let tv = try FixtureTV()
        let controller = try await tv.connectedController()
        try await controller.perform(.key(.right, .down))
        await controller.disconnect()
        #expect(tv.log == ["POST /keydown/Right", "POST /keyup/Right"])
        #expect(await controller.state == ControllerState(connection: .disconnected))
    }

    @Test(.timeLimit(.minutes(1)))
    func disconnectStopsTypingAndCancelsWaitingCommands() async throws {
        let tv = try FixtureTV(.init(latency: .milliseconds(20)))
        let controller = try await tv.connectedController()
        let typing = Task {
            try await controller.perform(.text("abcdefgh"))
        }
        while !tv.log.contains(where: { $0.hasPrefix("POST /keypress/Lit_") }) {
            try await Task.sleep(for: .milliseconds(2))
        }
        await controller.disconnect()
        await #expect(throws: TVError.cancelled) { try await typing.value }
        #expect(tv.log.count < 8)
        #expect(await controller.state.connection == .disconnected)
    }
}
