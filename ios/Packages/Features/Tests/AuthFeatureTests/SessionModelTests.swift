import BackendClient
import Testing

@testable import AuthFeature

@Suite("Session model")
@MainActor
struct SessionModelTests {
    @Test func aStoredSessionIsRestoredWithoutNetwork() {
        let auth = FakeAuthService.signedIn()
        let model = SessionModel(auth: auth)
        #expect(model.state == .signedIn(TestData.user))
        #expect(model.user == TestData.user)
        #expect(model.isSignedIn)
        #expect(auth.refreshCount == 0)
        #expect(SessionModel(auth: FakeAuthService()).state == .signedOut(nil))
    }

    @Test func theBackgroundRefreshUpdatesTheUser() async {
        let auth = FakeAuthService.signedIn()
        auth.update { $0.refresh = .success(TestData.freshUser) }
        let model = SessionModel(auth: auth)

        await model.refreshRestoredSession()

        #expect(model.state == .signedIn(TestData.freshUser))
    }

    nonisolated static let keptOnRefresh: [BackendError] = [
        .offline,
        .server(status: 503),
        .rateLimited(retryAfterSeconds: 9),
    ]

    @Test(arguments: SessionModelTests.keptOnRefresh)
    func aFailedRefreshKeepsTheSession(error: BackendError) async {
        let auth = FakeAuthService.signedIn()
        auth.update { $0.refresh = .failure(error) }
        let model = SessionModel(auth: auth)

        await model.refreshRestoredSession()

        #expect(model.state == .signedIn(TestData.user))
    }

    @Test func aRefreshTheServerRejectsSignsOut() async {
        let auth = FakeAuthService.signedIn()
        auth.update { $0.refresh = .failure(.sessionExpired) }
        let model = SessionModel(auth: auth)

        await model.refreshRestoredSession()

        #expect(model.state == .signedOut(.sessionExpired))
        #expect(model.signOutReason == .sessionExpired)
    }

    @Test func runRefreshesThenFollowsSessionChanges() async {
        let auth = FakeAuthService.signedIn()
        auth.update { $0.refresh = .success(TestData.freshUser) }
        let model = SessionModel(auth: auth)
        let running = Task { await model.run() }

        #expect(await waitUntil { model.user == TestData.freshUser && auth.observerCount == 1 })
        let renewed = BackendUser(id: "user-1", email: "user@example.com", trialEndsAt: TestData.start)
        auth.emit(.synced(renewed, TestData.observation))
        #expect(await waitUntil { model.user == renewed })
        auth.emit(.synced(BackendUser(id: "someone-else", email: "other@example.com"), TestData.observation))
        auth.emit(.signedOut(.sessionExpired))
        #expect(await waitUntil { model.state == .signedOut(.sessionExpired) })

        running.cancel()
        await running.value
    }

    @Test func signOutEndsTheSessionAtOnce() async {
        let auth = FakeAuthService.signedIn()
        let model = SessionModel(auth: auth)

        await model.signOut()

        #expect(model.state == .signedOut(.userInitiated))
        #expect(auth.signOutCount == 1)
        await model.signOut()
        #expect(auth.signOutCount == 1)
    }

    @Test func deletionAsksFirstThenWipesAndSignsOut() async {
        let auth = FakeAuthService.signedIn()
        let wipes = WipeRecorder()
        let model = SessionModel(auth: auth) { wipes.wipe() }

        model.requestAccountDeletion()
        #expect(model.deletion == .confirming)
        model.cancelAccountDeletion()
        #expect(model.deletion == .idle)

        model.requestAccountDeletion()
        let gate = auth.hold(.delete)
        let deleting = Task { await model.confirmAccountDeletion() }
        #expect(await waitUntil { model.deletion == .deleting })
        await model.signOut()
        model.cancelAccountDeletion()
        #expect(model.deletion == .deleting)
        #expect(auth.signOutCount == 0)
        await gate.open()
        await deleting.value

        #expect(auth.deleteCount == 1)
        #expect(wipes.wipeCount == 1)
        #expect(model.deletion == .idle)
        #expect(model.state == .signedOut(.accountDeleted))
    }

    @Test func aFailedDeletionKeepsTheAccountAndExplains() async {
        let auth = FakeAuthService.signedIn()
        auth.update { $0.delete = .failure(.offline) }
        let wipes = WipeRecorder()
        let model = SessionModel(auth: auth) { wipes.wipe() }

        model.requestAccountDeletion()
        await model.confirmAccountDeletion()

        #expect(model.deletion == .failed(.offline))
        #expect(model.state == .signedIn(TestData.user))
        #expect(wipes.wipeCount == 0)
        model.cancelAccountDeletion()
        #expect(model.deletion == .idle)
    }

    @Test func aSessionThatEndsDuringDeletionSignsOutWithoutWiping() async {
        let auth = FakeAuthService.signedIn()
        let wipes = WipeRecorder()
        let model = SessionModel(auth: auth) { wipes.wipe() }
        let observing = Task { await model.observeSessionChanges() }
        #expect(await waitUntil { auth.observerCount == 1 })
        let gate = auth.hold(.delete)
        auth.update { $0.delete = .failure(.sessionExpired) }
        let deleting = Task { await model.confirmAccountDeletion() }
        #expect(await waitUntil { model.deletion == .deleting })

        // The client reports the ended session while the deletion call is still running.
        auth.emit(.signedOut(.sessionExpired))
        auth.emit(.synced(TestData.freshUser, TestData.observation))
        #expect(await waitUntil { model.user == TestData.freshUser })
        #expect(model.deletion == .deleting)
        await gate.open()
        await deleting.value

        #expect(model.state == .signedOut(.sessionExpired))
        #expect(model.deletion == .idle)
        #expect(wipes.wipeCount == 0)
        observing.cancel()
        await observing.value
    }
}
