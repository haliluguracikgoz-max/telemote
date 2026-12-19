// Ported from ios/Packages/Discovery/Sources/Discovery/Model/DiscoveryResult.swift.
package app.telemote.discovery

import app.telemote.core.DeviceId
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol

/** How a TV was found. A TV found several ways lists each of them. */
enum class DiscoverySource {
    /** DNS-SD over multicast DNS: Android NSD (Bonjour on iOS). */
    Mdns,
    Ssdp,
    UnicastProbe,
    ManualEntry,

    /** It matched one of the known devices passed to the scan. */
    KnownDevice,
}

/** Whether the app can control a TV that answered. */
sealed interface TVSupport {
    data object Supported : TVSupport

    /** The TV answered but cannot be controlled (for example a 2015 Samsung set). */
    data class Unsupported(val reason: UnsupportedReason) : TVSupport

    /** The TV can be controlled after the user changes a setting on it. */
    data class NeedsSettingChange(val change: SettingChange) : TVSupport
}

enum class UnsupportedReason {
    /**
     * A 2014-2015 Samsung set (or another H or J series model) that only pairs through encrypted
     * PIN pairing.
     */
    EncryptedPairing,
}

enum class SettingChange {
    /** Roku: Settings > System > Advanced system settings > Control by mobile apps is Disabled. */
    RokuMobileControl,
}

/** One TV found by a scan or at a typed address. */
data class DiscoveryResult(
    /**
     * The TV with a first capability guess. [TVDevice.name] is empty when the TV reported none; a
     * known device keeps its id, custom name, room and capabilities.
     */
    val device: TVDevice,
    val sources: Set<DiscoverySource>,
    val support: TVSupport,
    /**
     * True when [device] is one of the known devices passed to the scan, matched by MAC address,
     * hardware id or address.
     */
    val isKnown: Boolean,
) {
    val id: DeviceId get() = device.id
}

/**
 * A TV that is on and announces itself on the network, but answers nothing that the app sends to it
 * (issues #28 and #48). Some TVs stop receiving what is sent to everyone on the network, so no device
 * can look up their hardware address. A restart of the TV cures that.
 */
data class UnreachableTV(
    /** The TV's hardware id, as in [TVDevice.hardwareIds]. */
    val id: String,
    val tvProtocol: TVProtocol,
    val host: String,
    /**
     * The known device passed to the scan that this TV is. Null for a TV that was never saved: its
     * announcement tells no name.
     */
    val knownDevice: TVDevice? = null,
)

/** The state of a running scan. Each snapshot replaces the previous one. */
data class DiscoverySnapshot(
    /** Every TV found so far (supported or not), in the order they were first found. */
    val results: List<DiscoveryResult> = emptyList(),
    /**
     * The TVs that are on, but have not answered for a while. A TV leaves this list as soon as it
     * answers, or when it stops announcing itself.
     */
    val unreachableTVs: List<UnreachableTV> = emptyList(),
    val access: Access = Access.Undetermined,
    val network: NetworkStatus = NetworkStatus.Unknown,
    /**
     * True while multicast SSDP searches go out: sending to the SSDP group succeeds (the scan holds the
     * Wi-Fi multicast lock meanwhile). Unicast searches go to the hosts that are there either way.
     */
    val isMulticastActive: Boolean = false,
    /**
     * True during the active search: the first `searchDuration` of running time (5 minutes by
     * default), counted from when the scan may reach the local network (so also true while
     * [Access.PermissionNeeded]). Scanning goes on at a slower pace afterwards.
     */
    val isSearching: Boolean = true,
) {
    /** Whether the app may reach the local network. A scan reports it in its first snapshot. */
    enum class Access {
        /** Not reported yet. A scan never publishes it. */
        Undetermined,

        /** Android 16 and earlier, or the `ACCESS_LOCAL_NETWORK` permission is granted. */
        Granted,

        /**
         * Android 17 and later without the `ACCESS_LOCAL_NETWORK` runtime permission: not asked yet,
         * or refused. The scan sends nothing to the local network meanwhile, and starts searching by
         * itself once the permission is granted. Asking is the onboarding's job.
         */
        PermissionNeeded,
    }

    enum class NetworkStatus {
        Unknown,

        /** A Wi-Fi or Ethernet interface with a private IPv4 address is up. */
        Available,
        Unavailable,
    }

    /** The TVs the app can control, in the order they were first found. */
    val devices: List<TVDevice>
        get() = results.filter { it.support == TVSupport.Supported }.map { it.device }
}

/** What answered at an address the user typed. */
sealed interface IdentificationResult {
    data class Found(val result: DiscoveryResult) : IdentificationResult

    /** Something answered, but it is not a TV this module recognizes. */
    data object UnrecognizedDevice : IdentificationResult

    data object NoResponse : IdentificationResult

    /** The typed address was refused before anything was sent to it (see [ManualAddress]). */
    data class Refused(val error: ManualAddressError) : IdentificationResult
}
