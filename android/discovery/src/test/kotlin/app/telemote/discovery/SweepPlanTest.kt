// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/SweepPlanTests.swift. Here every host has one
// turn in a sweep, not two or three (README, "Differences from iOS").
package app.telemote.discovery

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The order in which a sweep asks the hosts of a subnet (issue #28). */
class SweepPlanTest {
    /** The lowest addresses, where many routers start, and the nearest ones take turns. */
    @Test
    fun theLikelyAddressesComeFirst() {
        val hosts = hosts("192.168.1.50")
        val likeliest = listOf(
            "192.168.1.1", "192.168.1.49", "192.168.1.2", "192.168.1.51",
            "192.168.1.3", "192.168.1.48", "192.168.1.4", "192.168.1.52",
        )
        assertEquals(likeliest, hosts.take(8))
        assertEquals(253, hosts.size)
        assertEquals(253, hosts.toSet().size)
    }

    /** On a wider subnet the lowest addresses are those of the phone's own /24, and nobody is left out. */
    @Test
    fun aWideSubnetStartsWithThePhonesOwnAddresses() {
        val hosts = hosts("10.0.1.50", netmask = "255.255.252.0")
        assertEquals(listOf("10.0.1.0", "10.0.1.49", "10.0.1.1", "10.0.1.51"), hosts.take(4))
        assertEquals(1_021, hosts.size)
        assertEquals(1_021, hosts.toSet().size)
    }

    /** The first sweep of a network keeps that order. Android repeats each request by itself. */
    @Test
    fun theFirstSweepAsksEverybodyOnce() {
        val hosts = hosts("192.168.1.50")
        assertEquals(hosts, SweepPlan.turns(hosts, isFirstSweep = true, random = Random(1)))
    }

    /** Every later sweep asks in another order, the likely hosts first again. */
    @Test
    fun noTwoLaterSweepsAreTheSame() {
        val hosts = hosts("192.168.1.50")
        val sweeps = listOf(1, 2).map { SweepPlan.turns(hosts, isFirstSweep = false, random = Random(it)) }
        assertNotEquals(sweeps[0], sweeps[1])
        for (sweep in sweeps) {
            assertNotEquals(hosts, sweep)
            assertEquals(hosts.size, sweep.size)
            assertEquals(hosts.toSet(), sweep.toSet())
            assertEquals(hosts.take(SweepPlan.LIKELY_COUNT).toSet(), sweep.take(SweepPlan.LIKELY_COUNT).toSet())
        }
    }

    /** Every host of a small subnet is likely. A phone alone on its network asks nobody. */
    @Test
    fun aSmallSubnetIsAskedWhole() {
        val hosts = hosts("192.168.1.10", netmask = "255.255.255.240")
        assertEquals(13, hosts.size)
        for (isFirstSweep in listOf(true, false)) {
            assertEquals(hosts.toSet(), SweepPlan.turns(hosts, isFirstSweep, Random(1)).toSet())
            assertTrue(SweepPlan.turns(emptyList(), isFirstSweep, Random(1)).isEmpty())
        }
    }

    private companion object {
        /** The hosts around [address], the likely ones first. */
        fun hosts(address: String, netmask: String = "255.255.255.0"): List<String> {
            val nearest = SubnetPlanner.sweepHosts(NetworkInterface(name = "wlan0", address = address, netmask = netmask))
            return SweepPlan.likelyFirst(nearest, address)
        }
    }
}
