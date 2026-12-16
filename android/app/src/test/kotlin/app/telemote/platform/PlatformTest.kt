package app.telemote.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ports of the iOS `PlatformTests` (client name) and `NetworkPathSummaryTests`. */
class PlatformTest {
    // Client name

    @Test
    fun theClientNameIsTheAppAndTheModel() {
        assertEquals("Telemote (Pixel 9)", ClientName.make("Telemote", "Pixel 9"))
    }

    @Test
    fun theClientNameStaysPrintableAscii() {
        assertEquals("Telemote (Galaxy S26)", ClientName.make("Telemote", "Galaxy S26™"))
        assertEquals("Telemote (A B)", ClientName.make(" Telemote ", "A   B\n"))
        assertEquals("Telemote", ClientName.make("Telemote", "موبايل"))
        assertEquals("Pixel", ClientName.make("", "Pixel"))
        assertEquals("", ClientName.make("", ""))
    }

    @Test
    fun aLongClientNameIsCut() {
        val name = ClientName.make("Telemote", "X".repeat(80))
        assertEquals(ClientName.MAXIMUM_LENGTH, name.length)
        assertTrue(name.startsWith("Telemote (XXX"))
    }

    // Network changes

    private val wifi = NetworkPathSummary(isSatisfied = true, networkInterface = "wifi:wlan0", gateways = listOf("192.168.1.1"))
    private val otherWifi = wifi.copy(gateways = listOf("10.0.0.1"))
    private val cellular = NetworkPathSummary(isSatisfied = true, networkInterface = "cellular:rmnet0", gateways = listOf("100.64.0.1"))

    @Test
    fun theFirstUpdateOnlyDescribesTheNetwork() {
        assertFalse(NetworkPathSummary.isWorthRetrying(null, wifi))
    }

    @Test
    fun aReturningNetworkIsWorthATry() {
        assertTrue(NetworkPathSummary.isWorthRetrying(NetworkPathSummary.NONE, wifi))
    }

    @Test
    fun aLostNetworkLeavesNothingToTry() {
        assertFalse(NetworkPathSummary.isWorthRetrying(wifi, NetworkPathSummary.NONE))
    }

    @Test
    fun anotherNetworkOrInterfaceIsWorthATry() {
        assertTrue(NetworkPathSummary.isWorthRetrying(wifi, otherWifi))
        assertTrue(NetworkPathSummary.isWorthRetrying(wifi, cellular))
    }

    @Test
    fun theSameNetworkIsNot() {
        assertFalse(NetworkPathSummary.isWorthRetrying(wifi, wifi.copy()))
    }

    @Test
    fun theDescriptionLeavesOutAddresses() {
        assertFalse(wifi.toString().contains("192.168"))
        assertFalse(wifi.toString().contains("wlan0"))
    }
}
