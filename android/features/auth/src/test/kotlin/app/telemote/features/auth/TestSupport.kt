package app.telemote.features.auth

import app.telemote.backend.BackendError
import app.telemote.backend.BackendException
import app.telemote.backend.BackendUser
import app.telemote.backend.EmailCodeDelivery
import app.telemote.backend.ServerTimeObservation
import app.telemote.backend.SessionChange
import app.telemote.backend.SignInResult
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

object TestData {
    val start: Instant = Instant.ofEpochSecond(1_800_000_000)
    val user = BackendUser(id = "user-1", email = "user@example.com")

    /** [user] as the server sends it after the account's first sign-in. */
    val freshUser = BackendUser(
        id = "user-1",
        email = "user@example.com",
        firstLoginAt = start,
        trialEndsAt = start.plusSeconds(86_400),
    )
    val observation = ServerTimeObservation(serverTime = start, receivedAt = start)
}

/** The [FakeAuthService] calls a test can hold in flight. */
enum class AuthCall {
    Start,
    Verify,
    Refresh,
    SignOut,
    Delete,
}

data class StartCall(val email: String, val locale: String?)

data class VerifyCall(val email: String, val code: String)

fun failure(error: BackendError): Result<Nothing> = Result.failure(BackendException(error))

/**
 * A scripted [AuthService]: answers come from its [Script], calls are recorded, [hold] keeps calls
 * in flight until the returned gate completes, and [emit] reports a session change. Tests run on one
 * thread (the test scheduler), so it needs no lock.
 */
class FakeAuthService(private var script: Script = Script()) : AuthService {
    data class Script(
        val storedUser: BackendUser? = null,
        val storedUserFails: Boolean = false,
        val start: Result<EmailCodeDelivery> = Result.success(EmailCodeDelivery()),
        val verify: Result<SignInResult> = Result.success(SignInResult(TestData.user, isNewUser = true)),
        val refresh: Result<BackendUser> = Result.success(TestData.user),
        val delete: Result<Unit> = Result.success(Unit),
    )

    val starts = mutableListOf<StartCall>()
    val verifies = mutableListOf<VerifyCall>()
    var refreshCount = 0
        private set
    var signOutCount = 0
        private set

    /** Sign-outs that ran to the end (past a held gate). */
    var finishedSignOutCount = 0
        private set
    var deleteCount = 0
        private set

    private val gates = mutableMapOf<AuthCall, CompletableDeferred<Unit>>()
    private val changes = MutableSharedFlow<SessionChange>(extraBufferCapacity = 16)

    /** Collectors of [sessionChanges] right now. */
    val observerCount: Int
        get() = changes.subscriptionCount.value

    /** Changes the answers to later calls. */
    fun update(change: (Script) -> Script) {
        script = change(script)
    }

    /** Keeps later calls of [call] waiting until the returned gate completes. */
    fun hold(call: AuthCall): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { gates[call] = it }

    /** Reports [change] to every session observer. */
    fun emit(change: SessionChange) {
        check(changes.tryEmit(change)) { "the change buffer is full" }
    }

    override suspend fun storedUser(): BackendUser? {
        if (script.storedUserFails) throw java.io.IOException("unreadable")
        return script.storedUser
    }

    override suspend fun startEmailSignIn(email: String, locale: String?): EmailCodeDelivery {
        starts += StartCall(email, locale)
        pass(AuthCall.Start)
        return script.start.getOrThrow()
    }

    override suspend fun verifyEmailCode(email: String, code: String): SignInResult {
        verifies += VerifyCall(email, code)
        pass(AuthCall.Verify)
        return script.verify.getOrThrow()
    }

    override suspend fun refreshSession(): BackendUser {
        refreshCount += 1
        pass(AuthCall.Refresh)
        return script.refresh.getOrThrow()
    }

    override suspend fun signOut() {
        signOutCount += 1
        pass(AuthCall.SignOut)
        finishedSignOutCount += 1
    }

    override suspend fun deleteAccount() {
        deleteCount += 1
        pass(AuthCall.Delete)
        script.delete.getOrThrow()
    }

    override val sessionChanges: Flow<SessionChange>
        get() = changes

    private suspend fun pass(call: AuthCall) {
        gates[call]?.await()
    }

    companion object {
        /** A service whose token store holds [user]. */
        fun signedIn(user: BackendUser = TestData.user): FakeAuthService = FakeAuthService(Script(storedUser = user))
    }
}

/** A clock the test moves by hand. */
class TestClock(private var current: Instant = TestData.start) : Clock() {
    val now: Instant
        get() = current

    fun advance(seconds: Long) {
        current = current.plusSeconds(seconds)
    }

    override fun instant(): Instant = current

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId?): Clock = this
}

/** Makes [dispatcher] the main dispatcher (ViewModels' `viewModelScope`) for each test. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(val dispatcher: TestDispatcher = StandardTestDispatcher()) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(dispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}
