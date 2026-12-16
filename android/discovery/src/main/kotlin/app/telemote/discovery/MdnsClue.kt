// Ported from ios/Packages/Discovery/Sources/Discovery/Bonjour/BonjourClue.swift.
package app.telemote.discovery

import app.telemote.core.MacAddress
import app.telemote.core.TVProtocol
import java.net.URI
import java.net.URISyntaxException

/** The brand endpoints a unicast probe can try on a host. */
internal enum class ProbeBrand {
    Samsung,
    Lg,
    Roku,
    AndroidTv,
    ;

    companion object {
        val EVERY_BRAND: Set<ProbeBrand> = entries.toSet()

        fun from(tvProtocol: TVProtocol): ProbeBrand? = when (tvProtocol) {
            TVProtocol.SamsungTizen -> Samsung
            TVProtocol.LgWebOs -> Lg
            TVProtocol.RokuEcp -> Roku
            TVProtocol.AndroidTvRemote -> AndroidTv
            TVProtocol.FireTv, TVProtocol.VizioSmartCast, TVProtocol.SonyBravia, TVProtocol.PhilipsJointSpace,
            TVProtocol.Dlna, TVProtocol.Demo,
            -> null
        }

        /** The brands a manufacturer name points at; every brand when it is unknown. */
        fun brands(manufacturer: String?): Set<ProbeBrand> {
            val name = manufacturer?.lowercase() ?: ""
            return when {
                name.startsWith("samsung") -> setOf(Samsung)
                name.startsWith("lg") -> setOf(Lg)
                name.startsWith("roku") -> setOf(Roku)
                else -> EVERY_BRAND
            }
        }
    }
}

/** Names, models and ids a strategy learned about a host before (or without) knowing its brand. */
internal data class HostHint(
    val name: RankedName? = null,
    val manufacturer: String? = null,
    val model: String? = null,
    val hardwareIds: Set<String> = emptySet(),
)

/** A device name and how much to trust it: a higher rank replaces a lower one. */
internal data class RankedName(val text: String, val rank: Rank) {
    /** In increasing trust. */
    enum class Rank {
        /** From a saved device: replaced by anything discovery finds. */
        Stored,

        /** A model name standing in for a name. */
        Model,

        /** Announced on the network (UPnP friendlyName, DNS-SD instance name). */
        Announced,

        /** From the TV's own API (Samsung device info, Roku device-info). */
        DeviceApi,
    }

    companion object {
        /** The cleaned name ([DisplayText.clean]); null when nothing is left. */
        fun of(text: String?, rank: Rank): RankedName? = DisplayText.clean(text)?.let { RankedName(it, rank) }
    }
}

/** What a DNS-SD service says about the device behind it. */
internal sealed interface MdnsClue {
    /** An Android TV remote service: the protocol is known. */
    data class AndroidTv(val name: RankedName?, val bluetoothMac: MacAddress?) : MdnsClue

    /** A Samsung multiscreen service. [infoHost] is the private IPv4 host of the TXT `se` URL. */
    data class Samsung(val deviceUuid: String?, val infoHost: String?) : MdnsClue

    /** An AirPlay or Google Cast receiver that may be a TV: probe [brands] at its address. */
    data class Receiver(val brands: Set<ProbeBrand>, val hint: HostHint) : MdnsClue
}

internal object MdnsClassifier {
    fun clue(service: MdnsService): MdnsClue? = when (normalizedType(service.type)) {
        MdnsServiceType.ANDROID_TV_REMOTE -> MdnsClue.AndroidTv(
            name = RankedName.of(service.name, RankedName.Rank.Announced),
            bluetoothMac = service.txt["bt"]?.let(MacAddress::parse),
        )
        MdnsServiceType.SAMSUNG_MULTISCREEN -> MdnsClue.Samsung(
            deviceUuid = HardwareId.uuidValue(service.name),
            infoHost = infoHost(service.txt["se"]),
        )
        MdnsServiceType.AIR_PLAY -> airPlayClue(service)
        MdnsServiceType.GOOGLE_CAST -> {
            val name = RankedName.of(service.txt["fn"], RankedName.Rank.Announced)
                ?: RankedName.of(service.name, RankedName.Rank.Announced)
            val ids = HardwareId.uuidValue(service.txt["id"])?.let { setOf(HardwareId.uuid(it)) }.orEmpty()
            MdnsClue.Receiver(
                ProbeBrand.EVERY_BRAND,
                HostHint(name = name, model = DisplayText.clean(service.txt["md"]), hardwareIds = ids),
            )
        }
        else -> null
    }

    /** `_Type._TCP.` and `_type._tcp` are the same type. */
    fun normalizedType(type: String): String = type.lowercase().trimEnd('.')

    /** AirPlay receivers without a `manufacturer` (Apple devices) or from Apple are not TVs to probe. */
    private fun airPlayClue(service: MdnsService): MdnsClue? {
        val manufacturer = DisplayText.clean(service.txt["manufacturer"]) ?: return null
        if (manufacturer.lowercase().startsWith("apple")) return null
        val hint = HostHint(
            name = RankedName.of(service.name, RankedName.Rank.Announced),
            manufacturer = manufacturer,
            model = DisplayText.clean(service.txt["model"]),
        )
        return MdnsClue.Receiver(ProbeBrand.brands(manufacturer), hint)
    }

    /**
     * The host of Samsung's `se` URL (`http://192.168.1.20:8001/api/v2/`) when it is a private IPv4
     * address. Like an SSDP LOCATION, a URL over 512 bytes is refused unread.
     */
    fun infoHost(url: String?): String? {
        if (url == null || Utf8.length(url) > 512) return null
        val parsed = try {
            URI(url)
        } catch (error: URISyntaxException) {
            return null
        }
        val scheme = parsed.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        val address = parsed.host?.let(IPv4Host::parse) ?: return null
        return if (address.isLocalNetwork) address.toString() else null
    }
}
