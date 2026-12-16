// Ported from ios/Packages/Discovery/Sources/Discovery/Support/IPv4Host.swift.
package app.telemote.discovery

import app.telemote.transport.HostAddress

/**
 * An IPv4 address as a 32-bit value (the first octet in the high byte), for subnet arithmetic and
 * address checks.
 */
internal data class IPv4Host(val value: Long) : Comparable<IPv4Host> {
    val octets: List<Int>
        get() = listOf(
            ((value shr 24) and 0xFF).toInt(),
            ((value shr 16) and 0xFF).toInt(),
            ((value shr 8) and 0xFF).toInt(),
            (value and 0xFF).toInt(),
        )

    /** RFC 1918: 10/8, 172.16/12 and 192.168/16. */
    val isPrivate: Boolean
        get() {
            val first = value shr 24
            val second = (value shr 16) and 0xFF
            return first == 10L || (first == 172L && second in 16L..31L) || (first == 192L && second == 168L)
        }

    /** 169.254/16. */
    val isLinkLocal: Boolean get() = (value shr 16) == 0xA9FEL

    val isLoopback: Boolean get() = (value shr 24) == 127L

    /** Where a TV on the user's network can be: a private or link-local address. */
    val isLocalNetwork: Boolean get() = isPrivate || isLinkLocal

    override fun compareTo(other: IPv4Host): Int = value.compareTo(other.value)

    /** The dotted quad. */
    override fun toString(): String = octets.joinToString(".")

    companion object {
        const val MAXIMUM_VALUE = 0xFFFF_FFFFL

        /** A dotted-quad literal without leading zeros ([HostAddress.ipv4Octets]). */
        fun parse(text: String): IPv4Host? = HostAddress.ipv4Octets(text)?.let(::of)

        /** Four octets in 0..255, else null. */
        fun of(octets: List<Int>): IPv4Host? {
            if (octets.size != 4) return null
            var value = 0L
            for (octet in octets) {
                if (octet !in 0..255) return null
                value = (value shl 8) or octet.toLong()
            }
            return IPv4Host(value)
        }

        /** A value in 0..2^32-1, else null. */
        fun of(value: Long): IPv4Host? = if (value in 0L..MAXIMUM_VALUE) IPv4Host(value) else null
    }
}
