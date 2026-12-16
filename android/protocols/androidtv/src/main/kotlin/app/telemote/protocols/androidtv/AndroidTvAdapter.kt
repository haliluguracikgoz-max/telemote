package app.telemote.protocols.androidtv

import app.telemote.core.TVController
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.protocols.support.AdapterDependencies
import app.telemote.protocols.support.TVAdapter

/**
 * Android TV Remote v2: Android TV, Google TV and Android-based TVs (Sony, Philips, TCL, Hisense,
 * Sharp and others) on ports 6466 and 6467. Protocol notes: `docs/protocols/androidtv.md`.
 *
 * The controller pairs with a six-hex-digit code the TV shows
 * (`PairingPrompt.EnterCode(CodeFormat.SIX_HEX)`) and keeps the TV's certificate pin in the
 * credential store. Its client certificate comes from `AdapterDependencies.clientIdentities` under
 * [CLIENT_IDENTITY_LABEL], shared by every Android TV.
 */
object AndroidTvAdapter : TVAdapter {
    /**
     * The `clientIdentities` label of the one client certificate that every paired Android TV knows
     * this install by. Keep it when one TV is forgotten (the others still use it); delete it on
     * account deletion or a reset. Never change the value: every TV would have to pair again. The
     * same value as on iOS.
     */
    const val CLIENT_IDENTITY_LABEL: String = "androidtv"

    override val tvProtocol: TVProtocol get() = TVProtocol.AndroidTvRemote

    override fun makeController(device: TVDevice, dependencies: AdapterDependencies): TVController =
        AndroidTvRemoteController(device, dependencies)
}
