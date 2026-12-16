package app.telemote.entitlements

import java.io.IOException
import java.math.BigDecimal
import java.time.Instant
import kotlin.coroutines.resume
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

/** Fixed instants for readable tests. */
object TestTime {
    /** 2026-12-13 10:00:00 UTC. */
    val signIn: Instant = Instant.ofEpochSecond(1_797_156_000)

    fun after(duration: Duration): Instant = signIn + duration
}

/** Values the tests share. */
object Fixtures {
    /** The 24-hour window of an account that signed in for the first time at [TestTime.signIn]. */
    val standardWindow = FreeWindow(startsAt = TestTime.signIn, endsAt = TestTime.after(1.days))

    /** The window of an account whose free day was used up before [TestTime.signIn] (ADR 0003). */
    val endedWindow = FreeWindow(startsAt = TestTime.after(-(2.days)), endsAt = TestTime.after(-(1.days)))

    val annualOffer = SubscriptionOffer(
        id = "\$rc_annual",
        productId = "app.telemote.premium.annual:annual",
        title = "Telemote Premium",
        localizedPrice = "$3.99",
        price = BigDecimal("3.99"),
        currencyCode = "USD",
        period = SubscriptionPeriod.ONE_YEAR,
    )

    /** An active annual subscription that renews a year after [TestTime.signIn]. */
    val activePremium = PremiumStatus(
        isActive = true,
        expiresAt = TestTime.after(365.days),
        willRenew = true,
        checkedAt = TestTime.signIn,
    )
}

/** An answer a fake gives: a value, or a failure with [PurchaseError]. */
sealed interface Answer<out T> {
    data class Ok<T>(val value: T) : Answer<T>

    data class Fails(val error: PurchaseError) : Answer<Nothing>

    fun get(): T = when (this) {
        is Ok -> value
        is Fails -> throw PurchaseException(error)
    }
}

/**
 * A clock that moves only when a test says so. [advance] moves the wall clock and the uptime together,
 * [setWallTime] is the user changing the clock, [reboot] restarts the uptime. A sleeper wakes when the uptime
 * reaches its deadline; the woken coroutine runs at the test's next `runCurrent()`.
 */
class ManualAccessClock(wallTime: Instant = TestTime.signIn, uptime: Duration = 1_000.seconds) : AccessClock {
    private class Sleeper(val deadline: Duration, val continuation: CancellableContinuation<Unit>)

    private val lock = Any()
    private var wallTime = wallTime
    private var uptime = uptime
    private val sleepers = mutableMapOf<Int, Sleeper>()
    private var nextId = 0

    override fun reading(): ClockReading = synchronized(lock) { ClockReading(wallTime, uptime) }

    val sleeperCount: Int get() = synchronized(lock) { sleepers.size }

    override suspend fun sleep(duration: Duration) {
        suspendCancellableCoroutine { continuation ->
            val resumesNow = synchronized(lock) {
                val deadline = uptime + duration
                if (deadline <= uptime) {
                    true
                } else {
                    nextId += 1
                    val id = nextId
                    sleepers[id] = Sleeper(deadline, continuation)
                    continuation.invokeOnCancellation { synchronized(lock) { sleepers.remove(id) } }
                    false
                }
            }
            if (resumesNow) continuation.resume(Unit)
        }
    }

    /** Real time passes: wall clock and uptime move together; due sleepers wake. */
    fun advance(by: Duration) {
        val due = synchronized(lock) {
            wallTime += by
            uptime += by
            val ids = sleepers.filterValues { it.deadline <= uptime }.keys.toList()
            ids.mapNotNull { sleepers.remove(it)?.continuation }
        }
        for (continuation in due) {
            continuation.resume(Unit)
        }
    }

    /** The user sets the device clock; uptime does not change. */
    fun setWallTime(instant: Instant) {
        synchronized(lock) { wallTime = instant }
    }

    /** The device restarts: uptime starts again from [uptime]. */
    fun reboot(wallTime: Instant, uptime: Duration = 30.seconds) {
        synchronized(lock) {
            this.wallTime = wallTime
            this.uptime = uptime
        }
    }
}

/** A purchase provider whose answers the test sets. It records calls and can emit status updates. */
class FakePurchaseProvider : PurchaseProviding {
    private val lock = Any()
    private val updates = MutableSharedFlow<PremiumStatus>(extraBufferCapacity = 64)
    private var heldPurchase: CompletableDeferred<Unit>? = null
    private val recorded = mutableListOf<String>()

    @Volatile var offer: Answer<SubscriptionOffer> = Answer.Ok(Fixtures.annualOffer)

