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
        (.connectionRefused, .problem(.unreachable)),
        (.timedOut, .problem(.unreachable)),
        (.cancelled, .problem(.unreachable)),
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
        #expect(model.panel?.offersHelp == true)
        model.performPanelAction()
        #expect(model.isBusy)
        await model.waitUntilIdle()
        #expect(await sink.calls == [.reconnect])
    }

    @Test(arguments: [TVError.timedOut, .protocolViolation("Bad frame")])
    func aProblemThatMayPassOffersToTryAgainThenHelp(error: TVError) async {
        let model = makeModel(connection: .failed(error))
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

    // MARK: - The toast beside the panel

    @Test func aFailedTryAgainLeavesTheAdviceToThePanel() async {
        await sink.fail(.reconnect, with: .unreachable)
        let model = makeModel(connection: .failed(.unreachable))
        model.performPanelAction()
        await model.waitUntilIdle()
        #expect(model.visibleToast == nil)
        // The error haptic still plays, and the app still learns what failed.
        #expect(model.failureCount == 1)
        #expect(model.toast?.issue == .unreachable)
    }

    @Test func aToastLeavesWhenThePanelSaysToRestartTheTV() async {
        await sink.fail(.tap(.up), with: .timedOut)
        let model = makeModel()
        model.activate(.up)
        await model.waitUntilIdle()
        #expect(model.visibleToast?.issue == .unreachable)
        model.apply(ControllerState(connection: .failed(.unreachable)))
        #expect(model.visibleToast == nil)
        // Trying again takes the panel away and must not bring the toast back.
        model.apply(ControllerState(connection: .reconnecting(attempt: 1)))
        #expect(model.panel == nil)
        #expect(model.visibleToast == nil)
    }

    @Test func anotherFailureShowsItsToastBesideThePanel() async {
        await sink.fail(.reconnect, with: .protocolViolation("Bad frame"))
        let model = makeModel(connection: .failed(.unreachable))
        model.performPanelAction()
        await model.waitUntilIdle()
        #expect(model.visibleToast?.issue == .unexpectedReply)
    }

    /// "Your TV is off" and "Make sure it's on" ask for the same thing.
    @Test func aFailedWakeShowsItsToastBesideThePanel() async {
        await sink.fail(.wake, with: .unreachable)
        let model = makeModel(connection: .asleep, device: Fixtures.wakeableDevice)
        model.performPanelAction()
        await model.waitUntilIdle()
        #expect(model.panel == .asleep(canWake: true))
        #expect(model.visibleToast?.issue == .unreachable)
    }
}
