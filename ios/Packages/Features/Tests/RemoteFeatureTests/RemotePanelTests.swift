import Foundation
import RemoteCore
import Testing

@testable import RemoteFeature

@MainActor
@Suite("Remote panels", .timeLimit(.minutes(1)))
struct RemotePanelTests: RemoteModelTesting {
    let sink = RecordingSink()
    let scheduler = ManualScheduler()

    @Test func aConnectedTVShowsItsControls() {
        #expect(makeModel().panel == nil)
        #expect(makeModel(connection: .reconnecting(attempt: 1)).panel == nil)
    }

    @Test func aTVWithoutKnownKeysShowsThatItConnects() {
        let model = makeModel(keys: [], connection: .connecting)
        #expect(model.panel == .connecting)
        #expect(model.panel?.action == nil)
        #expect(model.panel?.offersHelp == false)
    }

    @Test func aSleepingTVOffersToWakeItOnlyWhenItCan() {
        let asleep = makeModel(connection: .asleep)
        #expect(asleep.panel == .asleep(canWake: false))
        #expect(asleep.panel?.action == .reconnect)
        #expect(asleep.panel?.offersHelp == true)
        let wakeable = makeModel(connection: .asleep, device: Fixtures.wakeableDevice)
        #expect(wakeable.panel == .asleep(canWake: true))
        #expect(wakeable.panel?.action == .wake)
    }

    @Test(arguments: [
        (TVError.unreachable, RemotePanel.unreachable),
        (.timedOut, .unreachable),
        (.cancelled, .unreachable),
        (.unauthorized, .pairingLost),
        (.pairingRequired, .pairingLost),
        (.pairingTimedOut, .unansweredPrompt(.accept)),
        (.protocolViolation("Bad frame"), .problem(.unexpectedReply)),
        (.disabledRemotely, .paused),
        (.certificateChanged, .problem(.certificateChanged)),
        (.limitedMode, .problem(.limitedMode)),
    ])
    func eachFailureHasItsPanel(error: TVError, panel: RemotePanel) {
        #expect(makeModel(connection: .failed(error)).panel == panel)
    }

    @Test func pairingAsksToPairAgain() {
        let routes = RouteRecorder()
        let model = makeModel(connection: .failed(.pairingRejected))
        model.onRoute = { routes.record($0) }
        #expect(model.panel?.action == .pairAgain)
        model.performPanelAction()
        #expect(routes.routes == [.pairAgain(Fixtures.device.id)])
    }

    @Test func theButtonWakesASleepingTV() async {
        let model = makeModel(connection: .asleep, device: Fixtures.wakeableDevice)
        model.performPanelAction()
        #expect(model.isBusy)
        await model.waitUntilIdle()
        #expect(!model.isBusy)
        #expect(await sink.calls == [.wake])
    }

    @Test func theButtonTriesAgainWhenTheTVDoesNotAnswer() async {
        let model = makeModel(connection: .failed(.unreachable))
        model.performPanelAction()
        #expect(model.isBusy)
        await model.waitUntilIdle()
        #expect(await sink.calls == [.reconnect])
    }

    @Test func anUnexpectedReplyOffersToTryAgainThenHelp() async {
        let model = makeModel(connection: .failed(.protocolViolation("Bad frame")))
        #expect(model.panel?.action == .reconnect)
        #expect(model.panel?.offersHelp == true)
        model.performPanelAction()
        await model.waitUntilIdle()
        #expect(await sink.calls == [.reconnect])
    }

    @Test func helpOpensTroubleshootingWithTheFailure() {
        let routes = RouteRecorder()
        let model = makeModel(connection: .failed(.certificateChanged))
        model.onRoute = { routes.record($0) }
        model.performPanelAction()
        model.troubleshoot()
        let expected = RemoteRoute.troubleshooting(Fixtures.device.tvProtocol, .certificateChanged)
        #expect(routes.routes == [expected, expected])
    }

    @Test func aPausedTVHasNoButton() {
        let routes = RouteRecorder()
        let model = makeModel(connection: .failed(.disabledRemotely))
        model.onRoute = { routes.record($0) }
        model.performPanelAction()
        #expect(model.panel?.action == nil)
        #expect(routes.routes.isEmpty)
        #expect(!model.isBusy)
    }
}
