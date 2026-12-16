package app.telemote.entitlements

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * The store SDK with RevenueCat's identity rules, as far as [StorePurchaseProvider] can trigger them (port of the
 * iOS `FakeStoreSDK`): [configure] puts it on a backend user id, [logIn] switches it to the given id, and [close]
 * stops it and forgets its account as `RevenueCatStore` does: the calls still running fail with
 * [PurchaseError.Unavailable] and no status reaches its flows any more. Android has no `logOut`, so nothing here
 * makes an anonymous customer. Every call is recorded; one made while the SDK is not configured (before
 * [configure], or after [close]) is counted too, and gets what `RevenueCatStore` gives then: a store call fails
 * with [PurchaseError.Unavailable], and [premiumStatusUpdates] ends at once.
 */
class FakeStoreSDK : StoreSDK {
    /** A [logIn] waiting for [releaseLogIns]. */
    private class HeldLogIn(val appUserId: String, val answer: CompletableDeferred<PremiumStatus>)

    /** A [premiumStatusUpdates] flow being collected, with the configuration it started under. */
    private class Subscriber(val configuration: Int, val channel: SendChannel<PremiumStatus>)

    private val lock = Any()
    private val recorded = mutableListOf<String>()
    private var isConfigured = false

    /** Configurations so far: like a new RevenueCat instance, a new one never feeds the flows of an earlier one. */
    private var configuration = 0
    private var sdkUserId: String? = null
    private val statuses = mutableMapOf<String, PremiumStatus>()
    private var logInFailure: PurchaseError? = null
    private var holdsLogIns = false
    private val heldLogIns = mutableListOf<HeldLogIn>()
    private val subscribers = mutableMapOf<Int, Subscriber>()
    private var nextSubscriberId = 0
    private var unconfiguredCalls = 0

    /**
     * Every call, in order: `configure(id)`, `close`, `logIn(id)`, `currentOffer`, `purchase(productId)`,
     * `restore`, `premiumStatus`, `premiumStatusUpdates`.
     */
    val calls: List<String> get() = synchronized(lock) { recorded.toList() }

    /** The app user id the SDK is on: a backend user id; null before [configure] and after [close]. */
    val currentUserId: String? get() = synchronized(lock) { sdkUserId }

    /** Calls made while the SDK was not configured (before [configure], or after [close]). */
    val callsBeforeConfigure: Int get() = synchronized(lock) { unconfiguredCalls }

    /** The [premiumStatusUpdates] flows still collected. */
    val subscriberCount: Int get() = synchronized(lock) { subscribers.size }

    /** True while a held [logIn] waits for [releaseLogIns]. */
    val isHoldingLogIn: Boolean get() = synchronized(lock) { heldLogIns.isNotEmpty() }

    /** The `premium` status of [userId]'s customer. */
    fun setStatus(status: PremiumStatus, userId: String) {
        synchronized(lock) { statuses[userId] = status }
    }

    /** Makes every later [logIn] fail with [error] (offline), or succeed again with null. */
    fun failLogIns(error: PurchaseError?) {
        synchronized(lock) { logInFailure = error }
    }

    /** Makes every later [logIn] wait until [releaseLogIns]. */
    fun holdLogIns() {
        synchronized(lock) { holdsLogIns = true }
    }

    /**
     * The SDK answers the held [logIn] calls now (the switch happens here); their callers resume when the test's
     * scheduler runs them.
     */
    fun releaseLogIns() {
        val answered = synchronized(lock) {
            holdsLogIns = false
            val held = heldLogIns.toList()
            heldLogIns.clear()
            held.map { it.answer to answerLogIn(it.appUserId) }
        }
        for ((call, answer) in answered) {
            try {
                call.complete(answer.get())
            } catch (failure: PurchaseException) {
                call.completeExceptionally(failure)
            }
        }
    }

    /**
     * Sends the current customer's status to every flow, as RevenueCat does after a refresh on its own (the app
     * returning to the foreground, for example). A closed SDK sends nothing.
     */
    fun refreshCurrentCustomer() {
        synchronized(lock) { sendCurrentStatus() }
    }

    // StoreSDK

    override fun configure(appUserId: String) {
        synchronized(lock) {
            recorded += "configure($appUserId)"
            // Like `RevenueCatStore`: a configured SDK stays as it is until `close`.
            if (isConfigured) return
            isConfigured = true
            configuration += 1
            sdkUserId = appUserId
        }
    }

