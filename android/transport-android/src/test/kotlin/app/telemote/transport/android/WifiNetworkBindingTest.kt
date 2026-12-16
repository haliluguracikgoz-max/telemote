package app.telemote.transport.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import app.telemote.transport.DatagramSocketSender
import app.telemote.transport.Ipv4InterfaceAddress
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetwork

@RunWith(RobolectricTestRunner::class)
class WifiNetworkBindingTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val connectivity = shadowOf(context.getSystemService(ConnectivityManager::class.java))
    private val wifi: Network = ShadowNetwork.newInstance(101)
    private val ethernet: Network = ShadowNetwork.newInstance(102)

    private val callback: ConnectivityManager.NetworkCallback get() = connectivity.networkCallbacks.single()

    @Test
    fun socketsFollowTheLocalNetwork() {
        WifiNetworkBinding(context).use { binding ->
            Socket().use { socket ->
                binding.bind(socket) // no local network yet: the system routes it
                assertFalse(shadowOf(wifi).isSocketBound(socket))
            }
            callback.onAvailable(wifi)
            assertEquals(wifi, binding.network)
            Socket().use { socket ->
                binding.bind(socket)
                assertTrue(shadowOf(wifi).isSocketBound(socket))
            }
            DatagramSocket().use { socket ->
                binding.bind(socket)
                assertTrue(shadowOf(wifi).isSocketBound(socket))
            }
            // A second local network: the one connected last wins, and the first is back once it goes.
            callback.onAvailable(ethernet)
            assertEquals(ethernet, binding.network)
            callback.onAvailable(wifi)
            assertEquals(wifi, binding.network)
            callback.onLost(wifi)
            assertEquals(ethernet, binding.network)
            callback.onLost(ethernet)
            assertNull(binding.network)
        }
        assertTrue(connectivity.networkCallbacks.isEmpty())
    }

    /** Wi-Fi and Ethernet only: never mobile data, and never a VPN. */
    @Test
    fun onlyLocalNetworksAreFollowed() {
        val request = WifiNetworkBinding.LOCAL_NETWORKS
        assertTrue(request.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        assertTrue(request.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        assertFalse(request.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
        assertTrue(request.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
    }

    @Test
    fun subnetsComeFromTheLocalNetwork() {
        WifiNetworkBinding(context).use { binding ->
            val properties = LinkProperties().apply {
                setLinkAddresses(listOf(link("192.168.1.5", 24), link("fe80::1c2d:3e4f", 64), link("10.0.0.2", 8), link("100.64.0.9", 32)))
            }
            connectivity.setLinkProperties(wifi, properties)
            assertEquals(emptyList<Ipv4InterfaceAddress>(), binding.ipv4())
            callback.onAvailable(wifi)
            val expected = listOf(
                Ipv4InterfaceAddress(0xC0A8_0105.toInt(), 0xFFFF_FF00.toInt()),
                Ipv4InterfaceAddress(0x0A00_0002, 0xFF00_0000.toInt()),
                Ipv4InterfaceAddress(0x6440_0009, -1),
            )
            assertEquals(expected, binding.ipv4())
            val sender = DatagramSocketSender(directedBroadcastAllowed = true, sockets = binding, interfaces = binding)
            assertEquals("192.168.1.255", sender.directedBroadcastAddress("192.168.1.20"))
            assertEquals("10.255.255.255", sender.directedBroadcastAddress("10.1.2.3"))
            assertNull(sender.directedBroadcastAddress("172.16.0.5"))
            callback.onLost(wifi)
            assertEquals(emptyList<Ipv4InterfaceAddress>(), binding.ipv4())
        }
    }

    @Test
    fun withoutConnectivityTheSystemRoutes() {
        WifiNetworkBinding(connectivity = null).use { binding ->
            Socket().use { binding.bind(it) }
            DatagramSocket().use { binding.bind(it) }
            assertNull(binding.network)
            assertEquals(emptyList<Ipv4InterfaceAddress>(), binding.ipv4())
        }
    }

    /** A link address; its constructors are not in the public SDK. */
    private fun link(address: String, prefix: Int): LinkAddress =
        LinkAddress::class.java.getConstructor(InetAddress::class.java, Integer.TYPE).newInstance(InetAddress.getByName(address), prefix)
}
