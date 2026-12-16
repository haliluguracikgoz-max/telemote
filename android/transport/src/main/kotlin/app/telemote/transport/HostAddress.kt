// CEO contract (ADR 0005), ported from ios/Packages/Transport/Sources/Transport/HostAddress.swift.
// Propose changes through the CEO session.
package app.telemote.transport

import app.telemote.core.Bytes

/** IP literal parsing and the address ranges where trust on first use (TOFU) is allowed. */
object HostAddress {
    /**
     * The four octets (0..255) of a dotted-quad IPv4 literal. Each octet is 1 to 3 ASCII decimal
     * digits: no sign, no whitespace, no `0x`, and no leading zero (some parsers read that as octal).
     */
    fun ipv4Octets(host: String): List<Int>? {
        val parts = host.split(".")
        if (parts.size != 4) return null
        val octets = ArrayList<Int>(4)
        for (part in parts) {
            if (part.length !in 1..3 || !part.all { it in '0'..'9' }) return null
            if (part != "0" && part.startsWith("0")) return null
            val value = part.toInt()
            if (value > 255) return null
            octets.add(value)
        }
        return octets
    }

    /**
     * The 16 bytes (0..255) of an IPv6 literal. Accepts `::` compression, an IPv4 tail (octets as in
     * [ipv4Octets]), brackets and a zone id. Each group is 1 to 4 ASCII hex digits: no sign, no
     * whitespace, no `0x`. A zone id is an interface name (`fe80::1%wlan0`: an ASCII letter, then
     * ASCII letters, digits, `.`, `_` or `-`) or an interface index (`fe80::1%4`: decimal digits
     * only), at most 32 characters.
     */
    fun ipv6Bytes(host: String): List<Int>? {
        var text = host
        if (text.length >= 2 && text.startsWith("[") && text.endsWith("]")) {
            text = text.substring(1, text.length - 1)
        }
        val percent = text.indexOf('%')
        if (percent >= 0) {
            if (!isZone(text.substring(percent + 1))) return null
            text = text.substring(0, percent)
        }
        if (!text.contains(':')) return null
        val halves = text.split("::")
        return when (halves.size) {
            1 -> groups(halves[0], allowIPv4Tail = true)?.takeIf { it.size == 16 }
            2 -> {
                val head = groups(halves[0], allowIPv4Tail = false) ?: return null
                val tail = groups(halves[1], allowIPv4Tail = true) ?: return null
                if (head.size + tail.size > 14) return null
                head + List(16 - head.size - tail.size) { 0 } + tail
            }
            else -> null
        }
    }

    /**
     * True for IP literals in RFC 1918, loopback, IPv4 link-local (169.254/16), IPv6 link-local
     * (fe80::/10) and unique-local (fc00::/7) ranges. Host names are never private here: TOFU needs
     * an address we can reason about.
     */
    fun isPrivateLiteral(host: String): Boolean {
        ipv4Octets(host)?.let { return isPrivateIPv4(it) }
        val bytes = ipv6Bytes(host) ?: return false
        if (bytes == List(15) { 0 } + 1) return true // ::1
        if (bytes[0] == 0xFE && (bytes[1] and 0xC0) == 0x80) return true // fe80::/10
        if ((bytes[0] and 0xFE) == 0xFC) return true // fc00::/7
        if (bytes.subList(0, 10).all { it == 0 } && bytes[10] == 0xFF && bytes[11] == 0xFF) {
            return isPrivateIPv4(bytes.subList(12, 16)) // ::ffff:a.b.c.d
        }
        return false
    }

    private fun isPrivateIPv4(octets: List<Int>): Boolean {
        val first = octets[0]
        val second = octets[1]
        return when {
            first == 10 || first == 127 -> true
            first == 192 && second == 168 -> true
            first == 169 && second == 254 -> true
            first == 172 -> (second and 0xF0) == 16
            else -> false
        }
    }

    /** An interface name (`wlan0`) or an interface index (`4`), as [ipv6Bytes] describes. */
    private fun isZone(zone: String): Boolean {
        if (zone.isEmpty() || zone.length > 32 || !zone.all { it.code < 128 }) return false
        val first = zone[0]
        if (first in '0'..'9') return zone.all { it in '0'..'9' }
        return first.isAsciiLetter() && zone.all { it.isAsciiLetter() || it in '0'..'9' || it in "._-" }
    }

    private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

    private fun Char.isAsciiHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private fun groups(text: String, allowIPv4Tail: Boolean): List<Int>? {
        if (text.isEmpty()) return emptyList()
        val pieces = text.split(":")
        val bytes = ArrayList<Int>(16)
        for ((index, piece) in pieces.withIndex()) {
            if (allowIPv4Tail && index == pieces.lastIndex && piece.contains('.')) {
                bytes += ipv4Octets(piece) ?: return null
            } else {
                if (piece.length !in 1..4 || !piece.all { it.isAsciiHexDigit() }) return null
                val value = piece.toInt(16)
                bytes += value ushr 8
                bytes += value and 0xFF
            }
        }
        return bytes
    }
}

/** How a TLS connection decides to trust the server. */
sealed interface ServerTrust {
    /** Normal system validation (public hosts such as the backend). */
    data object System : ServerTrust

    /**
     * Trust on first use for a TV's self-signed certificate. Only for private IP literals. With no
     * pin yet, the first certificate is accepted and reported for pinning.
     */
    data class TrustOnFirstUse(val pinnedSha256: Bytes?) : ServerTrust

    /** Decides whether to trust [presentedSha256] from [host] under this policy. */
    fun evaluate(host: String, presentedSha256: Bytes): TrustDecision = when (this) {
        System -> TrustDecision.Trust
        is TrustOnFirstUse -> when {
            !HostAddress.isPrivateLiteral(host) -> TrustDecision.Reject(TofuFailure.UntrustedHost)
            pinnedSha256 == null -> TrustDecision.TrustAndPin(presentedSha256)
            pinnedSha256 == presentedSha256 -> TrustDecision.Trust
            else -> TrustDecision.Reject(TofuFailure.CertificateChanged)
        }
    }
}

/** The server certificate seen during a TLS handshake. */
data class PeerCertificate(
    /** DER-encoded X.509 certificate. */
    val der: Bytes,
    /** SHA-256 of [der]: the value pinned in `DeviceCredentials`. */
    val sha256: Bytes,
)

/** The outcome of a TOFU check, decided before any application data is sent. */
sealed interface TrustDecision {
    /** The certificate matches the pin, or system validation applies. */
    data object Trust : TrustDecision

    /** First connection: trust this certificate and pin its fingerprint once pairing succeeds. */
    data class TrustAndPin(val sha256: Bytes) : TrustDecision

    data class Reject(val failure: TofuFailure) : TrustDecision
}

/** Why a TOFU check failed. */
enum class TofuFailure {
    /** TOFU was requested for a public address or a host name. */
    UntrustedHost,

    /** The TV presented a different certificate than the pinned one. */
    CertificateChanged,
}
