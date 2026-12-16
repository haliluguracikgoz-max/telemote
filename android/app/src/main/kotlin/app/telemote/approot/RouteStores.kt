package app.telemote.approot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner

/**
 * The ViewModel stores of the screens the app shows, one per route key (`pairing:<TV id>`,
 * `settings`...). [AppModel] keeps them, so a rotation keeps each screen's ViewModels (a pairing
 * attempt keeps running), and clears a store when the app leaves its route: the screen's ViewModels
 * stop their work then, as a navigation destination's do.
 */
class RouteStores {
    private val owners = LinkedHashMap<String, Owner>()

    /** The keys that have a store now, oldest first. */
    val keys: Set<String> get() = owners.keys.toSet()

    /** The store owner of [key], made on first use. */
    fun owner(key: String): ViewModelStoreOwner = owners.getOrPut(key) { Owner() }

    /** Clears the ViewModels of every route but [keys]. */
    fun keepOnly(keys: Set<String>) {
        val iterator = owners.entries.iterator()
        while (iterator.hasNext()) {
            val (key, owner) = iterator.next()
            if (key !in keys) {
                iterator.remove()
                owner.viewModelStore.clear()
            }
        }
    }

    /** Clears every route's ViewModels: the activity is finishing. */
    fun clear() = keepOnly(emptySet())

    private class Owner : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }
}

/**
 * Shows the screen of the route [key]: its `viewModel()` calls use the route's store, and its
 * remembered state is the route's own (another TV's pairing screen starts afresh).
 */
@Composable
fun RouteScope(key: String, stores: RouteStores, content: @Composable () -> Unit) {
    key(key) {
        CompositionLocalProvider(LocalViewModelStoreOwner provides stores.owner(key)) { content() }
    }
}
