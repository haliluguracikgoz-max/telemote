import Foundation
import ProtocolSupport
import RemoteCore
import Testing
import Transport
import TransportTesting

@testable import SamsungTizen

/// The app frames of `fixture`, for comparisons that ignore key order.
private func appFrames(_ fixture: String) throws -> [JSONValue?] {
    try SamsungFixtures.frames(SamsungFixtures.load(fixture), from: "app").map(SamsungFixtures.json)
}

/// What the app sent after the app list request that every connection starts with.
private func commandFrames(_ socket: FakeWebSocketConnection) -> [JSONValue?] {
    socket.sentText.dropFirst().map(SamsungFixtures.json)
}

/// A responder that answers frames containing `marker` with `reply`.
private func answering(_ marker: String, with reply: String) -> @Sendable (WebSocketMessage) -> [WebSocketMessage] {
    { message in
        guard case .text(let text) = message, text.contains(marker) else { return [] }
        return [.text(reply)]
    }
}

@Suite("Samsung keys, text and pointer", .timeLimit(.minutes(1)))
struct SamsungCommandTests {
    @Test func keysAndChannelDigitsMatchTheFixture() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired()
        let controller = tv.controller
        try await controller.perform(.key(.volumeUp, .tap))
        try await controller.perform(.key(.volumeUp, .tap))
        try await controller.perform(.key(.right, .down))
        try await controller.perform(.key(.right, .up))
        let channel = Task { try await controller.perform(.openChannel(id: "101")) }
        for _ in 0..<3 {
            try await tv.waitForSleepers(1)
            tv.clock.advance(by: SamsungTiming.sequenceGap)
        }
        try await tv.finish(channel)
        let expected = try appFrames("ws-keys")
        #expect(commandFrames(socket) == expected)
    }

    @Test func aHeldKeyIsReleasedAfterTheLimit() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired()
        let release = try SamsungMessages.key("KEY_VOLDOWN", .release)
        try await tv.controller.perform(.key(.volumeDown, .down))
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.maximumHold)
        try await tv.waitForSent(3, on: socket)
        #expect(socket.sentText.last == release)
        try await tv.controller.perform(.key(.volumeDown, .up))
        #expect(socket.sentText.count == 3)
    }

    @Test func aNewHoldReleasesThePreviousKey() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired()
        try await tv.controller.perform(.key(.right, .down))
        try await tv.controller.perform(.key(.left, .down))
        try await tv.controller.perform(.key(.right, .up))
        try await tv.controller.perform(.key(.left, .up))
        let expected = try [
            SamsungMessages.key("KEY_RIGHT", .press), SamsungMessages.key("KEY_RIGHT", .release),
            SamsungMessages.key("KEY_LEFT", .press), SamsungMessages.key("KEY_LEFT", .release),
        ]
        #expect(Array(socket.sentText.dropFirst()) == expected)
    }

    @Test func textFollowsTheFocusedField() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired(fixture: "ws-text-input")
        let end = try SamsungFixtures.tvFrame("ws-text-input", event: "ms.remote.imeEnd")
        try await tv.waitForState { $0.isTextInputFocused }
        try await tv.waitForText("Hel")
        try await tv.controller.perform(.text("lo"))
        try await tv.controller.perform(.text(" world"))
        try await tv.controller.perform(.submitText)
        let expected = try appFrames("ws-text-input")
        #expect(commandFrames(socket) == expected)
        socket.receive(.text(end))
        try await tv.waitForState { !$0.isTextInputFocused }
        await #expect(throws: TVError.unsupported) {
            try await tv.controller.perform(.text("x"))
        }
    }

    @Test func deleteBackwardResendsTheShorterText() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired(fixture: "ws-text-input")
        let shorter = try SamsungMessages.inputString("H")
        let empty = try SamsungMessages.inputString("")
        try await tv.waitForText("Hel")
        try await tv.controller.perform(.deleteBackward(count: 2))
        #expect(socket.sentText.last == shorter)
        try await tv.controller.perform(.deleteBackward(count: 5))
        #expect(socket.sentText.last == empty)
        try await tv.controller.perform(.deleteBackward(count: 1))
        #expect(socket.sentText.last == empty)
    }

    @Test func textIsLimitedToAThousandCharacters() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        try await tv.connectPaired(fixture: "ws-text-input")
        try await tv.waitForText("Hel")
        try await tv.controller.perform(.text(String(repeating: "a", count: Command.Limits.maximumTextLength - 3)))
        await #expect(throws: TVError.unsupported) {
            try await tv.controller.perform(.text("b"))
        }
    }

    @Test func textNeedsAFocusedField() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired()
        for command in [Command.text("x"), .deleteBackward(count: 1), .submitText] {
            await #expect(throws: TVError.unsupported) {
                try await tv.controller.perform(command)
            }
        }
        #expect(socket.sentText.count == 1)
    }

    @Test func pointerFollowsTheTouchEvents() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired(fixture: "ws-pointer")
        let disable = try SamsungFixtures.tvFrame("ws-pointer", event: "ms.remote.touchDisable")
        try await tv.waitForState { $0.capabilities.contains(.pointer) }
        try await tv.controller.perform(.pointerMove(dx: 10.2, dy: -4.8))
        try await tv.controller.perform(.pointerMove(dx: 0.1, dy: -0.2))
        try await tv.controller.perform(.pointerMove(dx: -3, dy: 7))
        try await tv.controller.perform(.pointerClick)
        let expected = try appFrames("ws-pointer")
        #expect(commandFrames(socket) == expected)
        socket.receive(.text(disable))
        try await tv.waitForState { !$0.capabilities.contains(.pointer) }
        await #expect(throws: TVError.unsupported) {
            try await tv.controller.perform(.pointerClick)
        }
    }

    @Test func unsupportedCommandsSendNothing() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired()
        let commands: [Command] = [
            .setVolume(5), .setMute(true), .switchInput(id: "HDMI1"), .screenOff, .pointerScroll(dx: 0, dy: 1),
            .key(.red, .tap), .key(.stop, .down), .openChannel(id: "12a"), .openChannel(id: ""),
            .openChannel(id: "12345"), .pointerMove(dx: 1, dy: 1), .pointerClick,
            .launchApp(id: "", deepLink: nil),
        ]
        for command in commands {
            await #expect(throws: TVError.unsupported) {
                try await tv.controller.perform(command)
            }
        }
        #expect(socket.sentText.count == 1)
    }
}