    override fun close() {
        val running = record("close") {
            isConfigured = false
            sdkUserId = null
            heldLogIns.toList().also { heldLogIns.clear() }
        }
        for (held in running) {
            held.answer.completeExceptionally(PurchaseException(PurchaseError.Unavailable))
        }
    }

    override suspend fun logIn(appUserId: String): PremiumStatus {
        val held = CompletableDeferred<PremiumStatus>()
        val answer = record("logIn($appUserId)") {
            when {
                !isConfigured -> Answer.Fails(PurchaseError.Unavailable)
                holdsLogIns -> {
                    heldLogIns += HeldLogIn(appUserId, held)
                    null
                }
                else -> answerLogIn(appUserId)
            }
        }
        return answer?.get() ?: held.await()
    }

    override suspend fun currentOffer(): SubscriptionOffer =
        recordAccountCall("currentOffer") { Fixtures.annualOffer }

    override suspend fun purchase(offer: SubscriptionOffer): PurchaseOutcome =
        recordAccountCall("purchase(${offer.productId})") { PurchaseOutcome.Purchased(Fixtures.activePremium) }

    override suspend fun restore(): PremiumStatus = recordAccountCall("restore") { currentStatus }

    override suspend fun premiumStatus(): PremiumStatus = recordAccountCall("premiumStatus") { currentStatus }

    override fun premiumStatusUpdates(): Flow<PremiumStatus> {
        record("premiumStatusUpdates") {}
        return callbackFlow {
            val id = synchronized(lock) {
                if (isConfigured) {
                    nextSubscriberId += 1
                    subscribers[nextSubscriberId] = Subscriber(configuration, channel)
                    // RevenueCat's updates start with the latest known status of the current customer.
                    trySend(currentStatus)
                    nextSubscriberId
                } else {
                    null
                }
            }
            if (id == null) {
                // Like `RevenueCatStore`'s: there is nothing to follow while the SDK is not configured.
                channel.close()
                awaitClose()
            } else {
                awaitClose { synchronized(lock) { subscribers.remove(id) } }
            }
        }
    }

    // Private

    /** The current customer's status: inactive unless a test set one. Read under [lock]. */
    private val currentStatus: PremiumStatus
        get() = sdkUserId?.let { statuses[it] } ?: PremiumStatus.inactive(checkedAt = TestTime.signIn)

    /** The SDK's answer to a [logIn] of [appUserId]: the failure a test set, or the switch. Runs under [lock]. */
    private fun answerLogIn(appUserId: String): Answer<PremiumStatus> {
        val failure = logInFailure
        if (failure != null) return Answer.Fails(failure)
        sdkUserId = appUserId
        sendCurrentStatus()
        return Answer.Ok(currentStatus)
    }

    /** RevenueCat sends the customer's status after every change, a switch of account too. Runs under [lock]. */
    private fun sendCurrentStatus() {
        if (!isConfigured) return
        val status = currentStatus
        for (subscriber in subscribers.values.toList()) {
            if (subscriber.configuration == configuration) subscriber.channel.trySend(status)
        }
    }

    /** Records [call], counts it when the SDK is not configured, and runs [body] under the same lock. */
    private fun <T> record(call: String, body: () -> T): T = synchronized(lock) {
        recorded += call
        if (!isConfigured) unconfiguredCalls += 1
        body()
    }

    /** [record] for a call that needs a configured SDK: without one it fails, as `RevenueCatStore`'s calls do. */
    private fun <T> recordAccountCall(call: String, answer: () -> T): T = record(call) {
        if (!isConfigured) throw PurchaseException(PurchaseError.Unavailable)
        answer()
    }
}

/**
 * Counts the offers read while no account is signed in: [StorePurchaseProvider]'s `signedOutOffer` (the iOS
 * `AppStoreSpy` counted the offers read from the App Store directly).
 */
class SignedOutOfferSpy {
    private val count = AtomicInteger()

    /** The offers read so far. */
    val reads: Int get() = count.get()

    /** Pass it as `signedOutOffer = { spy.offer() }`. */
    fun offer(): SubscriptionOffer {
        count.incrementAndGet()
        return Fixtures.annualOffer
    }
}
