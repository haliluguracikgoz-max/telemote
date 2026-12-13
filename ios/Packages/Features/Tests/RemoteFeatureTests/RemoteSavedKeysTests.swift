import Foundation
import RemoteCore
import Testing

@testable import RemoteFeature

@MainActor
@Suite("Remote saved keys", .timeLimit(.minutes(1)))
struct RemoteSavedKeysTests: RemoteModelTesting {
    let sink = RecordingSink()
    let scheduler = ManualScheduler()

    /// The keys a TV reported at its last connection (`TVDevice.supportedKeys`).
    private let savedKeys: Set<RemoteKey> = [.up, .down, .left, .right, .select, .back, .home, .volumeUp, .volumeDown]

    private func knownTV(_ base: TVDevice = Fixtures.device, saved: Set<RemoteKey>) -> TVDevice {
        var device = base
        device.supportedKeys = saved
        return device
    }

    @Test func aKnownTVShowsItsSavedKeysAtLaunch() async {
        let model = makeModel(keys: [], connection: .connecting, device: knownTV(saved: savedKeys))
        #expect(model.controls == RemoteControls(supportedKeys: savedKeys))
        #expect(model.panel == nil)
        // A press before the connection is ready goes to the session, which holds or fails it.
        model.activate(.home)
        await model.waitUntilIdle()
        #expect(await sink.calls == [.tap(.home)])
    }

    @Test func savedKeysComeBeforeTheKeysItsCapabilitiesImply() {
        let device = knownTV(Fixtures.wakeableDevice, saved: [.home, .back])
        let model = makeModel(keys: [], connection: .disconnected, device: device)
        #expect(model.controls == RemoteControls(supportedKeys: [.home, .back]))
    }

    @Test func theLiveKeysWinOnceTheTVReportsThem() {
        let live: Set<RemoteKey> = [.up, .down, .left, .right, .select, .playPause]
        let model = makeModel(keys: [], connection: .connecting, device: knownTV(saved: savedKeys))
        model.apply(ControllerState(connection: .connected, supportedKeys: live))
        #expect(model.controls == RemoteControls(supportedKeys: live))
        // A newer saved set, or a dropped connection that reports no keys, keeps the live set.
        model.update(knownTV(saved: savedKeys.union([.mute])))
        model.apply(ControllerState(connection: .reconnecting(attempt: 1)))
        #expect(model.controls == RemoteControls(supportedKeys: live))
    }

    @Test func aTVWithoutSavedKeysKeepsTheConnectingPanel() {
        let model = makeModel(keys: [], connection: .connecting, device: knownTV(saved: []))
        #expect(model.controls == .empty)
        #expect(model.panel == .connecting)
    }

    @Test func savedKeysThatArriveWithTheDeviceShowAtOnce() {
        let model = makeModel(keys: [], connection: .connecting)
        #expect(model.panel == .connecting)
        model.update(knownTV(saved: savedKeys))
        #expect(model.controls == RemoteControls(supportedKeys: savedKeys))
        #expect(model.panel == nil)
    }
}
