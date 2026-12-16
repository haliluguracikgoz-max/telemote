package app.telemote.features.pairing

import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** What the pairing feature reads from the platform. */
internal object Platform {
    /** Android 17 (API 37): apps that target it need the local network permission (ADR 0005 §3). */
    private const val LOCAL_NETWORK_PERMISSION_SDK = 37

    /** This Android version has the local network permission ("Nearby devices" in Settings). */
    @get:ChecksSdkIntAtLeast(api = LOCAL_NETWORK_PERMISSION_SDK)
    val hasLocalNetworkPermission: Boolean get() = Build.VERSION.SDK_INT >= LOCAL_NETWORK_PERMISSION_SDK

    /** The scope a ViewModel gets by default: the main thread, as `viewModelScope` uses. */
    fun mainScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
}
