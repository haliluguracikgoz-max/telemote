import Foundation
import RemoteCore
import Testing

@testable import AndroidTVRemote

@Suite("Android TV control session")
struct RemoteSessionTests {
    private static func receive(_ ids: [String], into session: inout RemoteSession) throws -> [String] {
        var replies: [String] = []
        for id in ids {
            let message = try RemoteMessage(serialized: AndroidTVFixtures.controlMessage(id).payload)
            replies += session.receive(message).map { Hex.string($0.serialized) }
        }
        return replies
    }

    private static func connectedSession(features: Int32 = 639) -> RemoteSession {
        var session = RemoteSession(client: AndroidTVRemoteController.clientInfo)
        _ = session.receive(RemoteMessage(configure: RemoteConfigure(code1: features)))
        _ = session.receive(RemoteMessage(start: RemoteStart(started: true)))
        return session
    }

    @Test func theTypicalSequenceGetsTheFixtureReplies() throws {
        let file = try AndroidTVFixtures.controlFile()
        var session = RemoteSession(client: AndroidTVRemoteController.clientInfo)
        var replies: [String] = []
        var expected: [String] = []
        for id in file.typicalSequence {
            let fixture = try #require(file.messages.first(where: { $0.id == id }))
            if fixture.isFromTV {
                let message = try RemoteMessage(serialized: fixture.payload)
                replies += session.receive(message).map { Hex.string($0.serialized) }
            } else {
                expected.append(fixture.payloadHex)
            }
        }
        #expect(replies == expected)
        #expect(session.isReady)
        #expect(session.isPoweredOn == true)
        #expect(session.negotiated == RemoteFeatures.requested)
        let state = session.controllerState(connection: .connected)
        #expect(state.capabilities.isSuperset(of: [.dpad, .volume, .mute, .keyboard, .appLaunch, .deepLink]))
        #expect(!state.capabilities.contains(.absoluteVolume))
        #expect(!state.capabilities.contains(.appList))
        #expect(!state.capabilities.contains(.powerOn))
        // No input key, list or switch: Remote v2 cannot read a TV's inputs (androidtv.md §7.9, #27).
        #expect(!state.capabilities.contains(.inputList))
        #expect(!state.capabilities.contains(.inputSwitch))
        #expect(state.currentInputID == nil)
        #expect(state.supportedKeys == AndroidKeyCode.supportedKeys)
        #expect(state.holdableKeys == AndroidKeyCode.supportedKeys)
        #expect(state.volume == VolumeState(level: 10, isMuted: false))
        #expect(state.foregroundAppID == "com.google.android.youtube.tv")
    }

    @Test func featuresAreWhatBothSidesSupport() {
        // A TV without PING (622, wiki capture): no ping bit, the rest stays.
        let session = Self.connectedSession(features: 622)
        #expect(session.negotiated == [.key, .ime, .power, .volume, .appLink])
        // A TV with keys only: no keyboard, no app links.
        let keysOnly = Self.connectedSession(features: 3)
        #expect(keysOnly.negotiated == [.ping, .key])
        let state = keysOnly.controllerState(connection: .connected)
        #expect(!state.capabilities.contains(.keyboard))
        #expect(!state.capabilities.contains(.appLaunch))
        #expect(state.capabilities.contains(.dpad))
        // Before the TV's configure nothing is negotiated.
        let fresh = RemoteSession(client: AndroidTVRemoteController.clientInfo)
        #expect(fresh.negotiated.isEmpty)
        #expect(fresh.controllerState(connection: .connecting).supportedKeys.isEmpty)
    }

    @Test func setActiveAnswersWithTheNegotiatedBits() {
        var session = Self.connectedSession(features: 622)
        let replies = session.receive(RemoteMessage(setActive: RemoteSetActive()))
        #expect(replies == [RemoteMessage(setActive: RemoteSetActive(active: 614))])
    }

    @Test func pingsAreAnsweredWithVal1() {
        var session = Self.connectedSession()
        let replies = session.receive(RemoteMessage(pingRequest: RemotePingRequest(val1: -7, val2: 99)))
        #expect(replies == [RemoteMessage(pingResponse: RemotePingResponse(val1: -7))])
    }

