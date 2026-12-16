package app.telemote.protocols.demotv

import app.telemote.core.DeviceId
import app.telemote.core.TVDevice

/**
 * Keeps one Demo TV per demo device for the life of the app, so the session's controller and the
 * virtual TV screen are the same instance: what the remote does shows up on the screen.
 *
 * ```kotlin
 * // The controller factory, for a device whose protocol is TVProtocol.Demo (DemoTvAdapter):
 * DemoTvStation.shared.controller(device)
 * // The Demo TV screen, once it appears:
 * DemoTvStation.shared.useNames(names) // in the user's language
 * ```
 *
 * @param names names for Demo TVs made before [useNames] is called.
 * @param makeController makes a Demo TV (tests pass one on virtual time).
 */
class DemoTvStation(
    names: DemoTvNames = DemoTvNames(),
    private val makeController: (TVDevice, DemoTvNames) -> DemoTvController = { device, initial ->
        DemoTvController(device, initial)
    },
) {
    private val lock = Any()
    private val controllers = HashMap<DeviceId, DemoTvController>()
    private var names = names

    /** The Demo TV for [device], made the first time it is asked for and kept afterwards. */
    fun controller(device: TVDevice): DemoTvController =
        synchronized(lock) {
            controllers.getOrPut(device.id) { makeController(device, names) }
        }

    /** Uses [names] for every Demo TV, the ones already made and those made later. */
    suspend fun useNames(names: DemoTvNames) {
        val existing = synchronized(lock) {
            this.names = names
            controllers.values.toList()
        }
        for (controller in existing) {
            controller.setNames(names)
        }
    }

    companion object {
        /** The app's station. */
        val shared: DemoTvStation = DemoTvStation()
    }
}
