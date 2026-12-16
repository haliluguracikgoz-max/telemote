package app.telemote.approot

import app.telemote.core.KillSwitchProvider
import app.telemote.core.TVController
import app.telemote.core.TVControllerFactory
import app.telemote.core.TVDevice
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.protocols.support.TVAdapter

/**
 * Creates the controller for a saved TV from the brand adapters this build ships, plus the Demo TV.
 * A protocol the backend switched off (a firmware update broke it) is refused before any socket
 * opens; the Demo TV never touches the network, so no kill switch applies to it. A port of the iOS
 * `AppTVControllerFactory`.
 *
 * @param adapters each protocol once; a later duplicate replaces an earlier one.
 */
class AppTVControllerFactory(
    adapters: List<TVAdapter>,
    private val dependencies: AdapterDependencies,
    private val killSwitches: KillSwitchProvider,
) : TVControllerFactory {
    private val adapters: Map<TVProtocol, TVAdapter> = buildMap {
        for (adapter in adapters) put(adapter.tvProtocol, adapter)
    }

    /** Protocols this build can control. */
    val supportedProtocols: Set<TVProtocol> get() = adapters.keys

    override suspend fun makeController(device: TVDevice): TVController {
        val adapter = adapters[device.tvProtocol] ?: throw TVError.Unsupported
        if (device.tvProtocol != TVProtocol.Demo && killSwitches.isDisabled(device.tvProtocol)) {
            throw TVError.DisabledRemotely
        }
        return adapter.makeController(device, dependencies)
    }
}

/**
 * Kill switches from a fixed set: tests, previews, and the moment before the first remote
 * configuration arrives (nothing is switched off then).
 */
class FixedKillSwitches(private val disabled: Set<TVProtocol> = emptySet()) : KillSwitchProvider {
    override suspend fun isDisabled(tvProtocol: TVProtocol): Boolean = tvProtocol in disabled
}
