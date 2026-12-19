package app.telemote.features.onboarding.discovery

import android.os.SystemClock
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import kotlin.time.AbstractLongTimeSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Timing of the discovery screen. */
class DiscoveryTimings(
    /** No TV after this long: "still looking", with manual entry and help moved up. */
    val slowAfter: Duration = 4.seconds,
    emptyAfter: Duration = 5.minutes,
    /** Back from Settings, how long a scan must run without a refusal to count as allowed. */
    val recheckGrace: Duration = 2.seconds,
    /** The longest a manual address check may take. */
    val probeTimeout: Duration = 10.seconds,
    /**
     * How long the advice to restart a TV stays after the TV fell silent. While it restarts, for up to
     * two minutes, it does not announce itself.
     */
    val restartGrace: Duration = 3.minutes,
) {
    /**
     * The search window: no TV after this long, the empty state. Only time in the foreground counts
     * (the window waits while the app is in the background), and "Search Again" starts it over. A TV
     * found at any time is listed at once (#28).
     */
    val emptyAfter: Duration = maxOf(emptyAfter, slowAfter)

    companion object {
        /** The app's timings: the search goes on for up to 5 minutes. */
        val standard: DiscoveryTimings = DiscoveryTimings()

        /** For UI tests and previews, which cannot wait minutes: the empty state after 15 seconds. */
        val short: DiscoveryTimings = DiscoveryTimings(emptyAfter = 15.seconds)
    }
}

/** What the discovery screen needs. The app builds it once, at the composition root. */
class DiscoveryDependencies(
    val discovery: TVDiscovering,
    /** Protocols this build can control: the registered adapters minus kill-switched ones. */
    val supportedProtocols: Set<TVProtocol>,
    /** Whether the Demo TV can be opened. Its entry points are hidden otherwise. */
    val isDemoAvailable: Boolean = true,
    /** Accept loopback addresses in manual entry (debug builds that talk to a mock TV). */
    val allowsLoopbackAddresses: Boolean = false,
    /**
     * Whether the app is in the foreground (process lifecycle at least STARTED). While it is not,
     * the scan stops and the search window waits; coming back also checks local network access
     * again after a visit to Settings. The app passes its process lifecycle; the default never
     * leaves the foreground.
     */
    val isInForeground: Flow<Boolean> = flowOf(true),
    /**
     * Measures the search window and how long a TV has been silent. It goes on while the phone sleeps:
     * a TV that restarts does not wait for the phone. Tests pass the virtual time of their scheduler.
     */
    val timeSource: TimeSource = BootTimeSource,
    val timings: DiscoveryTimings = DiscoveryTimings.standard,
)

/** The time since the phone started, sleep included. `TimeSource.Monotonic` stands still in deep sleep. */
internal object BootTimeSource : AbstractLongTimeSource(DurationUnit.NANOSECONDS) {
    override fun read(): Long = SystemClock.elapsedRealtimeNanos()
}

/**
 * Why the user asked for help on the discovery screen, so the troubleshooting center can show the
 * relevant steps first (spec §8.3).
 */
data class DiscoveryHelpRequest(
    val reason: Reason,
    /** The TV's protocol when one was identified (brand-aware steps); null otherwise. */
    val tvProtocol: TVProtocol? = null,
    /** The TV the checks can connect to, for [Reason.TvNotResponding]; null otherwise. */
    val device: TVDevice? = null,
) {
    internal constructor(tv: UnresponsiveTV) : this(Reason.TvNotResponding, tv.tvProtocol, tv.device)

    enum class Reason {
        /** The TV is not in the list. */
        TvNotFound,

        /** The TV is on the network, but it does not respond. */
        TvNotResponding,

        /** Nothing answered at the address the user typed. */
        AddressNotAnswering,

        /** A device answered at the typed address, but this build cannot control it. */
        DeviceNotSupported,

        /** Local network access is off. */
        LocalNetworkDenied,

        /** There is no local network (Wi-Fi off). */
        NoNetwork,
    }

    /** The matching [TVError], for a troubleshooting context that is keyed by errors. */
    val issue: TVError?
        get() = when (reason) {
            Reason.TvNotResponding, Reason.AddressNotAnswering -> TVError.Unreachable
            Reason.DeviceNotSupported -> TVError.Unsupported
            Reason.TvNotFound, Reason.LocalNetworkDenied, Reason.NoNetwork -> null
        }
}

/** Where the discovery screen hands off. The screen passes each one to the app's navigation. */
sealed interface DiscoveryRoute {
    /** The user picked a TV, from the list or by address: start pairing with it. */
    data class SelectTV(val device: TVDevice) : DiscoveryRoute

    /** Open the troubleshooting center. */
    data class NeedHelp(val request: DiscoveryHelpRequest) : DiscoveryRoute

    /** Open the Demo TV. */
    data object TryDemo : DiscoveryRoute
}
