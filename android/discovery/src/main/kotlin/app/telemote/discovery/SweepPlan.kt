// Ported from ios/Packages/Discovery/Sources/Discovery/Probe/SweepPlan.swift.
package app.telemote.discovery

import kotlin.random.Random

/**
 * The order in which a sweep asks the hosts of a subnet (issue #28).
 *
 * A connection to an address that the phone does not know yet costs broadcasts. Home routers hand
 * broadcasts on to their Wi-Fi devices slowly, and some get lost. So a sweep asks one host after the
 * other, and its order decides how soon a TV is listed: the likely addresses come first.
 *
 * iOS asks every host at least twice in one sweep. Here each host has one turn, because Android
 * repeats its broadcast twice by itself ([LocalNetworkDiscovery.Configuration.sweepHostInterval]).
 */
internal object SweepPlan {
    /** How many hosts count as likely. */
    const val LIKELY_COUNT = 64

    /**
     * The hosts of [nearest] (nearest to [ownAddress] first), the likely ones first. These are, by
     * turns, the lowest addresses of the own /24, where many routers start to hand out addresses, and
     * the nearest ones.
     */
    fun likelyFirst(nearest: List<String>, ownAddress: String): List<String> {
        val own = IPv4Host.parse(ownAddress) ?: return nearest
        val lowest = nearest.mapNotNull(IPv4Host::parse).filter { (it.value shr 8) == (own.value shr 8) }.sorted()
        return byTurns(lowest.map { it.toString() }, nearest).distinct()
    }

    /**
     * The hosts that one sweep asks, one after the other. [hosts] are in the order of [likelyFirst],
     * which the first sweep of a network keeps. Every later one has another order, the likely hosts
     * first again, so that no host is always the unlucky one.
     */
    fun turns(hosts: List<String>, isFirstSweep: Boolean, random: Random): List<String> {
        if (isFirstSweep) return hosts
        return hosts.take(LIKELY_COUNT).shuffled(random) + hosts.drop(LIKELY_COUNT).shuffled(random)
    }

    /** The hosts of both lists by turns, from [first] first, then the rest of the longer one. */
    private fun byTurns(first: List<String>, second: List<String>): List<String> = buildList {
        for (index in 0 until maxOf(first.size, second.size)) {
            first.getOrNull(index)?.let(::add)
            second.getOrNull(index)?.let(::add)
        }
    }
}