@Suite("Samsung apps, power and session events", .timeLimit(.minutes(1)))
struct SamsungAppAndPowerTests {
    @Test func theAppListComesFromTheTV() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let list = try SamsungFixtures.tvFrame("ws-app-list", event: SamsungEvent.installedAppsEvent)
        let answers = Locked(true)
        let responder = answering(SamsungEvent.installedAppsEvent, with: list)
        tv.configuration.update { configuration in
            configuration.responder = { message in answers.value ? responder(message) : [] }
        }
        try await tv.connectPaired()
        try await tv.waitForState { $0.capabilities.contains(.appList) }
        let ids = ["111299001912", "11101200001", "3201512006785", "org.tizen.browser"]
        #expect(try await tv.controller.apps().map(\.id) == ids)
        // Without an answer the last list stays.
        answers.update { $0 = false }
        let controller = tv.controller
        let request = Task { try await controller.apps() }
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.appList)
        let apps = try await tv.finish(request)
        #expect(apps.map { $0.name } == ["YouTube", "Netflix", "Prime Video", "Internet"])
    }

    @Test func withoutAnAppListAppsAreUnsupported() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        try await tv.connectPaired()
        #expect(await tv.controller.state.capabilities.contains(.appList) == false)
        let controller = tv.controller
        let request = Task { try await controller.apps() }
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.appList)
        await #expect(throws: TVError.unsupported) {
            try await tv.finish(request)
        }
    }

    @Test func launchesAppsWithTheirLaunchType() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let list = try SamsungFixtures.tvFrame("ws-app-list", event: SamsungEvent.installedAppsEvent)
        let ack = try SamsungFixtures.tvFrame("ws-app-launch", event: SamsungEvent.launchEvent)
        let listResponder = answering(SamsungEvent.installedAppsEvent, with: list)
        let launchResponder = answering(SamsungEvent.launchEvent, with: ack)
        tv.configuration.update { configuration in
            configuration.responder = { message in listResponder(message) + launchResponder(message) }
        }
        let socket = try await tv.connectPaired()
        try await tv.waitForState { $0.capabilities.contains(.appList) }
        try await tv.controller.perform(.launchApp(id: "111299001912", deepLink: nil))
        try await tv.controller.perform(.launchApp(id: "org.tizen.browser", deepLink: "https://example.com/"))
        let expected = try appFrames("ws-app-launch")
        #expect(socket.sentText.suffix(2).map(SamsungFixtures.json) == expected)
    }

    @Test func aLaunchWithoutAcknowledgementCountsAsSent() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired()
        let controller = tv.controller
        let launch = Task { try await controller.perform(.launchApp(id: "111299001912", deepLink: nil)) }
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.launchAcknowledgement)
        try await tv.finish(launch)
        let expected = try appFrames("ws-app-launch-no-ack")
        #expect(commandFrames(socket) == expected)
    }

    @Test func aRefusedLaunchIsUnsupported() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let refusal = try SamsungFixtures.tvFrame("ws-app-launch-unknown", event: SamsungEvent.launchEvent)
        let responder = answering(SamsungEvent.launchEvent, with: refusal)
        tv.configuration.update { $0.responder = responder }
        try await tv.connectPaired()
        await #expect(throws: TVError.unsupported) {
            try await tv.controller.perform(.launchApp(id: "3201901017640", deepLink: nil))
        }
    }

    @Test func powerOffEndsTheSessionAsAsleep() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired()
        try await tv.controller.perform(.powerOff)
        let expected = try appFrames("ws-power-off")
        #expect(commandFrames(socket) == expected)
        await socket.close()
        try await tv.waitForConnection(.asleep)
        #expect(await tv.controller.state.capabilities == [.powerOn])
    }

    @Test func theFramePowersOffWithALongPress() async throws {
        let tv = try SamsungTestTV(info: "rest-device-info-frame-2022", credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired(fixture: "ws-power-frame")
        let controller = tv.controller
        let power = Task { try await controller.perform(.powerOff) }
        // The Frame reports PowerState, so the standby poll sleeps too.
        for _ in 0..<SamsungTiming.framePowerPresses {
            try await tv.waitForSleepers(2)
            tv.clock.advance(by: SamsungTiming.framePowerInterval)
        }
        try await tv.finish(power)
        let press = try SamsungMessages.key(SamsungKeys.power, .press)
        let release = try SamsungMessages.key(SamsungKeys.power, .release)
        let expected = Array(repeating: press, count: SamsungTiming.framePowerPresses) + [release]
        #expect(Array(socket.sentText.dropFirst()) == expected)
    }

    @Test func powerOnWakesATVInNetworkStandby() async throws {
        let tv = try SamsungTestTV(info: "rest-device-info-2020-standby", credentials: SamsungTestTV.pairedCredentials)
        let controller = tv.controller
        let frames = try SamsungFixtures.handshakeFrames(SamsungFixtures.load("ws-power-on-network-standby"))
        let power = Task { try await controller.perform(.powerOn) }
        let socket = try await tv.socket()
        for frame in frames {
            socket.receive(.text(frame))
        }
        try await tv.finish(power)
        let expected = try appFrames("ws-power-on-network-standby")
        #expect(commandFrames(socket) == expected)
        #expect(tv.datagrams.sent.isEmpty)
        #expect(await controller.state.connection == .connected)
    }

    @Test func powerOnSendsWakeOnLANWhenTheTVIsOff() async throws {
        let tv = try SamsungTestTV(info: nil, credentials: SamsungTestTV.pairedCredentials)
        let controller = tv.controller
        let mac = try #require(MACAddress(SamsungTestTV.mac))
        let power = Task { try await controller.perform(.powerOn) }
        for _ in 1..<SamsungWakeOnLAN.repeatCount {
            try await tv.waitForSleepers(1)
            tv.clock.advance(by: SamsungWakeOnLAN.interval)
        }
        try await tv.finish(power)
        let unicast = tv.datagrams.sent.filter { $0.port == 9 }
        #expect(unicast.count == SamsungWakeOnLAN.repeatCount)
        #expect(unicast.allSatisfy { $0.host == SamsungTestTV.host && $0.payload == WakeOnLAN.magicPacket(for: mac) })
        #expect(tv.datagrams.sent.contains { $0.port == 7 })
    }

    @Test func powerOnWithoutAnAddressIsUnsupported() async throws {
        let tv = try SamsungTestTV(info: nil)
        await #expect(throws: TVError.unsupported) {
            try await tv.controller.perform(.powerOn)
        }
        #expect(tv.datagrams.sent.isEmpty)
    }

    @Test func powerOnLeavesATVThatIsOnAlone() async throws {
        let tv = try SamsungTestTV(info: "rest-device-info-2020", credentials: SamsungTestTV.pairedCredentials)
        try await tv.controller.perform(.powerOn)
        #expect(tv.datagrams.sent.isEmpty)
        #expect(tv.socketCount == 0)
    }

    @Test func aTVSwitchedOffWithItsOwnRemoteEndsAsleep() async throws {
        let tv = try SamsungTestTV(info: "rest-device-info-2020", credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired()
        let standby = try SamsungFixtures.infoBody("rest-device-info-2020-standby")
        try await tv.waitForSleepers(1)
        tv.clock.advance(by: SamsungTiming.standbyPoll)
        try await tv.waitForSleepers(1)
        #expect(await tv.controller.state.connection == .connected)
        tv.configuration.update { $0.info = standby }
        tv.clock.advance(by: SamsungTiming.standbyPoll)
        try await tv.waitForConnection(.asleep)
        try await tv.waitUntil("the socket to close") { socket.closed }
    }

    @Test func anEncryptedTVErrorEndsTheSession() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired(fixture: "ws-error-encrypted-tv")
        let error = try SamsungFixtures.tvFrame("ws-error-encrypted-tv", event: "ms.error")
        socket.receive(.text(error))
        try await tv.waitForConnection(.failed(.unsupported))
    }

    @Test func otherErrorsAndUnknownEventsKeepTheSession() async throws {
        let tv = try SamsungTestTV(credentials: SamsungTestTV.pairedCredentials)
        let socket = try await tv.connectPaired(fixture: "ws-unsolicited-events")
        let error = try SamsungFixtures.tvFrame("ws-error-unknown-method", event: "ms.error")
        let touch = try SamsungFixtures.tvFrame("ws-pointer", event: "ms.remote.touchEnable")
        for message in [WebSocketMessage.text(error), .text("not json"), .binary(Data([0xFF])), .text(touch)] {
            socket.receive(message)
        }
        // The reader keeps order: once touch is on, everything before it was handled.
        try await tv.waitForState { $0.capabilities.contains(.pointer) }
        try await tv.controller.perform(.key(.home, .tap))
        #expect(await tv.controller.state.connection == .connected)
        // `ed.edenTV.update` asks for the app list again.
        try await tv.waitUntil("a second app list request") {
            socket.sentText.filter { $0.contains(SamsungEvent.installedAppsEvent) }.count >= 2
        }
    }
}
