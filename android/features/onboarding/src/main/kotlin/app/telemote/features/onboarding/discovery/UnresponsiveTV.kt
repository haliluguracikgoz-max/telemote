package app.telemote.features.onboarding.discovery

import app.telemote.core.DeviceId
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol

/**
 * A TV that is on and announces itself on the network, but answers nothing (#28, #48): it stopped
 * receiving what is sent to everyone on the network, so no device can connect to it until it
 * restarts. The discovery screen says so and never offers it for pairing.
 */
data class UnresponsiveTV(
    /** The TV's hardware id, as in [TVDevice.hardwareIds]. */
    val id: String,
    val tvProtocol: TVProtocol,
    /** The address it announces itself from. */
    val host: String,
    /** The saved TV it is. Null for a TV that was never saved: its announcement tells no name. */
    val knownDevice: TVDevice? = null,
) {
    /** The name of a saved TV: the user's own, else the TV's. */
    val savedName: String? get() = DiscoveredTV.cleaned(knownDevice?.displayName)

    /** The maker, as the list names it for the TVs it found. */
    val brand: String?
        get() = knownDevice?.let { DiscoveredTV.brandOf(it) } ?: TVBrandName.names(tvProtocol).firstOrNull()

    /** What the list calls it; never empty. */
    val name: String get() = savedName ?: brand ?: host

    /**
     * The TV for the troubleshooting center, whose checks connect to it: the saved TV, or one made from
     * the announcement.
     */
    val device: TVDevice
        get() {
            val device = knownDevice ?: TVDevice(id = DeviceId(id), tvProtocol = tvProtocol, name = "", host = host)
            return device.copy(host = host, hardwareIds = device.hardwareIds + id)
        }

    internal fun isSameTVAs(other: TVDevice): Boolean = DiscoveryMerge.isSameTV(device, other)
}
