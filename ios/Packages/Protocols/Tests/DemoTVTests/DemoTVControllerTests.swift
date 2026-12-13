import Foundation
import RemoteCore
import Testing

@testable import DemoTV

@Suite("Demo TV controller", .timeLimit(.minutes(1)))
struct DemoTVControllerTests {
    let clock = ManualClock()

    private func makeTV() -> DemoTVController {
        DemoTVController(
            device: DemoTVController.makeDevice(name: "Demo TV"),
            names: Fixtures.names,
            clock: clock,
            now: { Fixtures.start }
        )
    }

    @Test func theDemoDeviceIsFixed() {
        let device = DemoTVController.makeDevice(name: "Demo TV")
        #expect(device.id == DemoTVController.deviceID)
        #expect(device.tvProtocol == .demo)
        #expect(device.macAddress == nil)
        #expect(device.capabilities == DemoTVController.capabilities)
    }

    @Test func connectsWithoutPairing() async throws {
        let tv = makeTV()
        #expect(await tv.state.connection == .disconnected)
        #expect(await tv.state.supportedKeys.isEmpty)
        try await tv.connect(pairing: nil)
        let state = await tv.state
        #expect(state.connection == .connected)
        #expect(state.capabilities == DemoTVController.capabilities)
        #expect(state.supportedKeys == DemoTVController.supportedKeys)
        #expect(state.holdableKeys.isEmpty)
        #expect(state.volume == VolumeState(level: 18, isMuted: false))
    }

    @Test func commandsNeedAConnection() async throws {
        let tv = makeTV()
        await #expect(throws: TVError.unreachable) {
            try await tv.perform(.key(.home, .tap))
        }
        await #expect(throws: TVError.unreachable) {
            try await tv.apps()
        }
        try await tv.connect(pairing: nil)
        await tv.disconnect()
        #expect(await tv.state.connection == .disconnected)
        await #expect(throws: TVError.unreachable) {
            try await tv.perform(.key(.home, .tap))
        }
    }

    @Test func stateUpdatesFollowTheTV() async throws {
        let tv = makeTV()
        try await tv.connect(pairing: nil)
        var updates = await tv.stateUpdates().makeAsyncIterator()
        let current = await updates.next()
        #expect(current?.volume?.level == 18)
        try await tv.perform(.key(.volumeUp, .tap))
        let louder = await updates.next()
        #expect(louder?.volume?.level == 19)
        try await tv.perform(.launchApp(id: "search", deepLink: nil))
        let search = await updates.next()
        #expect(search?.foregroundAppID == "search")
        #expect(search?.isTextInputFocused == true)
    }

    @Test func aTypedDigitTunesWhenTheTimerRunsOut() async throws {
        let tv = makeTV()
        try await tv.connect(pairing: nil)
        let screens = tv.screenUpdates()
        try await tv.perform(.key(.digit3, .tap))
        try await tv.perform(.key(.digit1, .tap))
        #expect(await tv.screen.enteredDigits == "1")
        #expect(await tv.screen.channel.number == 3)
        // The display timer of channel 3 and the digit timer.
        await clock.waitForSleepers(2)
        clock.advance(by: DemoTVController.digitTimeout)
        // The first snapshot is channel 1 too, before anything was tuned: wait for a tuned one.
        let tuned = await screens.first { state in
            state.enteredDigits.isEmpty && state.channel.number == 1 && state.previousChannelIndex != nil
        }
        #expect(tuned?.previousChannelIndex == 2)
        #expect(tuned?.hud?.kind == .channel)
    }

    @Test func displaysHideAfterAWhile() async throws {
        let tv = makeTV()
        try await tv.connect(pairing: nil)
        let screens = tv.screenUpdates()
        try await tv.perform(.key(.volumeUp, .tap))
        #expect(await tv.screen.hud?.kind == .volume)
        await clock.waitForSleepers(1)
        clock.advance(by: DemoTVController.hudDuration)
        let hidden = await screens.first { $0.volume == 19 && $0.hud == nil }
        #expect(hidden != nil)
    }

    @Test func listsAppsInputsAndChannels() async throws {
        let tv = makeTV()
        try await tv.connect(pairing: nil)
        let apps = try await tv.apps()
        #expect(apps.count == DemoApp.allCases.count)
        #expect(apps.first == TVApp(id: "livetv", name: "Live TV"))
        let inputs = try await tv.inputs()
        #expect(inputs.map(\.id) == ["tv", "hdmi1", "hdmi2", "hdmi3"])
        #expect(inputs.last?.name == "HDMI 3")
        let channels = try await tv.channels()
        #expect(channels.count == 12)
        #expect(channels.first == TVChannel(id: "channel-1", number: "1", name: "News"))
        // A missing name falls back to the identifier.
        #expect(channels.last?.name == "science")
    }

    @Test func everyCommandReachesTheScreen() async throws {
        let tv = makeTV()
        try await tv.connect(pairing: nil)
        await #expect(throws: TVError.unsupported) {
            try await tv.perform(.pointerClick)
        }
        try await tv.perform(.key(.power, .tap))
        try await tv.perform(.key(.volumeUp, .tap))
        let screen = await tv.screen
        #expect(!screen.isOn)
        #expect(screen.volume == 18)
        #expect(screen.receivedCommands == 3)
    }
}
