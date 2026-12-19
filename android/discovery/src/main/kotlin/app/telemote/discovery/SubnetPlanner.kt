// Ported from ios/Packages/Discovery/Sources/Discovery/Probe/SubnetPlanner.swift.
package app.telemote.discovery

/** Picks the local interface to scan and the hosts of its subnet. */
internal object SubnetPlanner {
    /**
     * Interface name prefixes of Wi-Fi and Ethernet: `wlan*` and `eth*` on Android, `en*` on Apple
     * platforms and some Linux systems. Cellular (`rmnet*`, `ccmni*`, `pdp_ip*`), VPN (`tun*`,
     * `utun*`, `ipsec*`) and peer-to-peer (`p2p*`, `awdl*`) interfaces are never scanned.
     */
    private val LOCAL_PREFIXES = listOf("en", "eth", "wl")

    /** Wi-Fi on Android, then Wi-Fi on Apple platforms: preferred over any other local interface. */
    private val PREFERRED_NAMES = listOf("wlan0", "en0")

    /**
     * The widest subnet swept: a /22 (1,022 hosts). Most home networks are a /24, but some routers
     * and mesh systems hand out a /23 or a /22.
     */
    const val WIDEST_PREFIX_LENGTH = 22
    private const val WIDEST_MASK = 0xFFFF_FC00L
    private const val ALL_BITS = 0xFFFF_FFFFL

    /**
     * The interface to scan: up, not loopback, a private IPv4 address and a valid netmask, a Wi-Fi
     * or Ethernet name; `wlan0` (Wi-Fi on Android) first.
     */
    fun preferredInterface(interfaces: List<NetworkInterface>): NetworkInterface? {
        val candidates = interfaces.filter { candidate ->
            val address = IPv4Host.parse(candidate.address)
            val name = candidate.name.lowercase()
            candidate.isUp && !candidate.isLoopback && address != null && address.isLocalNetwork &&
                IPv4Host.parse(candidate.netmask) != null && LOCAL_PREFIXES.any { name.startsWith(it) }
        }
        return PREFERRED_NAMES.firstNotNullOfOrNull { name -> candidates.firstOrNull { it.name == name } }
            ?: candidates.firstOrNull()
    }

    /**
     * The hosts to sweep around [networkInterface]: its subnet, narrowed to the /22 that holds its
     * address when the subnet is larger, without the network, broadcast and own addresses, at most
     * [limit], nearest to the own address first.
     */
    fun sweepHosts(networkInterface: NetworkInterface, limit: Int = 1_022): List<String> {
        val address = IPv4Host.parse(networkInterface.address) ?: return emptyList()
        val mask = IPv4Host.parse(networkInterface.netmask) ?: return emptyList()
        val inverted = mask.value.inv() and ALL_BITS
        val isContiguous = inverted and (inverted + 1) == 0L
        val prefixLength = if (isContiguous) java.lang.Long.bitCount(mask.value) else 0
        // A /31 or /32 has no other hosts; a larger subnet than a /22 is narrowed to its /22.
        if (prefixLength > 30) return emptyList()
        val effectiveMask = if (prefixLength >= WIDEST_PREFIX_LENGTH) mask.value else WIDEST_MASK
        val network = address.value and effectiveMask
        val broadcast = network or (effectiveMask.inv() and ALL_BITS)
        val hosts = ArrayList<Long>()
        for (value in (network + 1) until broadcast) {
            if (value != address.value) hosts.add(value)
        }
        hosts.sortWith(compareBy<Long>({ distance(it, address.value) }, { it }))
        return hosts.take(maxOf(limit, 0)).map { IPv4Host(it).toString() }
    }

    /** Whether [host] is on the private subnet of [networkInterface], so that no router is needed to reach it. */
    fun isOnSubnet(host: IPv4Host?, networkInterface: NetworkInterface): Boolean {
        val address = IPv4Host.parse(networkInterface.address)
        val mask = IPv4Host.parse(networkInterface.netmask)
        if (host == null || address == null || mask == null) return false
        return networkInterface.isUp && address.isLocalNetwork && (host.value and mask.value) == (address.value and mask.value)
    }

    private fun distance(host: Long, origin: Long): Long = if (host > origin) host - origin else origin - host
}
