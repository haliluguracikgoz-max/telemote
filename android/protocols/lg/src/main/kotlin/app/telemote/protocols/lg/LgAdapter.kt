// Ported from ios/Packages/Protocols/Sources/LGWebOS/LGWebOS.swift.
package app.telemote.protocols.lg

import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.protocols.support.TVAdapter

/**
 * LG webOS TVs over SSAP (docs/protocols/lg.md): JSON messages on a WebSocket, on port 3001 with the
 * TV's self-signed certificate pinned on first use, or on port 3000 for firmware from before 2018.
 * The app registers this adapter in its `TVControllerFactory`.
 */
object LgAdapter : TVAdapter {
    override val tvProtocol: TVProtocol = TVProtocol.LgWebOs

    /** The TLS port every webOS TV opens; webOS 22 and later open only this one. */
    const val SECURE_PORT: Int = 3_001

    /** The plain port of firmware from before 2018 (webOS 1 to 3.5). */
    const val PLAIN_PORT: Int = 3_000

    override fun makeController(device: TVDevice, dependencies: AdapterDependencies): TVController =
        LgController(device, dependencies)
}
