package app.telemote.approot

import app.telemote.platform.NetworkPathSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf

/**
 * What the app reads from the phone and opens on it, behind functions that tests replace: the
 * foreground, the network, the local network permission, the VPN, Google Play's subscription page and
 * the Demo TV's name in the app's language.
 */
class PlatformServices(
    /** The Demo TV's name in the language the user sees now. */
    val demoName: () -> String,
    /** True while the app is in the foreground: the current value first, then each change. */
    val foreground: () -> Flow<Boolean> = { flowOf(true) },
    /** The phone's network at each change that may matter to a TV connection. */
    val networkPaths: () -> Flow<NetworkPathSummary> = { emptyFlow() },
    /** Whether a VPN carries the phone's traffic now. */
    val isVpnActive: () -> Boolean = { false },
    /** Whether the app may use the local network now (Android 17's "Nearby devices" permission). */
    val hasLocalNetworkAccess: () -> Boolean = { true },
    /** Whether onboarding must still ask for local network access (Android 17 and later, not granted). */
    val needsLocalNetworkRequest: () -> Boolean = { false },
    /** Opens Google Play's subscription page; throws a `PurchaseException` when nothing on the phone opens it. */
    val manageSubscription: suspend () -> Unit = {},
)
