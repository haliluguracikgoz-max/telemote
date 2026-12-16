// Ported from ios/Packages/Discovery/Sources/Discovery/SSDP/SSDPAdvertisement.swift.
package app.telemote.discovery

import app.telemote.core.MacAddress
import java.net.URI
import java.net.URISyntaxException

/**
 * The start line and headers of an SSDP datagram (HTTP over UDP), checked defensively: at most
 * [Ssdp.MAXIMUM_DATAGRAM_BYTES], valid UTF-8, no control characters other than tab, CR and LF.
 */
internal class SsdpMessage private constructor(
    val kind: Kind,
    /** Values by lower-cased header name; for a repeated header the first value wins. */
    val headers: Map<String, String>,
) {
    sealed interface Kind {
        data class Response(val status: Int) : Kind

        data object Notify : Kind

        data object Search : Kind
    }

    companion object {
        const val MAXIMUM_HEADER_LINES = 64

        fun parse(datagram: ByteArray): SsdpMessage? {
            if (datagram.isEmpty() || datagram.size > Ssdp.MAXIMUM_DATAGRAM_BYTES) return null
            if (!datagram.all { AsciiByte.isTextByte(it.toInt() and 0xFF) }) return null
            if (Utf8.decode(datagram) == null) return null
            val lines = lines(datagram)
            val startLine = lines.firstOrNull() ?: return null
            val kind = parseKind(startLine) ?: return null
            if (lines.size - 1 > MAXIMUM_HEADER_LINES) return null
            return SsdpMessage(kind, parseHeaders(lines.drop(1)))
        }

        /** The lines before the first empty one; CR LF and bare LF both end a line. */
        private fun lines(datagram: ByteArray): List<String> {
            val lines = ArrayList<String>()
            var start = 0
            while (start <= datagram.size) {
                var end = start
                while (end < datagram.size && datagram[end].toInt() != AsciiByte.LINE_FEED) end += 1
                var lineEnd = end
                if (lineEnd > start && datagram[lineEnd - 1].toInt() == AsciiByte.CARRIAGE_RETURN) lineEnd -= 1
                if (lineEnd == start) break
                lines.add(Utf8.decode(datagram, start, lineEnd) ?: break)
                start = end + 1
            }
            return lines
        }

        private fun parseKind(startLine: String): Kind? {
            val parts = SwiftText.split(startLine, ' ', maxSplits = 2)
            if (parts.size < 2) return null
            if (parts[0].uppercase().startsWith("HTTP/1.")) {
                val status = parts[1]
                if (status.length != 3 || !status.all { it in '0'..'9' }) return null
                val code = status.toInt()
                return if (code in 100..599) Kind.Response(code) else null
            }
            if (parts.size != 3 || parts[1] != "*" || !parts[2].uppercase().startsWith("HTTP/1.")) return null
            return when (parts[0].uppercase()) {
                "NOTIFY" -> Kind.Notify
                "M-SEARCH" -> Kind.Search
                else -> null
            }
        }

        private fun parseHeaders(lines: List<String>): Map<String, String> {
            val headers = LinkedHashMap<String, String>()
            for (line in lines) {
                val colon = line.indexOf(':')
                if (colon < 0) continue
                val name = UnicodeText.trim(line.substring(0, colon), UnicodeText::isHorizontalWhitespace).lowercase()
                if (name.isEmpty() || headers.containsKey(name)) continue
                headers[name] = UnicodeText.trim(line.substring(colon + 1), UnicodeText::isHorizontalWhitespace)
            }
            return headers
        }
    }
}

/**
 * A search answer or `ssdp:alive` announcement from a device on the local network. Its LOCATION is
 * always an `http` URL on the sender's own private IPv4 address.
 */
internal data class SsdpAdvertisement(
    val kind: Kind,
    /** ST of a search response, NT of an announcement. */
    val target: String,
    val uniqueServiceName: String?,
    val location: URI,
    val host: String,
    val port: Int,
    val server: String?,
    val maxAgeSeconds: Int?,
    val wakeup: Wakeup?,
    /** The TV name in LG's `DLNADeviceName.lge.com` header, URL-decoded. */
    val lgDeviceName: String?,
) {
    enum class Kind {
        SearchResponse,
        AliveNotification,
    }

    /** Roku's `WAKEUP` header: Wake-on-LAN details. */
    data class Wakeup(val macAddress: MacAddress?, val timeoutSeconds: Int?)

    /** The device UUID from the USN (`uuid:<uuid>::<type>`), lower-cased. */
    val deviceUuid: String? get() = HardwareId.uuidValue(uniqueServiceName)

    /** The serial number from a Roku USN (`uuid:roku:ecp:<serial>`). */
    val rokuSerial: String?
        get() {
            val usn = uniqueServiceName ?: return null
            if (usn.length < ROKU_USN_PREFIX.length || usn.substring(0, ROKU_USN_PREFIX.length).lowercase() != ROKU_USN_PREFIX) {
                return null
            }
            val serial = usn.substring(ROKU_USN_PREFIX.length)
            if (serial.length !in 1..32 || !serial.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }) return null
            return serial
        }

    private companion object {
        const val ROKU_USN_PREFIX = "uuid:roku:ecp:"
    }
}

