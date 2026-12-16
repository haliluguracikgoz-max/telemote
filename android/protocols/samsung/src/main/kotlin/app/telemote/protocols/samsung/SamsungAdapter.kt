package app.telemote.protocols.samsung

import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.protocols.support.TVAdapter

/**
 * Samsung Tizen TVs, 2016 and later (spec §6.1, docs/protocols/samsung.md). The app registers it in
 * its `TVControllerFactory` under [TVProtocol.SamsungTizen].
 */
object SamsungAdapter : TVAdapter {
    override val tvProtocol: TVProtocol = TVProtocol.SamsungTizen

    override fun makeController(device: TVDevice, dependencies: AdapterDependencies): TVController =
        SamsungTizenController(device, dependencies)
}
