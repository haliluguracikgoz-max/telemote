package app.telemote.entitlements

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The paywall's state machine: load the annual offer, buy it, restore earlier purchases.
 *
 * `Loading` -> `Offer` -> `Purchasing` or `Restoring` -> `Succeeded`, `Pending` or `Failed`. A cancelled
 * purchase returns to `Offer` without an error. After a failure the offer (if it loaded) stays on screen
 * and both actions work again. Statuses from purchases and restores go to [onEntitlementChange] (the app
 * passes `AccessService.apply`), so access follows at once. Before either action, [linkPurchases] links
 * the store to the signed-in account (the app passes `AccessService.linkPurchases`): neither ever runs on
 * the account of an earlier sign-in.
 *
 * Call it from one thread (the paywall's view model calls it on the main thread).
 */
class PaywallModel(
    private val purchases: PurchaseProviding,
    private val onEntitlementChange: suspend (PremiumStatus) -> Unit,
    private val linkPurchases: suspend () -> Unit,
) {
    sealed interface Phase {
        /** Loading the offer from Google Play. */
        data object Loading : Phase

        /** The offer is on screen, ready to buy. */
        data object Offer : Phase

        /** Google Play's purchase sheet is up. */
        data object Purchasing : Phase

        /** Restoring earlier purchases of the device's Google account. */
        data object Restoring : Phase

        /** Access is active: purchased or restored. */
        data class Succeeded(val success: Success) : Phase

        /** The payment is not complete yet (a parent's approval, a cash payment). */
        data object Pending : Phase

        /** The last step failed; the offer stays on screen when it loaded. */
        data class Failed(val failure: Failure) : Phase
    }

    enum class Success { Purchased, Restored }

    sealed interface Failure {
        /** The offer could not be loaded; [load] tries again. */
        data class OfferUnavailable(val error: PurchaseError) : Failure

        data class Purchase(val error: PurchaseError) : Failure

        data class Restore(val error: PurchaseError) : Failure

        /** The Google account has no active subscription to restore. */
        data object NothingToRestore : Failure
    }

    /** What the paywall shows. */
    data class State(
        val phase: Phase = Phase.Loading,
        /** The loaded offer, kept across phases so the price stays visible. */
        val offer: SubscriptionOffer? = null,
    ) {
        /** True while a purchase or restore runs. */
        val isTransacting: Boolean get() = phase == Phase.Purchasing || phase == Phase.Restoring

        /** True once access is active; the paywall shows the confirmation and no more actions. */
        val isSucceeded: Boolean get() = phase is Phase.Succeeded

        /** Subscribe can be tapped: an offer is loaded and nothing else runs. */
        val canSubscribe: Boolean get() = offer != null && !isTransacting && !isSucceeded

        /** Restore can be tapped; it does not need the offer. */
        val canRestore: Boolean get() = !isTransacting && !isSucceeded
    }

    private val mutableState = MutableStateFlow(State())
    private var isFetchingOffer = false

    val state: StateFlow<State> = mutableState.asStateFlow()

    private var phase: Phase
        get() = mutableState.value.phase
        set(value) {
            mutableState.value = mutableState.value.copy(phase = value)
        }

    /** Loads the offer (again after a failure). Does nothing while a load, purchase or restore runs. */
    suspend fun load() {
        val current = mutableState.value
        if (isFetchingOffer || current.isTransacting || current.isSucceeded) return
        isFetchingOffer = true
        try {
            if (current.offer == null) {
                phase = Phase.Loading
            }
            val loaded = try {
                purchases.currentOffer()
            } catch (failure: PurchaseException) {
                loadFailed(failure.error)
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unexpected: Exception) {
                loadFailed(PurchaseError.Unknown)
                return
            }
            mutableState.value = mutableState.value.copy(offer = loaded)
            if (showsLoadingOrLoadFailure) {
                phase = Phase.Offer
            }
        } finally {
            isFetchingOffer = false
        }
    }

    private fun loadFailed(error: PurchaseError) {
        if (mutableState.value.offer == null && showsLoadingOrLoadFailure) {
            phase = Phase.Failed(Failure.OfferUnavailable(error))
        }
    }

    /** Buys the loaded offer. */
    suspend fun subscribe() {
        val current = mutableState.value
        val offer = current.offer ?: return
        if (!current.canSubscribe) return
        phase = Phase.Purchasing
        phase = try {
            linkPurchases()
            when (val outcome = purchases.purchase(offer)) {
                is PurchaseOutcome.Purchased -> {
                    onEntitlementChange(outcome.status)
                    if (outcome.status.isActive) {
                        Phase.Succeeded(Success.Purchased)
                    } else {
                        Phase.Failed(Failure.Purchase(PurchaseError.ActivationFailed))
                    }
                }
                PurchaseOutcome.Cancelled -> Phase.Offer
                PurchaseOutcome.Pending -> Phase.Pending
            }
        } catch (failure: PurchaseException) {
            Phase.Failed(Failure.Purchase(failure.error))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (unexpected: Exception) {
            Phase.Failed(Failure.Purchase(PurchaseError.Unknown))
        }
    }

    /** Restores earlier purchases. */
    suspend fun restore() {
        if (!mutableState.value.canRestore) return
        phase = Phase.Restoring
        phase = try {
            linkPurchases()
            val status = purchases.restore()
            onEntitlementChange(status)
            if (status.isActive) Phase.Succeeded(Success.Restored) else Phase.Failed(Failure.NothingToRestore)
        } catch (failure: PurchaseException) {
            Phase.Failed(Failure.Restore(failure.error))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (unexpected: Exception) {
            Phase.Failed(Failure.Restore(PurchaseError.Unknown))
        }
    }

    /** The phase still belongs to the offer load (nothing else started meanwhile). */
    private val showsLoadingOrLoadFailure: Boolean
        get() = when (val current = phase) {
            Phase.Loading -> true
            is Phase.Failed -> current.failure is Failure.OfferUnavailable
            else -> false
        }
}