internal object SsdpParser {
    /** A `200 OK` search response from [sender]; null for anything else or an invalid answer. */
    fun searchResponse(datagram: ByteArray, sender: String): SsdpAdvertisement? {
        val message = SsdpMessage.parse(datagram) ?: return null
        if (message.kind != SsdpMessage.Kind.Response(200)) return null
        val target = message.headers["st"]?.takeIf { it.isNotEmpty() } ?: return null
        return advertisement(message, SsdpAdvertisement.Kind.SearchResponse, target, sender)
    }

    /** A `NOTIFY` with `NTS: ssdp:alive` from [sender]; null for anything else. */
    fun aliveNotification(datagram: ByteArray, sender: String): SsdpAdvertisement? {
        val message = SsdpMessage.parse(datagram) ?: return null
        if (message.kind != SsdpMessage.Kind.Notify) return null
        if (message.headers["nts"]?.lowercase() != "ssdp:alive") return null
        val target = message.headers["nt"]?.takeIf { it.isNotEmpty() } ?: return null
        return advertisement(message, SsdpAdvertisement.Kind.AliveNotification, target, sender)
    }

    /** Either kind of advertisement. */
    fun advertisement(datagram: ByteArray, sender: String): SsdpAdvertisement? =
        searchResponse(datagram, sender) ?: aliveNotification(datagram, sender)

    private fun advertisement(
        message: SsdpMessage,
        kind: SsdpAdvertisement.Kind,
        target: String,
        sender: String,
    ): SsdpAdvertisement? {
        val headers = message.headers
        val location = headers["location"]?.let { LocalHttpLocation.parse(it, sender) } ?: return null
        return SsdpAdvertisement(
            kind = kind,
            target = target,
            uniqueServiceName = headers["usn"],
            location = location.url,
            host = location.host,
            port = location.port,
            server = DisplayText.clean(headers["server"], maximumLength = 200),
            maxAgeSeconds = headers["cache-control"]?.let(::maxAge),
            wakeup = headers["wakeup"]?.let(::wakeup),
            lgDeviceName = headers["dlnadevicename.lge.com"]?.let { DisplayText.clean(SwiftText.removingPercentEncoding(it)) },
        )
    }

    /** `max-age=1800`, or Samsung's `max-age:1800`, among other directives. */
    fun maxAge(cacheControl: String): Int? {
        val lowered = cacheControl.lowercase()
        val found = lowered.indexOf("max-age")
        if (found < 0) return null
        var index = found + "max-age".length
        while (index < lowered.length && lowered[index] == ' ') index += 1
        if (index >= lowered.length || (lowered[index] != '=' && lowered[index] != ':')) return null
        index += 1
        while (index < lowered.length && lowered[index] == ' ') index += 1
        val start = index
        while (index < lowered.length && lowered[index] in '0'..'9') index += 1
        if (index - start !in 1..7) return null
        return lowered.substring(start, index).toInt()
    }

    /** `MAC=02-1a-2b-3c-4d-5e;Timeout=10`. An invalid MAC address or timeout is left out. */
    fun wakeup(value: String): SsdpAdvertisement.Wakeup? {
        var mac: MacAddress? = null
        var timeout: Int? = null
        for (field in SwiftText.split(value, ';')) {
            val parts = SwiftText.split(field, '=', maxSplits = 1)
            if (parts.size != 2) continue
            val key = UnicodeText.trim(parts[0], UnicodeText::isHorizontalWhitespace).lowercase()
            val text = UnicodeText.trim(parts[1], UnicodeText::isHorizontalWhitespace)
            if (key == "mac" && mac == null) {
                mac = MacAddress.parse(text)
            } else if (key == "timeout" && timeout == null) {
                timeout = SwiftText.int(text)?.takeIf { it in 1..3600 }
            }
        }
        if (mac == null && timeout == null) return null
        return SsdpAdvertisement.Wakeup(mac, timeout)
    }
}

/**
 * An `http` URL whose host is a private IPv4 address equal to the sender's (an SSDP answer may only
 * point at the device that sent it), without user information.
 */
internal class LocalHttpLocation private constructor(val url: URI, val host: String, val port: Int) {
    companion object {
        fun parse(text: String, sender: String): LocalHttpLocation? {
            if (Utf8.length(text) > 512) return null
            val url = try {
                URI(text)
            } catch (error: URISyntaxException) {
                return null
            }
            if (url.scheme?.lowercase() != "http" || url.rawUserInfo != null) return null
            val address = url.host?.let(IPv4Host::parse) ?: return null
            if (!address.isLocalNetwork || IPv4Host.parse(sender) != address) return null
            val port = if (url.port == -1) 80 else url.port
            if (port !in 1..65_535) return null
            return LocalHttpLocation(url, address.toString(), port)
        }
    }
}
