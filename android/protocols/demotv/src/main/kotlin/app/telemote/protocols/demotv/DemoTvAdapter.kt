package app.telemote.protocols.demotv

import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.protocols.support.TVAdapter

/**
 * The Demo TV as a protocol adapter: register it with the brand adapters, and a device whose
 * protocol is [TVProtocol.Demo] gets the station's Demo TV. The session and the Demo TV screen then
 * drive the same instance, which keeps what it shows across connections.
 */
object DemoTvAdapter : TVAdapter {
    override val tvProtocol: TVProtocol = TVProtocol.Demo

    /** The shared Demo TV for [device] ([DemoTvStation.shared]). It needs no network, so it uses none of [dependencies]. */
    override fun makeController(device: TVDevice, dependencies: AdapterDependencies): TVController =
        DemoTvStation.shared.controller(device)
}
