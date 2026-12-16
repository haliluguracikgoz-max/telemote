package app.telemote.entitlements

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest

/**
 * [PurchaseProviding] over the store SDK (RevenueCat in the app). It keeps the SDK to backend user ids
 * (decision 4, ADR 0005 §7), and away from the time when nobody is signed in:
 *
 * - The SDK is configured only with a backend user id: at launch when an account is signed in, otherwise
 *   at the first [logIn]. A new installation never makes up an anonymous id, which a later [logIn] would
 *   keep as the customer's original app user id.
 * - While no account is signed in (since launch, or after [pause]), nothing reaches the SDK: its status
 *   updates are not followed, and the calls that need an account fail with [PurchaseError.Unavailable].
 *   The same holds while the switch to the next account has not succeeded: the SDK is still on the
 *   previous one. (The first sign-in after a configuration configures the SDK with the account's id, so
 *   from then on the SDK is on it, even when that [logIn] fails.)
 * - [unlink] (account deletion, an ended session) closes the SDK: it never fetches the old account again,
 *   even when the account's [logIn] was still running. The next sign-in configures it again with its own
 *   id. RevenueCat's `logOut()` is never called: it would make up an anonymous customer.
 *
 * The app makes one per process.
 */
class StorePurchaseProvider(
    private val sdk: StoreSDK,
    signedInUserId: String?,
    /**
     * The offer while nobody is signed in (the sign-in screen's notice). Without a configured SDK there is
     * no price to show on Android, so it fails with [PurchaseError.Unavailable] unless the app passes a
     * source of its own.
     */
    private val signedOutOffer: suspend () -> SubscriptionOffer = {
        throw PurchaseException(PurchaseError.Unavailable)
    },
) : PurchaseProviding {
    private val link = StoreLink(sdk)

    init {
        if (signedInUserId != null) {
            link.configureIfNeeded(signedInUserId)
        }
    }

    override suspend fun logIn(appUserId: String): PremiumStatus {
        // Signed out since the last configuration: the SDK is configured here, with the account's id, so the
        // customer's original app user id is the backend id. Later sign-ins switch to theirs, which merges
        // nothing.
        val attempt = link.startLogIn(appUserId)
        val status = sdk.logIn(appUserId)
        return when (link.finishLogIn(attempt)) {
            LogInEnd.Linked -> status
            // The account was deleted, or its session ended, while the call ran: the SDK was closed then.
            LogInEnd.Unlinked -> throw PurchaseException(PurchaseError.Unavailable)
        }
    }

    override suspend fun unlink() {
        link.unlink()
    }

    override suspend fun pause() {
        link.pause()
    }

    override suspend fun currentOffer(): SubscriptionOffer {
        // Nobody signed in (the sign-in screen's notice): the SDK is not to be configured for it.
        if (!link.isActive) return signedOutOffer()
        return sdk.currentOffer()
    }

    override suspend fun purchase(offer: SubscriptionOffer): PurchaseOutcome {
        requireAccount()
        return sdk.purchase(offer)
    }

    override suspend fun restore(): PremiumStatus {
        requireAccount()
        return sdk.restore()
    }

    override suspend fun premiumStatus(): PremiumStatus {
        requireAccount()
        return sdk.premiumStatus()
    }

    /**
     * The SDK's updates are followed only while an account is signed in: a sign-out ends them, and the next
     * successful [logIn] starts new ones, which begin with that account's status.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun premiumStatusUpdates(): Flow<PremiumStatus> =
        link.state.flatMapLatest { state ->
            if (state is LinkState.Active) {
                // Not even one status after a sign-out, before the switch cancels this flow.
                sdk.premiumStatusUpdates().filter { link.state.value == state }
            } else {
                emptyFlow()
            }
        }

    /** The calls that need an account fail while none is linked, rather than reach the SDK. */
    private fun requireAccount() {
        if (!link.isActive) throw PurchaseException(PurchaseError.Unavailable)
    }
}

/** Where the SDK stands in this process. */
internal sealed interface LinkState {
    /** Not configured: nobody signed in since launch, or the last account was unlinked (SDK closed). */
    data object Unconfigured : LinkState

    /** Configured and on [userId], the signed-in account. */
    data class Active(val userId: String) : LinkState

    /**
     * Configured, with no signed-in account linked: after [StorePurchaseProvider.pause] (or a failed
     * `logIn`) the SDK is still on an account that signed out.
     */
    data object Idle : LinkState
}

/** A `logIn` that started, with what had happened before it. */
private data class LogInAttempt(val userId: String, val number: Int, val signOuts: Int, val unlinks: Int)

/** What a successful `logIn` leaves to do. */
private enum class LogInEnd {
    /** Nothing: its account is the active one, or a sign-out that keeps the link came meanwhile. */
    Linked,

    /** The account was unlinked while the call ran: the SDK was closed, the call's result does not count. */
    Unlinked,
}

/** The SDK's state, changed only under [lock] together with the SDK calls that change it. */
private class StoreLink(private val sdk: StoreSDK) {
    private val lock = Any()
    private val mutableState = MutableStateFlow<LinkState>(LinkState.Unconfigured)

    /** `logIn` calls started so far: only the latest one may decide the active account. */
    private var logIns = 0

    /** Sign-outs so far ([pause], [unlink]): a `logIn` that finishes after one does not bring its account back. */
    private var signOuts = 0

    /** Unlinks so far. */
    private var unlinks = 0

    val state: StateFlow<LinkState> = mutableState.asStateFlow()

    /** True while a signed-in account's calls may reach the SDK. */
    val isActive: Boolean get() = mutableState.value is LinkState.Active

    /** Configures the SDK with [appUserId] unless it is configured; that account is the active one then. */
    fun configureIfNeeded(appUserId: String) {
        synchronized(lock) {
            if (mutableState.value != LinkState.Unconfigured) return
            sdk.configure(appUserId)
            mutableState.value = LinkState.Active(appUserId)
        }
    }

    fun startLogIn(appUserId: String): LogInAttempt = synchronized(lock) {
        configureIfNeeded(appUserId)
        logIns += 1
        LogInAttempt(appUserId, logIns, signOuts, unlinks)
    }

    /**
     * After a successful `logIn`: the SDK is on the attempt's account, which becomes the active one unless
     * it signed out meanwhile. A newer `logIn` decides instead of an older one.
     */
    fun finishLogIn(attempt: LogInAttempt): LogInEnd = synchronized(lock) {
        when {
            attempt.number != logIns -> LogInEnd.Linked
            attempt.unlinks != unlinks -> LogInEnd.Unlinked
            attempt.signOuts == signOuts -> {
                mutableState.value = LinkState.Active(attempt.userId)
                LogInEnd.Linked
            }
            else -> LogInEnd.Linked
        }
    }

    fun pause() {
        synchronized(lock) {
            signOuts += 1
            if (isActive) {
                mutableState.value = LinkState.Idle
            }
        }
    }

    /**
     * Closes the SDK when it is configured, on whichever account: the next sign-in configures it again. A
     * `logIn` still running for the account fails (the SDK fails the calls it closes) or ends unlinked.
     */
    fun unlink() {
        synchronized(lock) {
            signOuts += 1
            unlinks += 1
            if (mutableState.value == LinkState.Unconfigured) return
            sdk.close()
            mutableState.value = LinkState.Unconfigured
        }
    }
}
