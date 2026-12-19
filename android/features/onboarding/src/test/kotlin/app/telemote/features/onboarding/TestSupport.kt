@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.features.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.viewModelFactory
import app.telemote.core.MacAddress
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.features.onboarding.discovery.DiscoveryDependencies
import app.telemote.features.onboarding.discovery.DiscoveryTimings
import app.telemote.features.onboarding.discovery.DiscoveryUpdate
import app.telemote.features.onboarding.discovery.ProbeResult
import app.telemote.features.onboarding.discovery.TVDiscovering
import app.telemote.features.onboarding.discovery.UnresponsiveTV
import kotlin.reflect.KClass
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/** Runs `Dispatchers.Main` (and so `viewModelScope`) on a test dispatcher with virtual time. */
class MainDispatcherRule(val dispatcher: TestDispatcher = StandardTestDispatcher()) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(dispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}

/**
 * A discovery service the test drives: every collected scan reads a channel the test feeds. All
 * calls happen on the test thread.
 */
class FakeDiscovery : TVDiscovering {
    private val scans = mutableListOf<Channel<DiscoveryUpdate>>()

    /** How many scans ended (cancelled by the view model or finished by the test). */
    var endedScanCount = 0
        private set

    val probedHosts = mutableListOf<String>()

    /** Answers [probe]; null answers [ProbeResult.NotFound]. */
    var probeHandler: (suspend (String) -> ProbeResult)? = null

    /** How many scans started. */
    val scanCount: Int get() = scans.size

    override fun scan(): Flow<DiscoveryUpdate> = flow {
        val channel = Channel<DiscoveryUpdate>(Channel.UNLIMITED)
        scans += channel
        try {
            for (update in channel) {
                emit(update)
            }
        } finally {
            endedScanCount += 1
        }
    }

    /** Sends an update to the newest scan. */
    fun send(update: DiscoveryUpdate) {
        scans.lastOrNull()?.trySend(update)
    }

    /** Ends the newest scan, as if the scanner stopped on its own. */
    fun finishScan() {
        scans.lastOrNull()?.close()
    }

    override suspend fun probe(host: String): ProbeResult {
        probedHosts += host
        return probeHandler?.invoke(host) ?: ProbeResult.NotFound
    }
}

/** A probe that failed with an error. */
class ProbeFailure : Exception("probe failed")

object Samples {
    val phaseOneProtocols: Set<TVProtocol> =
        setOf(TVProtocol.SamsungTizen, TVProtocol.LgWebOs, TVProtocol.RokuEcp, TVProtocol.AndroidTvRemote)

    fun tv(
        tvProtocol: TVProtocol,
        name: String = "Living Room TV",
        host: String = "192.168.1.20",
        manufacturer: String? = null,
        model: String? = null,
        mac: String? = null,
        hardwareIds: Set<String> = emptySet(),
    ): TVDevice = TVDevice(
        tvProtocol = tvProtocol,
        manufacturer = manufacturer,
        model = model,
        name = name,
        host = host,
        macAddress = mac?.let { MacAddress.parse(it) },
        hardwareIds = hardwareIds,
    )

    val samsung = tv(TVProtocol.SamsungTizen, name = "Living Room TV", host = "192.168.1.20", model = "QN65Q80C")
    val lg = tv(TVProtocol.LgWebOs, name = "Bedroom TV", host = "192.168.1.30", model = "OLED55C3")
    val roku = tv(TVProtocol.RokuEcp, name = "Kitchen Roku", host = "192.168.1.40", manufacturer = "TCL")

    /** The TV at [samsung]'s address, never saved, while it announces itself but does not respond. */
    val unresponsiveSamsung =
        UnresponsiveTV(id = "uuid:samsung-1", tvProtocol = TVProtocol.SamsungTizen, host = samsung.host)

    /** A saved TV that announces itself but does not respond. */
    val unresponsiveDen = UnresponsiveTV(
        id = "uuid:samsung-2",
        tvProtocol = TVProtocol.SamsungTizen,
        host = "192.168.1.21",
        knownDevice = tv(TVProtocol.SamsungTizen, name = "Den", host = "192.168.1.21"),
    )
}

fun testDependencies(
    discovery: TVDiscovering,
    timeSource: TimeSource,
    supported: Set<TVProtocol> = Samples.phaseOneProtocols,
    isDemoAvailable: Boolean = true,
    allowsLoopback: Boolean = false,
    isInForeground: MutableStateFlow<Boolean> = MutableStateFlow(true),
    timings: DiscoveryTimings = DiscoveryTimings.standard,
): DiscoveryDependencies = DiscoveryDependencies(
    discovery = discovery,
    supportedProtocols = supported,
    isDemoAvailable = isDemoAvailable,
    allowsLoopbackAddresses = allowsLoopback,
    isInForeground = isInForeground,
    timeSource = timeSource,
    timings = timings,
)

/** Makes a view model in [store], so a test can clear it the way the system does. */
fun <T : ViewModel> ViewModelStore.make(type: KClass<T>, create: () -> T): T =
    ViewModelProvider.create(this, viewModelFactory { addInitializer(type) { create() } })[type]