    @Test func volumeReportsBecomePercentages() {
        func level(_ value: UInt32, of maximum: UInt32, muted: Bool = false) -> VolumeState? {
            RemoteSession.volumeState(
                from: RemoteSetVolumeLevel(volumeMax: maximum, volumeLevel: value, volumeMuted: muted)
            )
        }
        #expect(level(74, of: 100) == VolumeState(level: 74, isMuted: false))
        #expect(level(7, of: 15) == VolumeState(level: 47, isMuted: false))
        #expect(level(30, of: 15, muted: true) == VolumeState(level: 100, isMuted: true))
        #expect(level(5, of: 0) == nil)
        #expect(level(UInt32.max, of: UInt32.max) == VolumeState(level: 100, isMuted: false))
    }

    @Test func aReportWithoutMaximumShowsNoVolume() throws {
        var session = Self.connectedSession()
        _ = try Self.receive(["tv2c_volume"], into: &session)
        #expect(session.volume?.level == 10)
        let noLevel = try RemoteMessage(serialized: Hex.bytes("92030f0809100a1a0754504d313731452001"))
        _ = session.receive(noLevel)
        #expect(session.volume == nil)
    }

    @Test func remoteStartTracksPower() throws {
        var session = Self.connectedSession()
        _ = try Self.receive(["tv2c_start_off"], into: &session)
        #expect(session.isPoweredOn == false)
        _ = try Self.receive(["tv2c_start_on"], into: &session)
        #expect(session.isPoweredOn == true)
    }

    @Test func imeCountersFollowTheTextField() throws {
        var session = Self.connectedSession()
        _ = try Self.receive(["tv2c_ime_key_inject_text_field", "tv2c_ime_batch_edit_decoy"], into: &session)
        #expect(session.isTextInputFocused)
        #expect(session.ime.imeCounter == 5)
        #expect(session.ime.fieldCounter == 68)
        #expect(session.foregroundAppID == "com.google.android.katniss")
        _ = try Self.receive(["tv2c_ime_show_request"], into: &session)
        #expect(session.ime.fieldCounter == 71)
        // A new app without a text field: its counters are zero, so the decoy values count.
        _ = try Self.receive(["tv2c_ime_key_inject_app", "tv2c_ime_batch_edit_decoy"], into: &session)
        #expect(!session.isTextInputFocused)
        #expect(session.ime.imeCounter == 1)
        #expect(session.ime.fieldCounter == 3)
    }
}

@Suite("Android TV command encoding")
struct CommandEncoderTests {
    private static func session(features: Int32 = 639, volume: String? = "tv2c_volume") throws -> RemoteSession {
        var session = RemoteSession(client: AndroidTVRemoteController.clientInfo)
        _ = session.receive(RemoteMessage(configure: RemoteConfigure(code1: features)))
        _ = session.receive(RemoteMessage(start: RemoteStart(started: true)))
        if let volume {
            _ = session.receive(try RemoteMessage(serialized: AndroidTVFixtures.controlMessage(volume).payload))
        }
        return session
    }

    private static func hex(_ command: Command, in session: RemoteSession) throws -> [String] {
        try CommandEncoder.messages(for: command, in: session).map { Hex.string($0.serialized) }
    }

    @Test func keysUseShortAndLongPresses() throws {
        let session = try Self.session()
        #expect(try Self.hex(.key(.up, .tap), in: session) == ["520408131003"])
        #expect(try Self.hex(.key(.select, .down), in: session) == ["520408171001"])
        #expect(try Self.hex(.key(.select, .up), in: session) == ["520408171002"])
        #expect(try Self.hex(.key(.channelUp, .tap), in: session) == ["520508a6011003"])
        #expect(try Self.hex(.key(.search, .tap), in: session) == ["520408541003"])
    }