    @Volatile var purchase: Answer<PurchaseOutcome> = Answer.Ok(PurchaseOutcome.Purchased(Fixtures.activePremium))

    @Volatile var restore: Answer<PremiumStatus> = Answer.Ok(Fixtures.activePremium)

    @Volatile var logIn: Answer<PremiumStatus> = Answer.Ok(PremiumStatus.inactive(checkedAt = TestTime.signIn))

    @Volatile var status: Answer<PremiumStatus> = Answer.Ok(PremiumStatus.inactive(checkedAt = TestTime.signIn))

    /** When true, [purchase] waits until [releasePurchase]. */
    @Volatile var holdsPurchases: Boolean = false

    /** The account of the last successful [logIn]; null after [unlink]. */
    @Volatile var loggedInUserId: String? = null
        private set

    /** Every call so far, for example `logIn(user-1)`, `unlink`, `pause`, `currentOffer`. */
    val calls: List<String> get() = synchronized(lock) { recorded.toList() }

    /** How many collectors follow [premiumStatusUpdates]. */
    val subscriberCount: Int get() = updates.subscriptionCount.value

    /** True while a held purchase waits for [releasePurchase]. */
    val isHoldingPurchase: Boolean get() = synchronized(lock) { heldPurchase != null }

    /** Sends [status] to every collector of [premiumStatusUpdates]. */
    fun emit(status: PremiumStatus) {
        check(updates.tryEmit(status))
    }

    /** Lets a held purchase finish. */
    fun releasePurchase() {
        val held = synchronized(lock) {
            holdsPurchases = false
            heldPurchase.also { heldPurchase = null }
        }
        held?.complete(Unit)
    }

    override suspend fun logIn(appUserId: String): PremiumStatus {
        val answer = synchronized(lock) {
            recorded += "logIn($appUserId)"
            logIn.also { if (it is Answer.Ok) loggedInUserId = appUserId }
        }
        return answer.get()
    }

    override suspend fun unlink() {
        synchronized(lock) {
            recorded += "unlink"
            loggedInUserId = null
        }
    }

    override suspend fun pause() {
        synchronized(lock) { recorded += "pause" }
    }

    override suspend fun currentOffer(): SubscriptionOffer = record("currentOffer") { offer }.get()

    override suspend fun purchase(offer: SubscriptionOffer): PurchaseOutcome {
        val answer = record("purchase(${offer.id})") { purchase }
        val hold = synchronized(lock) {
            if (holdsPurchases) CompletableDeferred<Unit>().also { heldPurchase = it } else null
        }
        hold?.await()
        return answer.get()
    }

    override suspend fun restore(): PremiumStatus = record("restore") { restore }.get()

    override suspend fun premiumStatus(): PremiumStatus = record("premiumStatus") { status }.get()

    override fun premiumStatusUpdates(): Flow<PremiumStatus> = updates

    private fun <T> record(call: String, answer: () -> Answer<T>): Answer<T> = synchronized(lock) {
        recorded += call
        answer()
    }
}

/** A cache that counts writes and can be made to fail. */
class SpyAccessCache(snapshot: AccessSnapshot? = null, private val failsToLoad: Boolean = false) : AccessCacheStoring {
    private val lock = Any()
    private var stored = snapshot
    private val saved = mutableListOf<AccessSnapshot>()

    val snapshot: AccessSnapshot? get() = synchronized(lock) { stored }

    val saves: Int get() = synchronized(lock) { saved.size }

    /**
     * Every snapshot saved, in order. The service saves after each evaluation that changed its values, so
     * this holds every free window and `premium` status access was ever decided on.
     */
    val history: List<AccessSnapshot> get() = synchronized(lock) { saved.toList() }

    override fun load(): AccessSnapshot? {
        if (failsToLoad) throw IOException("corrupt")
        return synchronized(lock) { stored }
    }

    override fun save(snapshot: AccessSnapshot) {
        synchronized(lock) {
            stored = snapshot
            saved += snapshot
        }
    }

    override fun clear() {
        synchronized(lock) { stored = null }
    }
}

/**
 * An access service whose work runs on the test's scheduler: call `runCurrent()` (or
 * `advanceUntilIdle()`) to let it run. Its coroutines end with the test.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun TestScope.makeAccessService(
    purchases: PurchaseProviding,
    cache: AccessCacheStoring,
    clock: AccessClock,
    signedInUserId: String?,
    policy: AccessPolicy = AccessPolicy(),
): AccessService = AccessService(
    purchases = purchases,
    cache = cache,
    clock = clock,
    signedInUserId = signedInUserId,
    scope = backgroundScope,
    dispatcher = StandardTestDispatcher(testScheduler),
    policy = policy,
)
