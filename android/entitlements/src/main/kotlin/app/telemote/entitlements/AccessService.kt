package app.telemote.entitlements

import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What [AccessService] publishes: the access decision and the values behind it. */
data class AccessStatus(
    /** The current decision. It starts from the cache, so the first frame after launch has it. */
    val state: AccessState = AccessState.Unknown,
    /**
     * Time left in the free window, updated whenever the banner's displayed value changes; null outside
     * the window.
     */
    val freeTimeRemaining: Duration? = null,
    /**
     * The latest `premium` status (the plan section shows the renewal date and billing problems); null
     * before the first one arrives.
     */
    val premium: PremiumStatus? = null,
    /** The signed-in account's free window; null until the backend reported it. */
    val freeWindow: FreeWindow? = null,
    /** The signed-in backend user id (also the RevenueCat app user id); null when signed out. */
    val userId: String? = null,
)

/**
 * The signed-in account's access (ADR 0002): the free window from the backend combined with the
 * `premium` entitlement from the purchase provider, evaluated again by itself when the window ends or a
 * subscription lapses, and cached so that a cold start or an offline launch knows the state at once.
 *
 * The app keeps one instance for its lifetime and routes on `status.state`: [AccessState.Locked] shows
 * the hard paywall, [AccessState.InFreeWindow] the app with the banner, [AccessState.Subscribed] the app,
 * [AccessState.Unknown] a neutral progress state.
 *
 * Every change runs on [dispatcher] one at a time (the app passes `Dispatchers.IO`: the cache is a file).
 * The constructor reads the cache at once, without waiting for anything.
 */
