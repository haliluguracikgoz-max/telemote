package app.telemote.features.auth

import app.telemote.backend.BackendError
import app.telemote.backend.BackendException
import app.telemote.backend.BackendUser
import app.telemote.backend.SessionChange
import app.telemote.backend.SignInResult
import app.telemote.backend.SignOutReason
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Who is signed in, for the whole app: one instance, made by the composition root and used on the
 * main thread.
 *
 * - Launch: [run] restores the session from the token store without network access (the app keeps
 *   its splash screen while the state is [State.Restoring]), refreshes it in the background and
 *   follows session changes. Offline, the user stays signed in.
 * - The server ending the session ([SignOutReason.SessionExpired]) signs the user out; a fresher
 *   copy of the user from the server ([SessionChange.Synced], e.g. its free window) replaces the
 *   one shown.
 * - [signOut] and account deletion (confirm, server call, then the injected `wipeLocalData`) run
 *   in [scope], the app's scope, so leaving the screen that started them does not stop them.
 *
 * @param auth the backend ([app.telemote.backend.BackendClient.asAuthService]).
 * @param scope the app's scope, for the work that must outlive a screen.
 * @param wipeLocalData removes everything the app keeps on this phone (saved TVs, their
 *   credentials, preferences) after the account was deleted on the server.
 */
class SessionModel(
    internal val auth: AuthService,
    private val scope: CoroutineScope,
    private val wipeLocalData: suspend () -> Unit = {},
) {
    /** Who is signed in. */
    sealed interface State {
        /** The stored session is being read at launch. */
        data object Restoring : State

        /** Nobody is signed in; [reason] says why the last session ended, if one did in this run. */
        data class SignedOut(val reason: SignOutReason?) : State

        data class SignedIn(val user: BackendUser) : State
    }

    /** Account deletion, as the settings screen shows it. */
    sealed interface DeletionState {
        data object Idle : DeletionState

        /** The confirmation is showing. */
        data object Confirming : DeletionState

        /** The server call (then the local wipe) is running. */
        data object Deleting : DeletionState

        /** The deletion failed; the account and the session are unchanged. */
        data class Failed(val issue: AuthIssue) : DeletionState
    }

    private val mutableState = MutableStateFlow<State>(State.Restoring)
    private val mutableDeletion = MutableStateFlow<DeletionState>(DeletionState.Idle)

    val state: StateFlow<State> = mutableState.asStateFlow()
    val deletion: StateFlow<DeletionState> = mutableDeletion.asStateFlow()

    /** The signed-in user (the account email for settings). */
    val user: BackendUser?
        get() = (state.value as? State.SignedIn)?.user

    val isSignedIn: Boolean
        get() = user != null

    /** Why the last session ended, while signed out. */
    val signOutReason: SignOutReason?
        get() = (state.value as? State.SignedOut)?.reason

    private val isDeleting: Boolean
        get() = deletion.value == DeletionState.Deleting

    // Launch

    /**
     * Restores the stored session, refreshes it in the background, then follows session changes,
     * until the calling coroutine is cancelled. Launch it once, at app start, in the app's scope.
     */
    suspend fun run() {
        coroutineScope {
            launch(start = CoroutineStart.UNDISPATCHED) { observeSessionChanges() }
            restore()
            refreshRestoredSession()
        }
    }

    /** Reads the stored session without network access; afterwards the state is signed in or out. */
    suspend fun restore() {
        if (state.value != State.Restoring) return
        val stored = try {
            auth.storedUser()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // The store cannot be read now: start signed out (signing in again replaces it).
            null
        }
        if (state.value == State.Restoring) {
            mutableState.value = stored?.let(State::SignedIn) ?: State.SignedOut(reason = null)
        }
    }

    /**
     * Validates the restored session in the background. Offline, rate-limited or server errors keep
     * the user signed in (the next call retries); a session the server ended signs out.
     */
    suspend fun refreshRestoredSession() {
        if (!isSignedIn) return
        try {
            val fresh = auth.refreshSession()
            if (isSignedIn) mutableState.value = State.SignedIn(fresh)
        } catch (error: CancellationException) {
            throw error
        } catch (error: BackendException) {
            if (error.error == BackendError.SessionExpired || error.error == BackendError.NotSignedIn) {
                endSession(SignOutReason.SessionExpired)
            }
        } catch (error: Exception) {
            // Keep the session: the next authenticated call refreshes again.
        }
    }

    /**
     * Follows session changes until the calling coroutine is cancelled. A session the server ended
     * signs out, and a fresher copy of the signed-in user replaces the one shown; the model's own
     * actions set the state themselves.
     */
    suspend fun observeSessionChanges() {
        auth.sessionChanges.collect { change ->
            when (change) {
                is SessionChange.SignedOut ->
                    if (change.reason == SignOutReason.SessionExpired && !isDeleting) {
                        endSession(SignOutReason.SessionExpired)
                    }
                is SessionChange.Synced -> {
                    val current = user
                    if (current != null && current.id == change.user.id && current != change.user) {
                        mutableState.value = State.SignedIn(change.user)
                    }
                }
                is SessionChange.SignedIn -> Unit
            }
        }
    }

    // Sign-in and sign-out

    /** The sign-in flow accepted a code. */
    internal fun completeSignIn(result: SignInResult) {
        mutableDeletion.value = DeletionState.Idle
        mutableState.value = State.SignedIn(result.user)
    }

    /** Signs out at once; the server session is revoked in the app's scope when reachable. */
    suspend fun signOut() {
        if (!isSignedIn || isDeleting) return
        endSession(SignOutReason.UserInitiated)
        scope.launch { auth.signOut() }.join()
    }

    // Account deletion

    /** Shows the deletion confirmation. */
    fun requestAccountDeletion() {
        if (!isSignedIn || isDeleting) return
        mutableDeletion.value = DeletionState.Confirming
    }

    /** Hides the confirmation or the failure. */
    fun cancelAccountDeletion() {
        if (isDeleting) return
        mutableDeletion.value = DeletionState.Idle
    }

    /**
     * Deletes the account on the server, wipes local data, and signs out. On failure the account and
     * the session stay, and [deletion] holds the issue.
     */
    suspend fun confirmAccountDeletion() {
        if (!isSignedIn || isDeleting) return
        mutableDeletion.value = DeletionState.Deleting
        scope.launch { deleteAccount() }.join()
    }

    private suspend fun deleteAccount() {
        try {
            auth.deleteAccount()
        } catch (error: CancellationException) {
            mutableDeletion.value = DeletionState.Idle
            throw error
        } catch (error: Exception) {
            when (val issue = AuthIssue.of(error)) {
                null -> mutableDeletion.value = DeletionState.Idle
                AuthIssue.SessionExpired -> {
                    mutableDeletion.value = DeletionState.Idle
                    endSession(SignOutReason.SessionExpired)
                }
                else -> mutableDeletion.value = DeletionState.Failed(issue)
            }
            return
        }
        try {
            wipeLocalData()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // The account is gone either way: sign out instead of keeping a deleted account.
        }
        mutableDeletion.value = DeletionState.Idle
        endSession(SignOutReason.AccountDeleted)
    }

    private fun endSession(reason: SignOutReason) {
        if (!isSignedIn) return
        mutableState.value = State.SignedOut(reason)
    }
}
