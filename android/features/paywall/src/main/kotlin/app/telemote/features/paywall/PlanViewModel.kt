package app.telemote.features.paywall

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.telemote.entitlements.AccessState
import app.telemote.entitlements.AccessStatus
import app.telemote.entitlements.FreeTimeLeft
import app.telemote.entitlements.LockReason
import app.telemote.entitlements.PremiumStatus
import app.telemote.entitlements.PurchaseError
import app.telemote.entitlements.PurchaseException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The store actions of the plan section. The app implements them with the paywall and the purchase service;
 * failures are [PurchaseException]s.
 *
 * @property openPaywall shows the paywall (closable while the free window runs).
 * @property restorePurchases restores earlier purchases of the device's Google Account and returns the
 *   resulting `premium` status. The app also passes it to `AccessService.apply`.
 * @property manageSubscription opens Google Play's subscription page ([ManageSubscriptionPage.open]).
 */
class SubscriptionActions(
    val openPaywall: () -> Unit,
    val restorePurchases: suspend () -> PremiumStatus,
    val manageSubscription: suspend () -> Unit,
)

/** The account's plan as the settings screen shows it. */
sealed interface PlanStatus {
    /** Nothing is known yet: no cached state and no response since sign-in. */
    data object Checking : PlanStatus

    /**
     * Inside the free window, with the time left as the free-window banner words it (null in the window's
     * last moment).
     */
    data class FreeWindow(val timeLeft: FreeTimeLeft?) : PlanStatus

    /** The annual subscription is active. */
    data class Subscribed(val details: SubscriptionDetails) : PlanStatus

    /** No access. */
    data class Locked(val reason: LockReason) : PlanStatus

    companion object {
        /** The plan for the access service's decision. */
        fun of(state: AccessState, premium: PremiumStatus?, freeTimeRemaining: Duration?): PlanStatus =
            when (state) {
                AccessState.Unknown -> Checking
                is AccessState.InFreeWindow -> FreeWindow(freeTimeRemaining?.let(FreeTimeLeft::of))
                AccessState.Subscribed -> Subscribed(SubscriptionDetails.of(premium))
                is AccessState.Locked -> Locked(state.reason)
            }

        /** The plan for the access service's status. */
        fun of(status: AccessStatus): PlanStatus = of(status.state, status.premium, status.freeTimeRemaining)
    }
}

/**
 * An active subscription's current period, as the settings screen shows it.
 *
 * @property periodEndsAt the end of the current period: the renewal date when [willRenew]; null when unknown.
 * @property willRenew the subscription renews at [periodEndsAt]; false when it ends then.
 * @property hasBillingIssue Google Play could not charge the payment method (grace period or account hold).
 */
data class SubscriptionDetails(
    val periodEndsAt: Instant? = null,
    val willRenew: Boolean = false,
    val hasBillingIssue: Boolean = false,
) {
    companion object {
        /** The details of [premium]; all unknown without it. */
        fun of(premium: PremiumStatus?): SubscriptionDetails = SubscriptionDetails(
            periodEndsAt = premium?.expiresAt,
            willRenew = premium?.willRenew ?: false,
            hasBillingIssue = premium?.hasBillingIssue ?: false,
        )
    }
}

/** The outcome of the last store action in the plan section. */
sealed interface PlanMessage {
    /** Restore found an active subscription. */
    data object Restored : PlanMessage

    /** The Google Account has no active subscription to restore. */
    data object NothingToRestore : PlanMessage

    /** Restoring purchases or opening subscription management failed. */
    data class Failed(val error: PurchaseError) : PlanMessage

    companion object {
        /** The message for an error a store action threw; null when the action was cancelled. */
        fun failure(error: Throwable): PlanMessage? = when (error) {
            is CancellationException -> null
            is PurchaseException -> Failed(error.error)
            else -> Failed(PurchaseError.Unknown)
        }
    }
}

/**
 * What the plan section shows.
 *
 * @property plan the plan; null when the app passed no access service (the section is hidden).
 * @property hasStoreActions the app passed the store actions; without them only the status shows.
 * @property isRestoring Restore Purchases is running.
 * @property message the outcome of the last store action, shown until dismissed or the next action starts.
 */
data class PlanSectionState(
    val plan: PlanStatus? = null,
    val hasStoreActions: Boolean = false,
    val isRestoring: Boolean = false,
    val message: PlanMessage? = null,
) {
    /** Subscribe shows during the free window and once access is locked. */
    val canSubscribe: Boolean
        get() = hasStoreActions && (plan is PlanStatus.FreeWindow || plan is PlanStatus.Locked)

    /** Manage Subscription shows while the subscription is active. */
    val canManageSubscription: Boolean get() = hasStoreActions && plan is PlanStatus.Subscribed

    /** Restore Purchases shows whenever the subscription is not active. */
    val showsRestore: Boolean get() = hasStoreActions && plan != null && plan !is PlanStatus.Subscribed

    /** Restore Purchases can be tapped now. */
    val canRestore: Boolean get() = showsRestore && !isRestoring
}

/**
 * The plan section of Settings (ADR 0002): the free window's time left, the annual subscription's renewal date
 * or why access is locked; Subscribe, Manage Subscription and Restore Purchases, each only where it applies;
 * and the outcome of the last store action. A port of the iOS settings model's plan part.
 *
 * @param access the access service's status (`AccessService.status`); null hides the section.
 * @param actions the store actions; null hides them.
 */
class PlanViewModel(
    private val access: StateFlow<AccessStatus>?,
    private val actions: SubscriptionActions?,
) : ViewModel() {
    private val restoring = MutableStateFlow(false)
    private val message = MutableStateFlow<PlanMessage?>(null)

    /** What the section shows. */
    val state: StateFlow<PlanSectionState> =
        combine(access ?: flowOf(null), restoring, message) { status, isRestoring, message ->
            PlanSectionState(status?.let(PlanStatus::of), actions != null, isRestoring, message)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, current())

    /** Opens the paywall. */
    fun subscribe() {
        val actions = actions ?: return
        if (!current().canSubscribe) return
        message.value = null
        actions.openPaywall()
    }

    /** Restores earlier purchases; the outcome shows in the message. */
    fun restorePurchases() {
        val actions = actions ?: return
        if (!current().canRestore) return
        message.value = null
        restoring.value = true
        viewModelScope.launch {
            try {
                val status = actions.restorePurchases()
                message.value = if (status.isActive) PlanMessage.Restored else PlanMessage.NothingToRestore
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                message.value = PlanMessage.failure(error)
            } finally {
                restoring.value = false
            }
        }
    }

    /** Opens Google Play's subscription page; a failure shows in the message. */
    fun manageSubscription() {
        val actions = actions ?: return
        if (!current().canManageSubscription) return
        message.value = null
        viewModelScope.launch {
            try {
                actions.manageSubscription()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                message.value = PlanMessage.failure(error)
            }
        }
    }

    /** Hides the message. */
    fun dismissMessage() {
        message.value = null
    }

    /** The state right now, also before the combined flow has caught up. */
    private fun current(): PlanSectionState = PlanSectionState(
        plan = access?.value?.let(PlanStatus::of),
        hasStoreActions = actions != null,
        isRestoring = restoring.value,
        message = message.value,
    )

    companion object {
        /** Makes the plan section's view model with the access service's status and the app's store actions. */
        fun factory(access: StateFlow<AccessStatus>?, actions: SubscriptionActions?): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { PlanViewModel(access, actions) }
            }
    }
}
