package app.telemote.features.paywall

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.telemote.entitlements.PaywallModel
import app.telemote.entitlements.PremiumStatus
import app.telemote.entitlements.PurchaseProviding
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The paywall's view model: [PaywallModel] (load the annual offer, buy it, restore earlier purchases) run in
 * the view model's scope, so a purchase in progress survives a rotation.
 *
 * @param onEntitlementChange receives the status of every purchase and restore (the app passes
 *   `AccessService.apply`), so access follows at once.
 * @param linkPurchases links the store to the signed-in account before either action (the app passes
 *   `AccessService.linkPurchases`).
 */
class PaywallViewModel(
    purchases: PurchaseProviding,
    onEntitlementChange: suspend (PremiumStatus) -> Unit,
    linkPurchases: suspend () -> Unit,
) : ViewModel() {
    private val model = PaywallModel(purchases, onEntitlementChange, linkPurchases)

    /** The phase and the loaded offer. */
    val state: StateFlow<PaywallModel.State> = model.state

    /** Loads the offer (again after a failure). */
    fun load() {
        viewModelScope.launch { model.load() }
    }

    /** Buys the loaded offer. */
    fun subscribe() {
        viewModelScope.launch { model.subscribe() }
    }

    /** Restores earlier purchases. */
    fun restore() {
        viewModelScope.launch { model.restore() }
    }

    companion object {
        /** Makes the paywall's view model with the app's purchase provider and access service calls. */
        fun factory(
            purchases: PurchaseProviding,
            onEntitlementChange: suspend (PremiumStatus) -> Unit,
            linkPurchases: suspend () -> Unit,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { PaywallViewModel(purchases, onEntitlementChange, linkPurchases) }
        }
    }
}
