import Foundation
import RemoteCore
import Testing

@testable import RemoteFeature

@MainActor
@Suite("Remote connection and updates", .timeLimit(.minutes(1)))
struct RemoteConnectionTests: RemoteModelTesting {
    let sink = RecordingSink()
    let scheduler = ManualScheduler()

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
        let navigationOnly: Set<RemoteKey> = [.up, .down, .left, .right, .select, .back]
        model.apply(ControllerState(connection: .connected, supportedKeys: navigationOnly))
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
