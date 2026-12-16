package app.telemote.features.auth

import app.cash.turbine.test
import app.telemote.backend.BackendError
import app.telemote.backend.BackendUser
import app.telemote.backend.SessionChange
import app.telemote.backend.SignInResult
import app.telemote.backend.SignOutReason
import app.telemote.features.auth.SessionModel.DeletionState
import app.telemote.features.auth.SessionModel.State
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionModelTest {
    private class WipeRecorder {
        var wipeCount = 0
            private set

        fun wipe() {
            wipeCount += 1
        }
    }

    private fun TestScope.model(auth: AuthService, wipe: WipeRecorder? = null): SessionModel =
        SessionModel(auth, scope = backgroundScope, wipeLocalData = { wipe?.wipe() })

    /** A model that restored its stored session. */
    private suspend fun TestScope.restored(auth: AuthService, wipe: WipeRecorder? = null): SessionModel =
        model(auth, wipe).also { it.restore() }

    @Test
    fun aStoredSessionIsRestoredWithoutNetwork() = runTest {
        val auth = FakeAuthService.signedIn()
        val model = model(auth)
        assertEquals(State.Restoring, model.state.value)
        assertFalse(model.isSignedIn)

        model.restore()

        assertEquals(State.SignedIn(TestData.user), model.state.value)
        assertEquals(TestData.user, model.user)
        assertTrue(model.isSignedIn)
        assertEquals(0, auth.refreshCount)
        assertEquals(State.SignedOut(reason = null), restored(FakeAuthService()).state.value)
    }

    @Test
    fun anUnreadableStoreStartsSignedOut() = runTest {
        val auth = FakeAuthService(FakeAuthService.Script(storedUser = TestData.user, storedUserFails = true))

        val model = restored(auth)

        assertEquals(State.SignedOut(reason = null), model.state.value)
        model.refreshRestoredSession()
        assertEquals(0, auth.refreshCount)
    }

    @Test
    fun theBackgroundRefreshUpdatesTheUser() = runTest {
        val auth = FakeAuthService.signedIn()
        auth.update { it.copy(refresh = Result.success(TestData.freshUser)) }
        val model = restored(auth)

        model.refreshRestoredSession()

        assertEquals(State.SignedIn(TestData.freshUser), model.state.value)
    }

    @Test
    fun aFailedRefreshKeepsTheSession() = runTest {
        val kept = listOf(BackendError.Offline, BackendError.Server(status = 503), BackendError.RateLimited(retryAfterSeconds = 9))
        for (error in kept) {
            val auth = FakeAuthService.signedIn()
            auth.update { it.copy(refresh = failure(error)) }
            val model = restored(auth)

            model.refreshRestoredSession()

            assertEquals("$error", State.SignedIn(TestData.user), model.state.value)
        }
    }

    @Test
    fun aRefreshTheServerRejectsSignsOut() = runTest {
        for (error in listOf(BackendError.SessionExpired, BackendError.NotSignedIn)) {
            val auth = FakeAuthService.signedIn()
            auth.update { it.copy(refresh = failure(error)) }
            val model = restored(auth)

            model.refreshRestoredSession()

            assertEquals("$error", State.SignedOut(SignOutReason.SessionExpired), model.state.value)
            assertEquals(SignOutReason.SessionExpired, model.signOutReason)
        }
    }

    @Test
    fun runRestoresRefreshesThenFollowsSessionChanges() = runTest {
        val auth = FakeAuthService.signedIn()
        auth.update { it.copy(refresh = Result.success(TestData.freshUser)) }
        val model = model(auth)

        val refresh = auth.hold(AuthCall.Refresh)

        model.state.test {
            assertEquals(State.Restoring, awaitItem())
            backgroundScope.launch { model.run() }
            assertEquals(State.SignedIn(TestData.user), awaitItem())
            assertEquals(1, auth.observerCount)
            refresh.complete(Unit)
            assertEquals(State.SignedIn(TestData.freshUser), awaitItem())

            val renewed = BackendUser(id = "user-1", email = "user@example.com", trialEndsAt = TestData.start)
            auth.emit(SessionChange.Synced(renewed, TestData.observation))
            assertEquals(State.SignedIn(renewed), awaitItem())
            auth.emit(SessionChange.Synced(BackendUser(id = "someone-else", email = "other@example.com"), TestData.observation))
            auth.emit(SessionChange.SignedIn(BackendUser(id = "someone-else", email = "other@example.com")))
            auth.emit(SessionChange.SignedOut(SignOutReason.UserInitiated))
            auth.emit(SessionChange.SignedOut(SignOutReason.SessionExpired))
            assertEquals(State.SignedOut(SignOutReason.SessionExpired), awaitItem())
        }
    }

    @Test
    fun signOutEndsTheSessionAtOnce() = runTest {
        val auth = FakeAuthService.signedIn()
        val model = restored(auth)

        model.signOut()

        assertEquals(State.SignedOut(SignOutReason.UserInitiated), model.state.value)
        assertEquals(1, auth.signOutCount)
        model.signOut()
        assertEquals(1, auth.signOutCount)
    }

    @Test
    fun signOutRevokesEvenWhenTheCallerLeaves() = runTest {
        val auth = FakeAuthService.signedIn()
        val model = restored(auth)

        val revoke = auth.hold(AuthCall.SignOut)

        val caller = launch { model.signOut() }
        runCurrent()
        assertEquals(State.SignedOut(SignOutReason.UserInitiated), model.state.value)
        caller.cancel()
        revoke.complete(Unit)
        runCurrent()

        assertEquals(1, auth.finishedSignOutCount)
    }

    @Test
    fun deletionAsksFirstThenWipesAndSignsOut() = runTest {
        val auth = FakeAuthService.signedIn()
        val wipes = WipeRecorder()
        val model = restored(auth, wipes)

        model.requestAccountDeletion()
        assertEquals(DeletionState.Confirming, model.deletion.value)
        model.cancelAccountDeletion()
        assertEquals(DeletionState.Idle, model.deletion.value)

        model.requestAccountDeletion()
        val gate = auth.hold(AuthCall.Delete)
        val deleting = launch { model.confirmAccountDeletion() }
        runCurrent()
        assertEquals(DeletionState.Deleting, model.deletion.value)
        model.signOut()
        model.cancelAccountDeletion()
        model.requestAccountDeletion()
        assertEquals(DeletionState.Deleting, model.deletion.value)
        assertEquals(0, auth.signOutCount)
        gate.complete(Unit)
        deleting.join()

        assertEquals(1, auth.deleteCount)
        assertEquals(1, wipes.wipeCount)
        assertEquals(DeletionState.Idle, model.deletion.value)
        assertEquals(State.SignedOut(SignOutReason.AccountDeleted), model.state.value)
    }

    @Test
    fun aFailedDeletionKeepsTheAccountAndExplains() = runTest {
        val auth = FakeAuthService.signedIn()
        auth.update { it.copy(delete = failure(BackendError.Offline)) }
        val wipes = WipeRecorder()
        val model = restored(auth, wipes)

        model.requestAccountDeletion()
        model.confirmAccountDeletion()

        assertEquals(DeletionState.Failed(AuthIssue.Offline), model.deletion.value)
        assertEquals(State.SignedIn(TestData.user), model.state.value)
        assertEquals(0, wipes.wipeCount)
        model.cancelAccountDeletion()
        assertEquals(DeletionState.Idle, model.deletion.value)
    }

    @Test
    fun aCancelledDeletionCallChangesNothing() = runTest {
        val auth = FakeAuthService.signedIn()
        auth.update { it.copy(delete = failure(BackendError.Cancelled)) }
        val model = restored(auth)

        model.requestAccountDeletion()
        model.confirmAccountDeletion()

        assertEquals(DeletionState.Idle, model.deletion.value)
        assertEquals(State.SignedIn(TestData.user), model.state.value)
    }

    @Test
    fun deletionFinishesWhenTheScreenLeaves() = runTest {
        val auth = FakeAuthService.signedIn()
        val wipes = WipeRecorder()
        val model = restored(auth, wipes)
        val gate = auth.hold(AuthCall.Delete)

        val screen = launch { model.confirmAccountDeletion() }
        runCurrent()
        screen.cancel()
        gate.complete(Unit)
        runCurrent()

        assertEquals(1, wipes.wipeCount)
        assertEquals(State.SignedOut(SignOutReason.AccountDeleted), model.state.value)
    }

    @Test
    fun aSessionThatEndsDuringDeletionSignsOutWithoutWiping() = runTest {
        val auth = FakeAuthService.signedIn()
        val wipes = WipeRecorder()
        val model = restored(auth, wipes)
        backgroundScope.launch { model.observeSessionChanges() }
        runCurrent()
        assertEquals(1, auth.observerCount)
        val gate = auth.hold(AuthCall.Delete)
        auth.update { it.copy(delete = failure(BackendError.SessionExpired)) }
        val deleting = launch { model.confirmAccountDeletion() }
        runCurrent()
        assertEquals(DeletionState.Deleting, model.deletion.value)

        // The client reports the ended session while the deletion call is still running.
        auth.emit(SessionChange.SignedOut(SignOutReason.SessionExpired))
        auth.emit(SessionChange.Synced(TestData.freshUser, TestData.observation))
        runCurrent()
        assertEquals(TestData.freshUser, model.user)
        assertEquals(DeletionState.Deleting, model.deletion.value)
        gate.complete(Unit)
        deleting.join()

        assertEquals(State.SignedOut(SignOutReason.SessionExpired), model.state.value)
        assertEquals(DeletionState.Idle, model.deletion.value)
        assertEquals(0, wipes.wipeCount)
    }

    @Test
    fun deletionNeedsASignedInUser() = runTest {
        val auth = FakeAuthService()
        val model = restored(auth)
        assertNull(model.user)

        model.requestAccountDeletion()
        model.confirmAccountDeletion()

        assertEquals(DeletionState.Idle, model.deletion.value)
        assertEquals(0, auth.deleteCount)
        model.completeSignIn(SignInResult(TestData.user, isNewUser = false))
        assertEquals(State.SignedIn(TestData.user), model.state.value)
    }
}
