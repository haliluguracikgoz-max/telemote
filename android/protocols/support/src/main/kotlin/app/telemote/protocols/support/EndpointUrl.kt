// Ported from ios/Packages/Protocols/Sources/ProtocolSupport/EndpointURL.swift.
package app.telemote.protocols.support

import app.telemote.transport.HostAddress
import java.net.URI
import java.net.URISyntaxException

/**
 * Builds URLs for a TV from `TVDevice.host`, which may be an IPv4 literal, an IPv6 literal
 * (possibly with a zone such as `%wlan0`, possibly bracketed) or a host name.
 */
object EndpointUrl {
    private const val MAXIMUM_PORT = 65_535
    private const val MAXIMUM_HOST_LENGTH = 253
    private const val HEX = "0123456789ABCDEF"

    /**
     * `scheme://host:port/path?query`, with IPv6 literals bracketed and their zone escaped. Null when
     * the parts cannot form a valid URL, for example a host containing `/` or `@`. The [query] pairs
     * are percent-encoded; a null value writes the name alone.
     */
    fun make(
        scheme: String,
        host: String,
        port: Int? = null,
        path: String = "",
        query: List<Pair<String, String?>> = emptyList(),
    ): URI? {
        if (!isValidScheme(scheme) || !(path.isEmpty() || path.startsWith("/"))) return null
        val authority = authority(host, port) ?: return null
        val text = buildString {
            append(scheme).append("://").append(authority)
            appendEncoded(path, PATH_ALLOWED)
            query.forEachIndexed { index, (name, value) ->
                append(if (index == 0) '?' else '&')
                appendEncoded(name, QUERY_NAME_ALLOWED)
                if (value != null) {
                    append('=')
                    appendEncoded(value, QUERY_VALUE_ALLOWED)
                }
            }
        }
        val uri = try {
            URI(text)
        } catch (_: URISyntaxException) {
            return null
        }
        // java.net.URI keeps a host it cannot read as a "registry" authority with no host or port.
        return uri.takeIf { it.host != null }
    }

    /**
     * The URL authority for [host] and [port]: `192.168.1.20:8002`, `[fe80::1%25wlan0]:8002`,
     * `tv.local`. Null for an invalid host or a port outside 1..65535.
     */
    fun authority(host: String, port: Int?): String? {
        if (port != null && port !in 1..MAXIMUM_PORT) return null
        val formattedHost = formatHost(host) ?: return null
        return if (port == null) formattedHost else "$formattedHost:$port"
    }

    private fun formatHost(host: String): String? {
        var text = host
        if (text.startsWith("[") && text.endsWith("]") && text.length >= 2) {
            text = text.substring(1, text.length - 1)
        }
        if (text.isEmpty() || text.toByteArray(Charsets.UTF_8).size > MAXIMUM_HOST_LENGTH) return null
        if (!text.contains(':')) {
            return text.takeIf { it.all(::isHostNameCharacter) }
        }
        // IPv6 literal, optionally with a zone (RFC 6874: the "%" is written "%25").
        val percent = text.indexOf('%')
        val address = if (percent < 0) text else text.substring(0, percent)
        if (HostAddress.ipv6Bytes(address) == null) return null
        if (percent < 0) return "[$address]"
        var zone = text.substring(percent + 1)
        if (zone.startsWith("25")) {
            zone = zone.substring(2) // already escaped
        }
        if (zone.isEmpty() || !zone.all(::isZoneCharacter)) return null
        return "[$address%25$zone]"
    }

    private fun isValidScheme(scheme: String): Boolean {
        val first = scheme.firstOrNull() ?: return false
        return isAsciiLetter(first) && scheme.all { isAsciiLetter(it) || it in '0'..'9' || it in "+-." }
    }

    private fun isAsciiLetter(char: Char): Boolean = char in 'a'..'z' || char in 'A'..'Z'

    private fun isHostNameCharacter(char: Char): Boolean = isAsciiLetter(char) || char in '0'..'9' || char in "-."

    private fun isZoneCharacter(char: Char): Boolean = isAsciiLetter(char) || char in '0'..'9' || char in "-._~"

    private fun isUnreserved(char: Char): Boolean = isAsciiLetter(char) || char in '0'..'9' || char in "-._~"

    /** Characters a path keeps as they are (RFC 3986 `pchar` and `/`). */
    private const val PATH_ALLOWED = "!$&'()*+,;=:@/"

    /** Query characters kept in a name; `&`, `=`, `+` and `#` are escaped. */
    private const val QUERY_NAME_ALLOWED = "!$'()*,;:@/?"

    /** Query characters kept in a value; `=` stays, as in base64 padding. */
    private const val QUERY_VALUE_ALLOWED = "!$'()*,;:@/?="

    private fun StringBuilder.appendEncoded(text: String, allowed: String) {
        for (byte in text.toByteArray(Charsets.UTF_8)) {
            val char = (byte.toInt() and 0xFF).toChar()
            if (byte >= 0 && (isUnreserved(char) || char in allowed)) {
                append(char)
            } else {
                val value = byte.toInt() and 0xFF
                append('%').append(HEX[value ushr 4]).append(HEX[value and 0x0F])
            }
        }
    }
}