class AccessService(
    private val purchases: PurchaseProviding,
    private val cache: AccessCacheStoring,
    private val clock: AccessClock,
    /** The account signed in at launch (from the session store); null when signed out. */
    signedInUserId: String?,
    /** The scope the service's work lives in (the app's process scope; tests pass their own). */
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher,
    private val policy: AccessPolicy = AccessPolicy(),
) {
    private val confined = dispatcher.limitedParallelism(1)
    private val scope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]) + confined)
    private val mutableStatus = MutableStateFlow(AccessStatus())

    /** The access decision and the values behind it. */
    val status: StateFlow<AccessStatus> = mutableStatus.asStateFlow()

    @Volatile private var serverClock = ServerClock()
    private var timer: Job? = null
    private var updates: Job? = null

    /** Purchases still have to be linked to the signed-in account (the last `logIn` did not succeed yet). */
    private var needsLogIn = false

    /**
     * The account the store is on: the account signed in at launch (the store is configured with it), then
     * the account of the last successful `logIn`. A sign-out that keeps the store linked leaves it on that
     * account until the next sign-in's `logIn` switches it.
     */
    private var storeUserId: String? = null

    /**
     * The `logIn` running and its account. Statuses from the updates wait until it finished, and a second
     * link of the same account waits for it instead of starting another.
     */
    private var linking: Linking? = null
    private var savedSnapshot: AccessSnapshot? = null

    private class Linking(val userId: String, val done: Deferred<PurchaseError?>)

    init {
        if (signedInUserId != null) {
            storeUserId = signedInUserId
            needsLogIn = true
            val snapshot = try {
                cache.load()?.takeIf { it.userId == signedInUserId }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unreadable: Exception) {
                null
            }
            if (snapshot != null) {
                serverClock = snapshot.serverClock
                savedSnapshot = snapshot
            }
            val evaluation = policy.evaluate(snapshot?.freeWindow, snapshot?.premium, serverClock, clock.reading())
            mutableStatus.value = AccessStatus(
                state = evaluation.state,
                freeTimeRemaining = evaluation.freeTimeRemaining,
                premium = snapshot?.premium,
                freeWindow = snapshot?.freeWindow,
                userId = signedInUserId,
            )
        }
    }

    /**
     * Starts following `premium` updates, links purchases to the signed-in account and schedules the next
     * evaluation. Call once at launch.
     */
    fun start() {
        scope.launch {
            if (updates != null) return@launch
            updates = scope.launch {
                purchases.premiumStatusUpdates().collect { receive(it) }
            }
            evaluate()
            if (current.userId != null) {
                scope.launch { linkAccountIfNeeded() }
            }
        }
    }

    /** Stops the updates and the timer. The app never needs it; tests call it. */
    suspend fun stop() {
        withContext(confined) {
            updates?.cancel()
            updates = null
            timer?.cancel()
            timer = null
        }
    }

    /**
     * After a successful sign-in (email code verified): applies the account's free window and server time
     * from the response, then links purchases to the account.
     */
    suspend fun signIn(userId: String, freeWindow: FreeWindow?, serverTime: ServerTimeSample?) {
        withContext(confined) {
            var premium = current.premium
            if (current.userId != userId) {
                premium = null
                serverClock = ServerClock()
                savedSnapshot = null
            }
            mutableStatus.value = current.copy(userId = userId, freeWindow = freeWindow, premium = premium)
            if (serverTime != null) {
                serverClock = serverClock.recording(serverTime, clock.reading())
            }
            needsLogIn = true
            evaluate()
            linkAccountIfNeeded()
        }
    }

    /**
     * After a token refresh or `GET /v1/me` of the signed-in account. Values of another account are
     * ignored.
     */
    suspend fun updateAccount(userId: String, freeWindow: FreeWindow?, serverTime: ServerTimeSample?) {
        withContext(confined) {
            if (userId != current.userId) return@withContext
            if (freeWindow != null) {
                mutableStatus.value = current.copy(freeWindow = freeWindow)
            }
            if (serverTime != null) {
                serverClock = serverClock.recording(serverTime, clock.reading())
            }
            evaluate()
        }
    }

    /**
     * After sign-out, an ended session or account deletion: forgets the account's state.
     *
     * [keepsStoreLinked] (after the user signed out) leaves the store on the account until the next
     * sign-in's `logIn` switches it, and pauses it ([PurchaseProviding.pause]): nothing reaches the store
     * meanwhile, and the next sign-in does not have to configure the SDK again. Nothing of the old account
     * reaches the next one: its statuses are ignored and [linkPurchases] links first.
     *
     * Otherwise (after account deletion or an ended session, whose account may be gone, and by default)
     * purchases are unlinked ([PurchaseProviding.unlink]): left on a deleted account, the store would bring
     * it back with its next refresh.
     */
    suspend fun signOut(keepsStoreLinked: Boolean = false) {
        withContext(confined) {
            mutableStatus.value = current.copy(userId = null, freeWindow = null, premium = null)
            serverClock = ServerClock()
            needsLogIn = false
            linking = null
            savedSnapshot = null
            try {
                cache.clear()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Best effort: the snapshot names its account, so another account never reads it.
            }
            evaluate()
            if (keepsStoreLinked) {
                purchases.pause()
            } else {
                storeUserId = null
                try {
                    purchases.unlink()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    // Nothing to keep: the next sign-in links again. Any failure, as iOS's `try?`: a sign-out
                    // never fails.
                }
            }
        }
    }

    /**
     * When the app returns to the foreground: links purchases if that failed before, reads the `premium`
     * status again and evaluates again. Failures (offline) keep the current state.
     */
    suspend fun refresh() {
        withContext(confined) {
            val userId = current.userId
            if (userId != null) {
                if (needsLogIn) {
                    linkAccountIfNeeded()
                } else {
                    val status = try {
                        purchases.premiumStatus()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        // Offline, or any other failure (iOS's `try?`): the current state stays.
                        null
                    }
                    if (status != null && current.userId == userId) {
                        applyStatus(status)
                    }
                }
            }
            evaluate()
        }
    }

    /**
     * Applies a `premium` status, for example the one the paywall received after a purchase or restore. A
     * status older than the current one is ignored, and so is every status while the store is not on the
     * signed-in account (it would be another account's).
     */
    suspend fun apply(status: PremiumStatus) {
        withContext(confined) { applyStatus(status) }
    }

    /**
     * Links the store to the signed-in account before a purchase or a restore, so that neither runs on the
     * account of an earlier sign-in (see [signOut]). Returns at once when the store is on the account;
     * otherwise links it (or waits for the link running) and throws the link's failure, for example
     * [PurchaseError.Network] offline. Throws [PurchaseError.Unavailable] when signed out.
     */
    suspend fun linkPurchases() {
        withContext(confined) {
            val userId = current.userId ?: throw PurchaseException(PurchaseError.Unavailable)
            if (storeUserId == userId) return@withContext
            needsLogIn = true
            val failure = linkAccountIfNeeded()
            if (failure != null) throw PurchaseException(failure)
            if (current.userId != userId || storeUserId != userId) throw PurchaseException(PurchaseError.Unavailable)
        }
    }

    /** The estimated server time now ([ServerClock]). */
    fun serverNow(): Instant = serverClock.now(clock.reading())

    // Private

    private val current: AccessStatus get() = mutableStatus.value

    /**
     * A status from the updates: the store's account's. It counts only while the store is on the signed-in
     * account and no link is running (during a sign-in it is the previous account's). Internal for the
     * tests.
     */
    internal suspend fun receive(status: PremiumStatus) {
        withContext(confined) {
            if (linking != null) return@withContext
            applyStatus(status)
        }
    }

    private fun applyStatus(status: PremiumStatus) {
        val userId = current.userId ?: return
        if (storeUserId != userId) return
        val checkedAt = status.checkedAt
        val currentCheckedAt = current.premium?.checkedAt
        if (checkedAt != null && currentCheckedAt != null && checkedAt < currentCheckedAt) return
        mutableStatus.value = current.copy(premium = status)
        evaluate()
    }

    /**
     * Links purchases to the signed-in account unless they are: runs `logIn`, or waits for the one running.
     * Returns its failure (offline, purchases unavailable), null otherwise.
     */
    private suspend fun linkAccountIfNeeded(): PurchaseError? {
        val userId = current.userId
        if (!needsLogIn || userId == null) return null
        val running = linking
        val done = if (running != null && running.userId == userId) {
            running.done
        } else {
            val started = scope.async {
                try {
                    val status = purchases.logIn(userId)
                    didLink(userId, status)
                    null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: PurchaseException) {
                    // Offline or purchases unavailable: keep the cached status; `refresh()` tries again.
                    failure.error
                } catch (unexpected: Exception) {
                    PurchaseError.Unknown
                }
            }
            linking = Linking(userId, started)
            started
        }
        val failure = done.await()
        // Whoever resumes first ends it, so that statuses count again as soon as the link finished.
        if (linking?.done === done) {
            linking = null
        }
        return failure
    }

    /**
     * A `logIn` for [linkedUserId] succeeded: the store is on that account now, even if it signed out
     * meanwhile. Another account signed in since then has to be linked again.
     */
    private fun didLink(linkedUserId: String, status: PremiumStatus) {
        storeUserId = linkedUserId
        if (current.userId != linkedUserId) {
            needsLogIn = current.userId != null
            return
        }
        needsLogIn = false
        applyStatus(status)
    }

    private fun evaluate() {
        val reading = clock.reading()
        val serverNow = serverClock.now(reading)
        serverClock = serverClock.advanced(reading)
        val signedIn = current.userId != null
        val evaluation = policy.evaluate(
            freeWindow = if (signedIn) current.freeWindow else null,
            premium = if (signedIn) current.premium else null,
            serverNow = serverNow,
        )
        mutableStatus.value = current.copy(state = evaluation.state, freeTimeRemaining = evaluation.freeTimeRemaining)
        scheduleNextEvaluation(evaluation, serverNow)
        persist()
    }

    /**
     * Wakes up when the state changes by itself (window end, subscription lapse) or when the banner's
     * displayed time left changes, whichever comes first.
     */
    private fun scheduleNextEvaluation(evaluation: AccessEvaluation, serverNow: Instant) {
        timer?.cancel()
        timer = null
        if (updates == null) return
        val delays = buildList {
            evaluation.nextChange?.let { add(it.durationSince(serverNow)) }
            evaluation.freeTimeRemaining?.let { remaining -> FreeTimeLeft.timeUntilChange(remaining)?.let(::add) }
        }
        val delay = delays.minOrNull() ?: return
        val duration = maxOf(delay, MINIMUM_DELAY)
        timer = scope.launch {
            clock.sleep(duration)
            evaluate()
        }
    }

    private fun persist() {
        val status = current
        val userId = status.userId ?: return
        val snapshot = AccessSnapshot(userId, status.freeWindow, status.premium, serverClock)
        if (snapshot == savedSnapshot) return
        try {
            cache.save(snapshot)
            savedSnapshot = snapshot
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // Best effort: the next change saves again.
        }
    }

    private companion object {
        val MINIMUM_DELAY: Duration = 1.milliseconds
    }
}
