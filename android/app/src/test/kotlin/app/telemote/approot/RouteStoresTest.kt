package app.telemote.approot

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RouteStoresTest {
    @get:Rule
    val compose = createComposeRule()

    class Probe : ViewModel() {
        var isCleared = false
            private set

        override fun onCleared() {
            isCleared = true
        }
    }

    @Test
    fun aRouteKeepsItsViewModelsUntilTheAppLeavesIt() {
        val stores = RouteStores()
        val pairing = stores.probe("pairing:a")
        val settings = stores.probe("settings")
        assertSame(pairing, stores.probe("pairing:a"))

        stores.keepOnly(setOf("pairing:a"))
        assertFalse(pairing.isCleared)
        assertTrue(settings.isCleared)
        assertEquals(setOf("pairing:a"), stores.keys)

        stores.keepOnly(setOf("remote:a"))
        assertTrue(pairing.isCleared)
        assertNotSame(pairing, stores.probe("pairing:a"))
    }

    @Test
    fun clearingEndsEveryRoute() {
        val stores = RouteStores()
        val probes = listOf(stores.probe("remote:a"), stores.probe("settings"))

        stores.clear()

        assertTrue(probes.all { it.isCleared })
        assertEquals(emptySet<String>(), stores.keys)
    }

    @Test
    fun eachRouteGetsItsOwnViewModelsAndState() {
        val stores = RouteStores()
        var route by mutableStateOf("pairing:a")
        val probes = mutableMapOf<String, Probe>()
        val startedMarked = mutableMapOf<String, Boolean>()
        compose.setContent {
            RouteScope(route, stores) {
                val probe: Probe = viewModel { Probe() }
                var marked by rememberSaveable { mutableStateOf(false) }
                if (route !in startedMarked) startedMarked[route] = marked
                SideEffect {
                    probes[route] = probe
                    marked = true
                }
            }
        }
        compose.waitForIdle()
        route = "pairing:b"
        compose.waitForIdle()

        assertNotSame(probes["pairing:a"], probes["pairing:b"])
        assertSame(probes["pairing:a"], stores.probe("pairing:a"))
        assertEquals(mapOf("pairing:a" to false, "pairing:b" to false), startedMarked)
    }

    private fun RouteStores.probe(key: String): Probe =
        ViewModelProvider.create(owner(key), viewModelFactory { initializer { Probe() } })[Probe::class]
}