    @Test func keysWithoutATVCodeAreUnsupported() throws {
        let session = try Self.session()
        for key in [RemoteKey.exit, .previousChannel, .powerOn, .powerOff, .input] {
            #expect(!CommandEncoder.isEverSupported(.key(key, .tap)))
            #expect(throws: TVError.unsupported) {
                try CommandEncoder.messages(for: .key(key, .tap), in: session)
            }
        }
    }

    @Test func textGoesInOneBatchEditWithUTF16Positions() throws {
        var session = try Self.session()
        let setup = ["tv2c_ime_key_inject_text_field", "tv2c_ime_batch_edit_decoy"]
        for id in setup {
            _ = session.receive(try RemoteMessage(serialized: AndroidTVFixtures.controlMessage(id).payload))
        }
        let first = try AndroidTVFixtures.controlMessage("c2tv_ime_batch_edit").payloadHex
        #expect(try Self.hex(.text("stranger"), in: session) == [first])
        let shown = try AndroidTVFixtures.controlMessage("tv2c_ime_show_request").payload
        _ = session.receive(try RemoteMessage(serialized: shown))
        let unicode = try AndroidTVFixtures.controlMessage("c2tv_ime_batch_edit_unicode").payloadHex
        #expect(try Self.hex(.text("\u{015E}eker \u{1F36C}"), in: session) == [unicode])
        #expect(try Self.hex(.text(""), in: session).isEmpty)
        let tooLong = String(repeating: "a", count: Command.Limits.maximumTextLength + 1)
        #expect(throws: TVError.unsupported) {
            try CommandEncoder.messages(for: .text(tooLong), in: session)
        }
    }

    @Test func deletingAndSubmittingUseKeys() throws {
        let session = try Self.session()
        #expect(try Self.hex(.deleteBackward(count: 3), in: session) == Array(repeating: "520408431003", count: 3))
        #expect(try Self.hex(.deleteBackward(count: -2), in: session).isEmpty)
        #expect(try Self.hex(.deleteBackward(count: 5_000), in: session).count == Command.Limits.maximumDeleteCount)
        #expect(try Self.hex(.submitText, in: session) == ["520408421003"])
    }

    @Test func muteTogglesOnlyWhenTheStateDiffers() throws {
        let session = try Self.session()
        #expect(try Self.hex(.setMute(true), in: session) == ["520508a4011003"])
        #expect(try Self.hex(.setMute(false), in: session).isEmpty)
        let unknown = try Self.session(volume: nil)
        #expect(throws: TVError.unsupported) {
            try CommandEncoder.messages(for: .setMute(true), in: unknown)
        }
    }

    @Test func powerUsesThePowerKeyOnlyWhenNeeded() throws {
        var session = try Self.session()
        #expect(try Self.hex(.powerOn, in: session).isEmpty)
        #expect(try Self.hex(.powerOff, in: session) == ["5204081a1003"])
        _ = session.receive(RemoteMessage(start: RemoteStart(started: false)))
        #expect(try Self.hex(.powerOn, in: session) == ["5204081a1003"])
        #expect(try Self.hex(.powerOff, in: session).isEmpty)
    }

    @Test func appsLaunchThroughLinks() throws {
        let session = try Self.session()
        let market = try AndroidTVFixtures.controlMessage("c2tv_app_link_market").payloadHex
        let https = try AndroidTVFixtures.controlMessage("c2tv_app_link_https").payloadHex
        let link = "https://www.youtube.com/results?search_query=telemote"
        #expect(try Self.hex(.launchApp(id: "com.google.android.youtube.tv", deepLink: nil), in: session) == [market])
        #expect(try Self.hex(.launchApp(id: "com.google.android.youtube.tv", deepLink: link), in: session) == [https])
        #expect(try Self.hex(.launchApp(id: link, deepLink: nil), in: session) == [https])
        #expect(throws: TVError.unsupported) {
            try CommandEncoder.messages(for: .launchApp(id: "", deepLink: nil), in: session)
        }
    }

    @Test func featuresTheTVLacksAreUnsupported() throws {
        let keysOnly = try Self.session(features: 3)
        for command in [Command.text("hi"), .launchApp(id: "com.example", deepLink: nil)] {
            #expect(throws: TVError.unsupported) {
                try CommandEncoder.messages(for: command, in: keysOnly)
            }
        }
        let nothing = RemoteSession(client: AndroidTVRemoteController.clientInfo)
        #expect(throws: TVError.unsupported) {
            try CommandEncoder.messages(for: .key(.up, .tap), in: nothing)
        }
    }

    @Test func commandsRemoteV2CannotSendAreUnsupported() throws {
        let session = try Self.session()
        let commands: [Command] = [
            .setVolume(10), .switchInput(id: "hdmi1"), .openChannel(id: "1"), .screenOff,
            .pointerMove(dx: 1, dy: 1), .pointerClick, .pointerScroll(dx: 0, dy: 1),
        ]
        for command in commands {
            #expect(!CommandEncoder.isEverSupported(command))
            #expect(throws: TVError.unsupported) {
                try CommandEncoder.messages(for: command, in: session)
            }
        }
    }
}
