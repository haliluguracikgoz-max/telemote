import Foundation
import RemoteCore
import Testing

@testable import RemoteFeature

@MainActor
@Suite("Remote screen model", .timeLimit(.minutes(1)))
struct RemoteScreenModelTests {
    let sink = RecordingSink()
    let scheduler = ManualScheduler()

    private func makeModel(
        keys: Set<RemoteKey> = Fixtures.typicalKeys,
        holdableKeys: Set<RemoteKey> = [],
        connection: ConnectionState = .connected,
        device: TVDevice = Fixtures.device
    ) -> RemoteScreenModel {
        RemoteScreenModel(
            device: device,
            state: ControllerState(connection: connection, supportedKeys: keys, holdableKeys: holdableKeys),
            sink: sink,
            scheduler: scheduler
        )
    }

    // MARK: - Presses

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

    // MARK: - Failures

    @Test func aFailedPressShowsAToastAndDropsTheQueuedPresses() async {
        await sink.fail(.tap(.up), with: .unreachable)
        let model = makeModel()
        model.activate(.up)
        model.activate(.down)
        model.press(.volumeUp, isPressed: true)
        model.press(.volumeUp, isPressed: false)
        await model.waitUntilIdle()
        #expect(await sink.calls == [.tap(.up), .release(.volumeUp)])
        #expect(model.failureCount == 1)
        #expect(model.toast?.issue == .unreachable)
        #expect(model.toast?.action == .troubleshoot)
    }

    @Test func anUnsupportedKeyKeepsTheQueue() async {
        await sink.fail(.tap(.menu), with: .unsupported)
        let model = makeModel()
        model.activate(.menu)
        model.activate(.home)
        await model.waitUntilIdle()
        #expect(await sink.calls == [.tap(.menu), .tap(.home)])
        #expect(model.toast?.issue == .unsupported)
        #expect(model.toast?.action == nil)
    }

    @Test func toastsDismissThemselves() async {
        await sink.fail(.tap(.menu), with: .unsupported)
        await sink.fail(.tap(.home), with: .timedOut)
        let model = makeModel()
        model.activate(.menu)
        await model.waitUntilIdle()
        scheduler.advance(by: .seconds(3.9))
        #expect(model.toast != nil)
        scheduler.advance(by: .milliseconds(100))
        #expect(model.toast == nil)
        // A toast with a button stays longer.
        model.activate(.home)
        await model.waitUntilIdle()
        scheduler.advance(by: .seconds(6))
        #expect(model.toast?.issue == .unreachable)
        scheduler.advance(by: .seconds(1))
        #expect(model.toast == nil)
    }

    @Test func theSameIssueKeepsItsToast() async {
        await sink.fail(.tap(.up), with: .unreachable)
        await sink.fail(.tap(.down), with: .timedOut)
        let model = makeModel()
        model.activate(.up)
        await model.waitUntilIdle()
        let first = model.toast?.id
        model.activate(.down)
        await model.waitUntilIdle()
        #expect(first != nil)
        #expect(model.toast?.id == first)
        #expect(model.failureCount == 2)
    }

    @Test func voiceOverKeepsToastsUntilDismissed() async {
        await sink.fail(.tap(.menu), with: .unsupported)
        let model = makeModel()
        model.setKeepsToastsVisible(true)
        model.activate(.menu)
        await model.waitUntilIdle()
        scheduler.advance(by: .seconds(60))
        #expect(model.toast != nil)
        model.dismissToast()
        #expect(model.toast == nil)
    }

    @Test func toastButtonsRoute() async {
        await sink.fail(.tap(.up), with: .unreachable)
        await sink.fail(.tap(.down), with: .unauthorized)
        let model = makeModel()
        let recorder = RouteRecorder()
        model.onRoute = { recorder.record($0) }
        model.activate(.up)
        await model.waitUntilIdle()
        model.performToastAction()
        #expect(model.toast == nil)
        model.activate(.down)
        await model.waitUntilIdle()
        model.performToastAction()
        #expect(recorder.routes == [.troubleshooting(.rokuECP, .unreachable), .pairAgain(Fixtures.device.id)])
    }

    @Test func reconnectingClearsAnUnreachableToast() async {
        await sink.fail(.tap(.up), with: .unreachable)
        let model = makeModel()
        model.activate(.up)
        await model.waitUntilIdle()
        model.apply(ControllerState(connection: .reconnecting(attempt: 1)))
        #expect(model.toast != nil)
        model.apply(ControllerState(connection: .connected))
        #expect(model.toast == nil)
    }

    // MARK: - Connection

