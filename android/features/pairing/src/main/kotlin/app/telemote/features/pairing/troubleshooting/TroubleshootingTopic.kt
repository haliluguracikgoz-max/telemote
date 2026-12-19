package app.telemote.features.pairing.troubleshooting

import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.features.pairing.TVBrandFamily

/** Where the troubleshooting center was opened from, and what went wrong. */
data class TroubleshootingContext(
    val entryPoint: EntryPoint,
    /** The TV's protocol, when a TV is known. */
    val tvProtocol: TVProtocol? = null,
    /** The error that brought the user here, if any. */
    val issue: TVError? = null,
) {
    enum class EntryPoint {
        /** No TV was found, or the user asked for help on the discovery screen. */
        Discovery,

        /** Pairing failed. */
        Pairing,

        /** The remote lost the TV, or a command failed. */
        Remote,
    }

    /** The brand whose instructions apply; null when no TV is known yet. */
    val brand: TVBrandFamily? get() = tvProtocol?.let(TVBrandFamily::of)
}

/**
 * One thing to check in the troubleshooting center (spec §8.3). Brand-specific topics carry the brand
 * whose menu names to show; null means "brand not known yet": show every brand.
 */
sealed interface TroubleshootingTopic {
    /** The local network permission for this app (Android 17 and later: "Nearby devices"). */
    data object LocalNetworkPermission : TroubleshootingTopic

    /** The phone and the TV on the same Wi-Fi network (not a guest network or another band's SSID). */
    data object SameNetwork : TroubleshootingTopic

    /**
     * The TV is on, or stays reachable in network standby (Samsung "Power On with Mobile", LG "Mobile
     * TV On", Roku "Fast TV start", Android TV "Remote start" / "Network standby").
     */
    data class TvPower(val brand: TVBrandFamily?) : TroubleshootingTopic

    /**
     * Restart the TV. A TV can be on while its network connection no longer receives what is sent to
     * everyone on the network: then no phone finds it, nor reaches it at its address, until it
     * restarts (#28).
     */
    data class RestartTv(val brand: TVBrandFamily?) : TroubleshootingTopic

    /**
     * Settings on the TV that allow control from phone apps (Samsung Device Connection Manager and its
     * Access Notification, LG Connect Apps, Roku "Control by mobile apps", Android TV Remote Service).
     */
    data class TvSettings(val brand: TVBrandFamily?) : TroubleshootingTopic

    /** Router client (AP) isolation. */
    data object ClientIsolation : TroubleshootingTopic

    /** A VPN on the phone. */
    data object Vpn : TroubleshootingTopic

    /** Where the TV shows its IP address, for manual entry. */
    data class FindIpAddress(val brand: TVBrandFamily?) : TroubleshootingTopic

    /** Pair the TV again (reset TV, removed from its device list, changed certificate). */
    data object PairAgain : TroubleshootingTopic

    /** "Test again" applies: the app can check this topic. The others are actions. */
    val isTestable: Boolean
        get() = when (this) {
            LocalNetworkPermission, SameNetwork, is TvPower, is TvSettings, ClientIsolation, Vpn -> true
            // The check asks the TV that was restarted. While no TV is known it could only look for any
            // TV, and another one answering says nothing about the restart.
            is RestartTv -> brand != null
            is FindIpAddress, PairAgain -> false
        }

    companion object {
        /**
         * The topics for a context, the most likely fix first. Only steps that fit the TV's brand are
         * listed; Roku Limited mode always leads with the Roku setting.
         *
         * @param hasLocalNetworkPermission the platform has a local network permission (Android 17
         *   and later); without it, [LocalNetworkPermission] is never listed.
         */
        fun topics(context: TroubleshootingContext, hasLocalNetworkPermission: Boolean = true): List<TroubleshootingTopic> {
            val brand = context.brand
            val power = TvPower(brand)
            val restart = RestartTv(brand)
            val settings = TvSettings(brand)
            val findIp = FindIpAddress(brand)
            val network = listOf(SameNetwork, LocalNetworkPermission, Vpn, ClientIsolation)
            val ordered: List<TroubleshootingTopic> = when (context.issue) {
                TVError.LimitedMode -> listOf(TvSettings(TVBrandFamily.Roku), SameNetwork, Vpn)
                TVError.PairingRejected -> listOf(settings, PairAgain, SameNetwork)
                TVError.Unauthorized, TVError.CertificateChanged, TVError.InvalidPairingCode -> listOf(PairAgain, settings)
                TVError.PairingTimedOut -> if (context.entryPoint == TroubleshootingContext.EntryPoint.Remote) {
                    // A paired TV showed its own prompt and nobody answered it: most likely the TV asks
                    // every time (Samsung Access Notification), which its settings fix.
                    listOf(settings, PairAgain, SameNetwork, power, ClientIsolation, Vpn)
                } else {
                    // Samsung answers at once, without a prompt, when the phone is in another subnet.
                    listOf(SameNetwork, PairAgain, power, ClientIsolation, Vpn)
                }
                TVError.UntrustedHost -> listOf(Vpn, SameNetwork, findIp)
                TVError.ConnectionRefused -> listOf(settings, restart, power) + network + findIp
                null -> if (context.entryPoint == TroubleshootingContext.EntryPoint.Discovery) {
                    listOf(LocalNetworkPermission, SameNetwork, power, restart, Vpn, ClientIsolation, settings, findIp)
                } else {
                    // The remote shows the TV as off.
                    listOf(power, restart) + network + listOf(settings, findIp)
                }
                TVError.Unreachable, TVError.TimedOut -> if (brand != null) {
                    // This TV was found on the network, so a restart is the likely fix. A TV that looks
                    // off opens the center without an error (above).
                    listOf(restart, power) + network + listOf(settings, findIp)
                } else {
                    // Nothing answered at a typed address.
                    listOf(power, restart) + network + listOf(settings, findIp)
                }
                TVError.PairingRequired, TVError.Unsupported, is TVError.ProtocolViolation, TVError.DisabledRemotely,
                TVError.Cancelled,
                -> listOf(power) + network + settings
            }
            val hasTv = context.tvProtocol != null && context.entryPoint != TroubleshootingContext.EntryPoint.Discovery
            return ordered
                .filter { topic ->
                    when (topic) {
                        PairAgain -> hasTv
                        LocalNetworkPermission -> hasLocalNetworkPermission
                        else -> true
                    }
                }
                .distinct()
        }
    }
}
