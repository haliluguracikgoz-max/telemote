// Ported from ios/Packages/Protocols/Sources/RokuECP/RokuECP.swift.
package app.telemote.protocols.roku

import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.protocols.support.TVAdapter

/**
 * Roku External Control Protocol (ECP): plain HTTP on TCP port 8060, no authentication and no
 * pairing (spec §6.3). Protocol notes, sources and open questions: `docs/protocols/roku.md`;
 * fixtures: `shared/protocol-fixtures/roku`; mock TV: `tools/mock-tvs/roku`.
 *
 * Roku OS 14.1+ refuses keys and most queries while "Control by mobile apps" is Limited (the
 * default) or Disabled: `connect` and `perform` then throw `TVError.LimitedMode`, and the pairing
 * screen shows the guide to the setting and tests again when the app returns to the foreground.
 *
 * The adapter sends no Wake-on-LAN packet itself: the session manager wakes the TV with the MAC
 * address `refreshedDevice()` reports, and the controller offers `Capability.PowerOn`.
 */
object RokuAdapter : TVAdapter {
    override val tvProtocol: TVProtocol = TVProtocol.RokuEcp

    /** The ECP port, used when the device has no `port` of its own. */
    const val DEFAULT_PORT: Int = 8060

    override fun makeController(device: TVDevice, dependencies: AdapterDependencies): TVController =
        RokuEcpController(device, dependencies.http, dependencies.dispatcher)
}