    @Test func aSleepingTVOffersWake() async {
        let model = makeModel(connection: .asleep, device: Fixtures.wakeableDevice)
        #expect(model.availability == .asleep)
        #expect(model.canWake)
        #expect(model.powerButton == .wake)
        #expect(model.chip.action == .wake)
        #expect(!model.canPress(.up))
        model.activatePowerButton()
        #expect(model.isWaking)
        #expect(model.chip.status == .waking)
        await model.waitUntilIdle()
        #expect(!model.isWaking)
        #expect(await sink.calls == [.wake])
    }

    @Test func aSleepingTVWithoutWakeOnLANOffersToTryAgain() async {
        let model = makeModel(connection: .asleep)
        #expect(!model.canWake)
        #expect(model.powerButton == nil)
        #expect(model.chip.action == .reconnect)
        model.performChipAction()
        #expect(model.isReconnecting)
        await model.waitUntilIdle()
        #expect(!model.isReconnecting)
        #expect(await sink.calls == [.reconnect])
    }

    @Test func aFailedWakeShowsAToast() async {
        await sink.fail(.wake, with: .unreachable)
        let model = makeModel(connection: .asleep, device: Fixtures.wakeableDevice)
        model.wakeTV()
        await model.waitUntilIdle()
        #expect(model.toast?.issue == .unreachable)
        #expect(model.failureCount == 1)
    }

    @Test func aRevokedPairingSendsTheUserToPairing() {
        let model = makeModel(connection: .failed(.unauthorized))
        let recorder = RouteRecorder()
        model.onRoute = { recorder.record($0) }
        #expect(model.availability == .unavailable)
        #expect(model.powerButton == nil)
        #expect(!model.canPress(.home))
        model.performChipAction()
        #expect(recorder.routes == [.pairAgain(Fixtures.device.id)])
    }

    @Test func troubleshootingCarriesTheConnectionError() {
        let model = makeModel(connection: .failed(.limitedMode))
        let recorder = RouteRecorder()
        model.onRoute = { recorder.record($0) }
        model.performChipAction()
        #expect(recorder.routes == [.troubleshooting(.rokuECP, .limitedMode)])
    }

    // MARK: - Following the TV

    @Test func controlsFollowTheTV() {
        let model = makeModel()
        model.toggleNumberPad()
        #expect(model.isNumberPadShown)
        model.apply(ControllerState(connection: .connected, supportedKeys: [.up, .down, .left, .right, .select, .back]))
        #expect(model.controls.hasDPad)
        #expect(!model.controls.hasVolume)
        #expect(!model.isNumberPadShown)
        model.toggleNumberPad()
        #expect(!model.isNumberPadShown)
    }

    @Test func aSavedTVDrawsItsRemoteBeforeItConnects() {
        let device = TVDevice(
            id: DeviceID(rawValue: "kitchen"),
            tvProtocol: .samsungTizen,
            name: "Kitchen TV",
            host: "10.0.0.7",
            capabilities: [.dpad, .volume, .mute]
        )
        let model = makeModel(keys: [], connection: .connecting, device: device)
        #expect(model.controls.hasDPad)
        #expect(model.controls.hasVolume)
        #expect(model.controls.hasMute)
        // Keys the TV reported stay while it reconnects.
        model.apply(ControllerState(connection: .connected, supportedKeys: [.home, .back]))
        model.apply(ControllerState(connection: .reconnecting(attempt: 1)))
        #expect(model.controls.navigationKeys == [.back, .home])
        #expect(!model.controls.hasDPad)
    }

    @Test func followingAppliesEverySnapshot() async {
        let model = makeModel(connection: .connecting)
        let (stream, continuation) = AsyncStream.makeStream(of: ControllerState.self)
        continuation.yield(ControllerState(connection: .connected, supportedKeys: [.home]))
        continuation.finish()
        await model.follow(stream)
        #expect(model.state.connection == .connected)
        #expect(model.controls.navigationKeys == [.home])
    }

    @Test func followingTheSessionIgnoresOtherTVs() async {
        let model = makeModel(connection: .connecting)
        let (stream, continuation) = AsyncStream.makeStream(of: SessionState.self)
        var renamed = Fixtures.device
        renamed.customName = "Den"
        let otherTV = SessionState(device: Fixtures.wakeableDevice, controller: ControllerState(connection: .asleep))
        continuation.yield(otherTV)
        continuation.yield(SessionState(device: renamed, controller: ControllerState(connection: .connected)))
        continuation.finish()
        await model.follow(stream)
        #expect(model.state.connection == .connected)
        #expect(model.device.displayName == "Den")
    }
}
