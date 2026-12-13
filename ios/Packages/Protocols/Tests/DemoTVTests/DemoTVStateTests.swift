import Foundation
import RemoteCore
import Testing

@testable import DemoTV

@Suite("Demo TV state")
struct DemoTVStateTests {
    @Test func startsOnTheHomeScreen() {
        let tv = DemoTVState.make()
        #expect(tv.isOn)
        #expect(tv.screen == .home)
        #expect(tv.volume == 18)
        #expect(tv.channel.number == 1)
        #expect(tv.foregroundAppID == nil)
        let connected = tv.controllerState(isConnected: true)
        #expect(connected.connection == .connected)
        #expect(connected.supportedKeys == DemoTVController.supportedKeys)
        #expect(connected.holdableKeys.isEmpty)
        #expect(connected.volume == VolumeState(level: 18, isMuted: false))
        #expect(tv.controllerState(isConnected: false) == ControllerState(connection: .disconnected))
    }

    @Test func volumeKeysChangeTheLevelAndUnmute() throws {
        var tv = DemoTVState.make()
        try tv.send(.volumeUp, .volumeUp, .volumeUp)
        #expect(tv.volume == 21)
        #expect(tv.hud?.kind == .volume)
        try tv.send(.mute)
        #expect(tv.isMuted)
        try tv.send(.volumeDown)
        #expect(tv.volume == 20)
        #expect(!tv.isMuted)
        try tv.perform(.setVolume(150), at: Fixtures.start)
        #expect(tv.volume == DemoTVState.maximumVolume)
        try tv.perform(.setVolume(-5), at: Fixtures.start)
        #expect(tv.volume == 0)
        try tv.perform(.setMute(true), at: Fixtures.start)
        #expect(tv.isMuted)
    }

    @Test func standbyIgnoresEverythingButPower() throws {
        var tv = DemoTVState.make()
        try tv.perform(.launchApp(id: "movies", deepLink: nil), at: Fixtures.start)
        try tv.send(.power)
        #expect(!tv.isOn)
        #expect(tv.screen == .home)
        #expect(tv.playback == nil)
        let received = tv.receivedCommands
        try tv.send(.volumeUp, .home)
        try tv.perform(.launchApp(id: "music", deepLink: nil), at: Fixtures.start)
        #expect(tv.volume == 18)
        #expect(tv.screen == .home)
        #expect(tv.receivedCommands == received + 3)
        #expect(tv.controllerState(isConnected: true).foregroundAppID == nil)
        try tv.perform(.powerOn, at: Fixtures.start)
        #expect(tv.isOn)
    }

    @Test func anInputStaysSelectedThroughStandby() throws {
        var tv = DemoTVState.make()
        try tv.perform(.switchInput(id: "hdmi2"), at: Fixtures.start)
        try tv.send(.power, .power)
        #expect(tv.isOn)
        #expect(tv.screen == .input(.hdmi2))
    }

    @Test func theRemoteSeesTheInputOnScreen() throws {
        var tv = DemoTVState.make()
        #expect(tv.controllerState(isConnected: true).currentInputID == nil)
        try tv.perform(.switchInput(id: "hdmi2"), at: Fixtures.start)
        #expect(tv.controllerState(isConnected: true).currentInputID == "hdmi2")
        try tv.perform(.launchApp(id: "music", deepLink: nil), at: Fixtures.start)
        #expect(tv.controllerState(isConnected: true).currentInputID == nil)
        try tv.perform(.launchApp(id: "livetv", deepLink: nil), at: Fixtures.start)
        #expect(tv.controllerState(isConnected: true).currentInputID == "tv")
        try tv.send(.power)
        #expect(!tv.isOn)
        #expect(tv.controllerState(isConnected: true).currentInputID == nil)
    }

    @Test func theHomeGridMovesFocusAndOpensApps() throws {
        var tv = DemoTVState.make()
        try tv.send(.right, .right, .right, .right, .right)
        #expect(tv.homeFocus == 3)
        try tv.send(.down, .down)
        #expect(tv.homeFocus == 7)
        try tv.send(.left, .up)
        #expect(tv.homeFocus == 2)
        try tv.send(.select)
        #expect(tv.screen == .app(.series))
        #expect(tv.playback?.position == 330)
        #expect(tv.foregroundAppID == "series")
        try tv.send(.back)
        #expect(tv.screen == .home)
        #expect(tv.homeFocus == 2)
        #expect(tv.playback == nil)
    }

    @Test func liveTVChangesChannels() throws {
        var tv = DemoTVState.make()
        try tv.send(.select)
        #expect(tv.screen == .input(.tv))
        #expect(tv.foregroundAppID == "livetv")
        #expect(tv.hud?.kind == .channel)
        try tv.send(.channelUp)
        #expect(tv.channelIndex == 1)
        try tv.send(.channelDown, .channelDown)
        #expect(tv.channel.number == 12)
        try tv.send(.previousChannel)
        #expect(tv.channel.number == 1)
        #expect(tv.previousChannelIndex == 11)
        try tv.send(.up)
        #expect(tv.channel.number == 2)
    }

