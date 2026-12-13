import Foundation
import RemoteCore
import Testing

@testable import RemoteFeature

@MainActor
@Suite("Remote presses", .timeLimit(.minutes(1)))
struct RemotePressTests: RemoteModelTesting {
    let sink = RecordingSink()
    let scheduler = ManualScheduler()

    @Test func aTapKeySendsWhenItsButtonFires() async {
        let model = makeModel()
        model.press(.home, isPressed: true)
        model.activate(.home)
        model.press(.home, isPressed: false)
        await model.waitUntilIdle()
        #expect(await sink.calls == [.tap(.home)])
    }

    @Test func aRepeatingKeyIsHeldWhileTheFingerIsDown() async {
        let model = makeModel()
        model.press(.volumeUp, isPressed: true)
        model.activate(.volumeUp)
        model.press(.volumeUp, isPressed: false)
        // The button's action may also arrive after the finger lifts.
        model.press(.down, isPressed: true)
        model.press(.down, isPressed: false)
        model.activate(.down)
        await model.waitUntilIdle()
        #expect(await sink.calls == [.hold(.volumeUp), .release(.volumeUp), .hold(.down), .release(.down)])
    }

    @Test func voiceOverActivationTapsOnce() async {
        let model = makeModel()
        model.activate(.up)
        model.activate(.digit7)
        await model.waitUntilIdle()
        #expect(await sink.calls == [.tap(.up), .tap(.digit7)])
    }

    @Test func aNativeKeyHeldLongEnoughBecomesALongPress() async {
        let model = makeModel(holdableKeys: [.select])
        model.press(.select, isPressed: true)
        scheduler.advance(by: .milliseconds(449))
        #expect(model.longPressCount == 0)
        scheduler.advance(by: .milliseconds(1))
        #expect(model.longPressCount == 1)
        model.press(.select, isPressed: false)
        model.activate(.select)
        await model.waitUntilIdle()
        #expect(await sink.calls == [.hold(.select), .release(.select)])
    }

    @Test func aShortPressOfANativeKeyIsATap() async {
        let model = makeModel(holdableKeys: [.select])
        model.press(.select, isPressed: true)
        scheduler.advance(by: .milliseconds(120))
        model.activate(.select)
        model.press(.select, isPressed: false)
        scheduler.advance(by: .seconds(1))
        // The finger lifts before the button fires.
        model.press(.select, isPressed: true)
        model.press(.select, isPressed: false)
        model.activate(.select)
        scheduler.advance(by: .seconds(1))
        await model.waitUntilIdle()
        #expect(await sink.calls == [.tap(.select), .tap(.select)])
        #expect(model.longPressCount == 0)
    }

    @Test func slidingOffAKeyCancelsThePress() async {
        let model = makeModel(holdableKeys: [.select])
        model.press(.select, isPressed: true)
        model.press(.select, isPressed: false)
        model.press(.home, isPressed: true)
        model.press(.home, isPressed: false)
        scheduler.advance(by: .seconds(1))
        await model.waitUntilIdle()
        #expect(await sink.calls.isEmpty)
        #expect(scheduler.pendingCount == 0)
    }

    @Test func powerOnlyActsOnACompletedTap() async {
        let model = makeModel(holdableKeys: [.power])
        model.press(.power, isPressed: true)
        scheduler.advance(by: .seconds(2))
        model.press(.power, isPressed: false)
        await model.waitUntilIdle()
        #expect(await sink.calls.isEmpty)
        model.activatePowerButton()
        await model.waitUntilIdle()
        #expect(await sink.calls == [.tap(.power)])
    }

    @Test func keysTheTVLacksAreIgnored() async {
        let model = makeModel(keys: [.up, .down, .left, .right, .select])
        model.activate(.red)
        model.activate(.volumeUp)
        model.press(.channelUp, isPressed: true)
        await model.waitUntilIdle()
        #expect(await sink.calls.isEmpty)
        #expect(model.powerButton == nil)
    }

    @Test func theBacklogIsCapped() async {
        let model = makeModel()
        for _ in 0..<20 {
            model.activate(.digit1)
        }
        await model.waitUntilIdle()
        #expect(await sink.calls.count == RemoteTiming().maximumBacklog)
    }

    @Test func losingTheTVReleasesHeldKeys() async {
        let model = makeModel()
        model.press(.up, isPressed: true)
        model.apply(ControllerState(connection: .asleep))
        model.press(.up, isPressed: false)
        await model.waitUntilIdle()
        #expect(await sink.calls == [.hold(.up), .release(.up)])
    }

    @Test func releaseAllEndsEveryHold() async {
        let model = makeModel(holdableKeys: [.select])
        model.press(.volumeDown, isPressed: true)
        model.press(.select, isPressed: true)
        scheduler.advance(by: .seconds(1))
        model.releaseAll()
        model.press(.volumeDown, isPressed: false)
        model.press(.select, isPressed: false)
        await model.waitUntilIdle()
        let calls = await sink.calls
        #expect(calls.count == 4)
        #expect(Set(calls) == [.hold(.volumeDown), .release(.volumeDown), .hold(.select), .release(.select)])
    }
}
