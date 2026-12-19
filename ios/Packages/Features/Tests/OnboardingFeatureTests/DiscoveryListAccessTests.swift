import RemoteCore
import Testing

@testable import OnboardingFeature

/// iOS's own local network prompt: while it is up, the app is not active and its connections are
/// already blocked, so discovery reports a refusal before the user has answered (#28).
@MainActor
@Suite("Discovery list under iOS's prompt")
struct DiscoveryListPromptTests {
    @Test func allowGoesStraightBackToTheSearch() async {
        let harness = await refusedUnderThePrompt()
        #expect(harness.model.phase == .searching)

        harness.model.appBecameActive()
        harness.discovery.send(.access(.undetermined))
        await expectEventually { harness.model.state.permission.latestAnswer == .undetermined }
        await passTheGrace(harness)
        #expect(harness.model.phase == .searching)
        // The search never stopped.
        #expect(harness.discovery.scanCount == 1)
        await harness.stop()
    }

    @Test func doNotAllowShowsRecoveryAfterTheGrace() async {
        let harness = await refusedUnderThePrompt()
        harness.model.appBecameActive()
        await harness.waitForTimers(2)
        harness.clock.advance(by: .milliseconds(999))
        #expect(harness.clock.sleeperCount == 2)
        #expect(harness.model.phase == .searching)

        harness.clock.advance(by: .milliseconds(1))
        await expectEventually { harness.model.phase == .permissionDenied }
        #expect(!harness.model.isRecheckingAccess)
        await harness.stop()
    }

    @Test func aRefusalJustAfterAllowDoesNotFlash() async {
        // It was on its way when the user tapped Allow; discovery corrects it a moment later.
        let harness = Harness()
        await harness.start()
        harness.model.appBecameInactive()
        harness.model.appBecameActive()
        harness.discovery.send(.access(.denied))
        await expectEventually { harness.model.state.permission.latestAnswer == .denied }
        #expect(harness.model.phase == .searching)

        harness.discovery.send(.access(.undetermined))
        await expectEventually { harness.model.state.permission.latestAnswer == .undetermined }
        await passTheGrace(harness)
        #expect(harness.model.phase == .searching)
        await harness.stop()
    }

    @Test func leavingTheAppAgainStartsTheGraceOver() async {
        let harness = await refusedUnderThePrompt()
        harness.model.appBecameActive()
        await harness.waitForTimers(2)
        harness.model.appBecameInactive()
        await harness.waitForTimers(1)
        harness.clock.advance(by: .seconds(1))
        #expect(harness.model.phase == .searching)

        harness.model.appBecameActive()
        await passTheGrace(harness)
        #expect(harness.model.phase == .permissionDenied)
        await harness.stop()
    }

    /// The first scan runs, the prompt is up, and discovery reported that connections are blocked.
    private func refusedUnderThePrompt() async -> Harness {
        let harness = Harness()
        await harness.start()
        harness.model.appBecameInactive()
        harness.discovery.send(.access(.undetermined))
        harness.discovery.send(.access(.denied))
        await expectEventually { harness.model.state.permission.latestAnswer == .denied }
        return harness
    }

    /// The app stays active for a second. Its timer waits next to the search window's.
    private func passTheGrace(_ harness: Harness) async {
        await harness.waitForTimers(2)
        harness.clock.advance(by: .seconds(1))
        await expectEventually { !harness.model.state.permission.isHoldingRefusals }
    }
}

@MainActor
@Suite("Discovery list recovery screen")
struct DiscoveryListRecoveryTests {
    @Test func leavesByItselfWhenConnectionsGetOutAgain() async {
        let harness = Harness()
        await harness.start()
        harness.discovery.send(.access(.undetermined))
        harness.discovery.send(.access(.denied))
        await expectEventually { harness.model.phase == .permissionDenied }

        harness.discovery.send(.access(.undetermined))
        await expectEventually { harness.model.phase == .searching }
        #expect(harness.discovery.scanCount == 1)
        await harness.stop()
    }

    @Test func comingBackToTheScreenChecksAgain() async {
        let harness = Harness()
        await harness.start()
        harness.discovery.send(.access(.denied))
        await expectEventually { harness.model.phase == .permissionDenied }
        await harness.stop()

        // Access is on now, and no TV answers yet: the old refusal must not keep the screen.
        let model = harness.model
        let secondRun = Task {
            await model.run()
        }
        await expectEventually { harness.discovery.scanCount == 2 }
        #expect(model.isRecheckingAccess)
        await harness.waitForTimers(2)
        harness.clock.advance(by: .seconds(2))
        await expectEventually { model.phase == .searching }
        secondRun.cancel()
        await secondRun.value
    }

    @Test func aRecheckDoesNotFlashTheList() async {
        let harness = Harness()
        await harness.start()
        harness.discovery.send(.access(.denied))
        await expectEventually { harness.model.phase == .permissionDenied }

        // Every scan starts with .undetermined, and Bonjour can list a TV while connections are
        // blocked: neither says that access is back.
        harness.model.checkAgainTapped()
        await expectEventually { harness.discovery.scanCount == 2 }
        harness.discovery.send(.access(.undetermined))
        harness.discovery.send(.devices([Samples.tv(.androidTVRemote)]))
        await expectEventually { harness.model.tvs.count == 1 }
        #expect(harness.model.phase == .permissionDenied)
        #expect(harness.model.isRecheckingAccess)

        harness.discovery.send(.access(.denied))
        await expectEventually { !harness.model.isRecheckingAccess }
        #expect(harness.model.phase == .permissionDenied)
        await harness.stop()
    }
}