    @Test func channelKeysSwitchToLiveTVFromAnywhere() throws {
        var tv = DemoTVState.make()
        try tv.perform(.launchApp(id: "kids", deepLink: nil), at: Fixtures.start)
        try tv.send(.channelUp)
        #expect(tv.screen == .input(.tv))
        #expect(tv.channel.number == 2)
        #expect(tv.playback == nil)
    }

    @Test func typedNumbersTuneAtOnceWhenNoLongerNumberFits() throws {
        var tv = DemoTVState.make()
        try tv.send(.digit5)
        #expect(tv.enteredDigits.isEmpty)
        #expect(tv.screen == .input(.tv))
        #expect(tv.channel.number == 5)
        try tv.send(.digit1)
        #expect(tv.enteredDigits == "1")
        #expect(tv.channel.number == 5)
        try tv.send(.digit2)
        #expect(tv.enteredDigits.isEmpty)
        #expect(tv.channel.number == 12)
        try tv.send(.digit0, .digit5)
        #expect(tv.channel.number == 5)
    }

    @Test func okTimeoutAndBackFinishATypedNumber() throws {
        var tv = DemoTVState.make()
        try tv.send(.digit1)
        tv.commitDigits()
        #expect(tv.channel.number == 1)
        #expect(tv.screen == .input(.tv))
        try tv.send(.digit1, .select)
        #expect(tv.enteredDigits.isEmpty)
        try tv.send(.digit9, .digit1, .back)
        #expect(tv.enteredDigits.isEmpty)
        #expect(tv.channel.number == 9)
        try tv.send(.digit0, .digit0, .digit0)
        #expect(tv.enteredDigits.isEmpty)
        #expect(tv.channel.number == 9)
    }

    @Test func theInputKeyCyclesThroughTheInputs() throws {
        var tv = DemoTVState.make()
        try tv.send(.input)
        #expect(tv.screen == .input(.tv))
        try tv.send(.input)
        #expect(tv.screen == .input(.hdmi1))
        #expect(tv.hud?.kind == .input)
        #expect(tv.foregroundAppID == "hdmi1")
        try tv.send(.input, .input, .input)
        #expect(tv.screen == .input(.tv))
        #expect(tv.error(from: .switchInput(id: "scart")) == .unsupported)
        try tv.perform(.switchInput(id: "hdmi3"), at: Fixtures.start)
        try tv.send(.back)
        #expect(tv.screen == .home)
    }

    @Test func theMenuChangesPictureModeAndInput() throws {
        var tv = DemoTVState.make()
        try tv.send(.menu)
        #expect(tv.menu?.focus == .pictureMode)
        try tv.send(.right)
        #expect(tv.pictureMode == .vivid)
        try tv.send(.left, .left)
        #expect(tv.pictureMode == .cinema)
        try tv.send(.select)
        #expect(tv.pictureMode == .standard)
        #expect(tv.menu != nil)
        try tv.send(.down, .select)
        #expect(tv.menu == nil)
        #expect(tv.screen == .input(.tv))
        try tv.send(.menu, .back)
        #expect(tv.menu == nil)
        try tv.send(.menu, .channelUp)
        #expect(tv.menu == nil)
        #expect(tv.channel.number == 2)
    }

    @Test func turningThePictureOffKeepsTheSound() throws {
        var tv = DemoTVState.make()
        try tv.send(.menu, .down, .down, .select)
        #expect(tv.isPictureOff)
        #expect(tv.menu == nil)
        try tv.send(.volumeUp)
        #expect(tv.isPictureOff)
        #expect(tv.volume == 19)
        // The next key only brings the picture back.
        try tv.send(.right)
        #expect(!tv.isPictureOff)
        #expect(tv.homeFocus == 0)
        try tv.perform(.screenOff, at: Fixtures.start)
        #expect(tv.isPictureOff)
    }

    @Test func exitLeavesForLiveTV() throws {
        var tv = DemoTVState.make()
        try tv.perform(.launchApp(id: "movies", deepLink: nil), at: Fixtures.start)
        try tv.send(.menu, .exit)
        #expect(tv.menu == nil)
        #expect(tv.screen == .app(.movies))
        try tv.send(.exit)
        #expect(tv.screen == .input(.tv))
    }

    @Test func unsupportedCommandsThrow() throws {
        var tv = DemoTVState.make()
        #expect(tv.error(from: .pointerMove(dx: 4, dy: 2)) == .unsupported)
        #expect(tv.error(from: .launchApp(id: "unknown", deepLink: nil)) == .unsupported)
        #expect(tv.error(from: .openChannel(id: "channel-99")) == .unsupported)
        try tv.perform(.openChannel(id: "channel-3"), at: Fixtures.start)
        #expect(tv.channel.number == 3)
        #expect(tv.receivedCommands == 1)
    }
}
