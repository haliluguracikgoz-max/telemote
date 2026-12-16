// Ported from ios/Packages/Discovery/Sources/Discovery/SSDP/SSDP.swift.
package app.telemote.discovery

import app.telemote.core.Bytes
import app.telemote.core.encodeUtf8

/** SSDP constants and the M-SEARCH requests discovery sends (UPnP Device Architecture 1.1 §1.3). */
internal object Ssdp {
    const val MULTICAST_ADDRESS = "239.255.255.250"
    const val PORT = 1900

    /** Larger datagrams are dropped unparsed. */
    const val MAXIMUM_DATAGRAM_BYTES = 8192

    /** A search target: printable ASCII without spaces. */
    class SearchTarget private constructor(val rawValue: String) {
        override fun equals(other: Any?): Boolean = other is SearchTarget && other.rawValue == rawValue

        override fun hashCode(): Int = rawValue.hashCode()

        override fun toString(): String = rawValue

        companion object {
            fun of(rawValue: String): SearchTarget? {
                if (rawValue.isEmpty() || Utf8.length(rawValue) > 256) return null
                if (!rawValue.all { it.code > AsciiByte.SPACE && it.code < AsciiByte.DELETE }) return null
                return SearchTarget(rawValue)
            }

            /** Roku External Control Protocol. */
            val ROKU_ECP = SearchTarget("roku:ecp")

            /** LG webOS second screen (the SSAP service). */
            val LG_SECOND_SCREEN = SearchTarget("urn:lge-com:service:webos-second-screen:1")

            /** Samsung Tizen remote control receiver. */
            val SAMSUNG_REMOTE_CONTROL = SearchTarget("urn:samsung.com:device:RemoteControlReceiver:1")

            /** DIAL: many smart TVs and streaming devices answer it. */
            val DIAL = SearchTarget("urn:dial-multiscreen-org:service:dial:1")

            /** What every search asks for, in this order. */
            val ALL: List<SearchTarget> = listOf(ROKU_ECP, LG_SECOND_SCREEN, SAMSUNG_REMOTE_CONTROL, DIAL)
        }
    }

    /** Multicast search. `MX` (1 to 5 seconds) is required for multicast. */
    fun multicastSearch(target: SearchTarget, maximumWaitSeconds: Int = 2): Bytes {
        val wait = maximumWaitSeconds.coerceIn(1, 5)
        val text = "M-SEARCH * HTTP/1.1\r\nHOST: $MULTICAST_ADDRESS:$PORT\r\nMAN: \"ssdp:discover\"\r\n" +
            "MX: $wait\r\nST: ${target.rawValue}\r\n\r\n"
        return text.encodeUtf8()
    }

    /** Unicast search to one host: `HOST` is the target and there is no `MX`. Null unless [host] is IPv4. */
    fun unicastSearch(target: SearchTarget, host: String): Bytes? {
        val address = IPv4Host.parse(host) ?: return null
        val text = "M-SEARCH * HTTP/1.1\r\nHOST: $address:$PORT\r\nMAN: \"ssdp:discover\"\r\n" +
            "ST: ${target.rawValue}\r\n\r\n"
        return text.encodeUtf8()
    }
}
