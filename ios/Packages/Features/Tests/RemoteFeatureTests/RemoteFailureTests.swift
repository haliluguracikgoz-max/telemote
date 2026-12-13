import Foundation
import RemoteCore
import Testing

@testable import RemoteFeature

@MainActor
@Suite("Remote failures and toasts", .timeLimit(.minutes(1)))
struct RemoteFailureTests: RemoteModelTesting {
    let sink = RecordingSink()
    let scheduler = ManualScheduler()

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
        scheduler.advance(by: .milliseconds(3_900))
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
}
