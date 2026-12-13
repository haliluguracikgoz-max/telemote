import Foundation
import RemoteCore
import Testing

@testable import DemoTV

@Suite("Demo TV apps")
struct DemoTVAppsTests {
    private func at(_ seconds: Double) -> Date {
        Fixtures.start.addingTimeInterval(seconds)
    }

    @Test func aVideoFollowsTheTransportKeys() throws {
        var tv = DemoTVState.make()
        try tv.perform(.launchApp(id: "movies", deepLink: nil), at: at(0))
        let start = try #require(tv.playback)
        #expect(start.position(at: at(10)) == 1_460)
        try tv.send(.pause, at: at(10))
        #expect(tv.playback?.isPaused == true)
        #expect(tv.playback?.position(at: at(100)) == 1_460)
        #expect(tv.hud?.kind == .playback)
        try tv.send(.playPause, at: at(100))
        try tv.send(.fastForward, at: at(110))
        #expect(tv.playback?.rate == 2)
        try tv.send(.fastForward, .fastForward, .fastForward, at: at(110))
        #expect(tv.playback?.rate == 8)
        try tv.send(.rewind, at: at(110))
        #expect(tv.playback?.rate == -2)
        #expect(tv.playback?.position(at: at(120)) == 1_450)
        try tv.send(.play, .skipForward, at: at(120))
        #expect(tv.playback?.position(at: at(120)) == 1_460)
        try tv.send(.left, .left, at: at(120))
        #expect(tv.playback?.position(at: at(120)) == 1_440)
        try tv.send(.stop, at: at(120))
        #expect(tv.playback?.position(at: at(500)) == 0)
        try tv.send(.select, at: at(500))
        #expect(tv.playback?.position(at: at(530)) == 30)
    }

    @Test func playingAFinishedSongStartsItOver() throws {
        var tv = DemoTVState.make()
        try tv.perform(.launchApp(id: "music", deepLink: nil), at: at(0))
        #expect(tv.playback?.position(at: at(1_000)) == 228)
        try tv.send(.playPause, at: at(1_000))
        #expect(tv.playback?.rate == 1)
        #expect(tv.playback?.position(at: at(1_010)) == 10)
    }

    @Test func rewindingPastTheStartPlaysFromTheStart() throws {
        var tv = DemoTVState.make()
        try tv.perform(.launchApp(id: "kids", deepLink: nil), at: at(0))
        try tv.send(.rewind, .rewind, .rewind, at: at(0))
        #expect(tv.playback?.position(at: at(100)) == 0)
        try tv.send(.info, at: at(100))
        #expect(tv.playback?.rate == 1)
    }

    @Test func aSlideshowStepsOnePhotoAtATime() throws {
        var tv = DemoTVState.make()
        try tv.perform(.launchApp(id: "photos", deepLink: nil), at: at(0))
        #expect(tv.playback?.slide(at: at(12)) == 2)
        try tv.send(.right, at: at(12))
        #expect(tv.playback?.slide(at: at(12)) == 3)
        try tv.send(.left, .left, .left, .left, .left, at: at(12))
        #expect(tv.playback?.slide(at: at(12)) == 0)
        try tv.send(.pause, at: at(12))
        #expect(tv.playback?.slide(at: at(60)) == 0)
    }

    @Test func searchTypesFromThePhoneAndOpensResults() throws {
        var tv = DemoTVState.make()
        try tv.perform(.text("ignored"), at: Fixtures.start)
        try tv.send(.search)
        #expect(tv.screen == .app(.search))
        #expect(tv.searchText.isEmpty)
        #expect(tv.controllerState(isConnected: true).isTextInputFocused)
        #expect(tv.searchResults.count == DemoApp.allCases.count - 1)
        try tv.perform(.text("muz"), at: Fixtures.start)
        #expect(tv.searchResults == [.music])
        try tv.perform(.text("zzz"), at: Fixtures.start)
        #expect(tv.searchResults.isEmpty)
        try tv.perform(.submitText, at: Fixtures.start)
        #expect(tv.screen == .app(.search))
        try tv.perform(.deleteBackward(count: 3), at: Fixtures.start)
        #expect(tv.searchText == "muz")
        try tv.perform(.submitText, at: Fixtures.start)
        #expect(tv.screen == .app(.music))
        #expect(!tv.controllerState(isConnected: true).isTextInputFocused)
    }

    @Test func searchResultsTakeTheFocus() throws {
        var tv = DemoTVState.make()
        try tv.perform(.launchApp(id: "search", deepLink: nil), at: Fixtures.start)
        try tv.send(.right, .right)
        #expect(tv.searchFocus == 2)
        try tv.perform(.text("s"), at: Fixtures.start)
        #expect(tv.searchFocus == 0)
        try tv.perform(.deleteBackward(count: 10), at: Fixtures.start)
        try tv.send(.right, .right, .select)
        #expect(tv.screen == .app(.series))
    }

    @Test func theSearchFieldKeepsOneLineOfLimitedLength() throws {
        var tv = DemoTVState.make()
        try tv.send(.search)
        try tv.perform(.text("a\nb"), at: Fixtures.start)
        #expect(tv.searchText == "ab")
        try tv.perform(.text(String(repeating: "x", count: 100)), at: Fixtures.start)
        #expect(tv.searchText.count == DemoTVState.maximumSearchLength)
    }

    @Test func liveTVOpensAsTheTuner() throws {
        var tv = DemoTVState.make()
        try tv.perform(.launchApp(id: "livetv", deepLink: nil), at: Fixtures.start)
        #expect(tv.screen == .input(.tv))
        #expect(tv.openApp == .liveTV)
        #expect(tv.homeFocus == 0)
    }
}
