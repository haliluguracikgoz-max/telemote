// Ported from ios/Packages/Protocols/Tests/SamsungTizenTests/SamsungReinstallTests.swift.
package app.telemote.protocols.samsung

import app.telemote.core.ConnectionState
import app.telemote.core.DeviceId
import app.telemote.core.DeviceRepository
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.InMemoryDeviceIdentityIndex
import app.telemote.core.InMemoryDeviceStore
import app.telemote.core.MacAddress
import app.telemote.core.PairingPrompt
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.protocols.samsung.SamsungTestTv.Companion.CERTIFICATE
import app.telemote.protocols.samsung.SamsungTestTv.Companion.HOST
import app.telemote.protocols.samsung.SamsungTestTv.Companion.TOKEN
import app.telemote.protocols.samsung.SamsungTizenTest.Companion.INFO_2020
import app.telemote.transport.ServerTrust
import app.telemote.transport.WebSocketMessage
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

/**
 * Pair once across a reinstall (#29, docs/protocols/samsung.md §4.2). A reinstall erases the saved
 * TVs but keeps the Keystore. Discovery then finds the TV under a new id, and nothing is stored under
 * that id (#28). The identity the repository kept leads back to the old id. Under that id the
 * adapter finds the token and the pinned certificate, so the TV is not asked again.
 */
class SamsungReinstallTest {
    /** The Keystore, which a reinstall keeps: the TVs' secrets and the identities of the saved TVs. */
    private val keystore = InMemoryCredentialStore()
    private val identities = InMemoryDeviceIdentityIndex()

    @ParameterizedTest
    @MethodSource("tokenYears")
    fun aReaddedTvConnectsWithItsTokenAndAsksNothing(year: SamsungModelYear) = runTest {
        val pairedId = pairInFirstInstallation(year)
        val stored = keystore.credentials(pairedId)
        assertEquals(TOKEN, stored?.token)

        // After the reinstall, discovery finds the TV under a new id with nothing stored (#28).
        val foundAgain = discovered(year.info)
        assertNull(keystore.credentials(foundAgain.id))
        val remembered = installApp().rememberedId(foundAgain)
        assertEquals(pairedId, remembered)

        // The app adds the TV under its old id (#29). The adapter sends the token and holds the TV
        // to the certificate it showed when it was paired.
        val readded = foundAgain.copy(id = assertNotNull(remembered))
        val tv = SamsungTestTv(this, year.info, readded, keystore)
        try {
            tv.connectPaired(year.handshake, tv.pairing)
            assertEquals(ConnectionState.Connected, tv.controller.state.value.connection)
            val withToken = ChannelUrl.SECURE + "&token=" + TOKEN
            assertEquals(listOf(withToken), tv.connector.requests.map { it.url.toString() })
            val request = assertNotNull(tv.connector.requests.firstOrNull())
            assertEquals(ServerTrust.TrustOnFirstUse(CERTIFICATE.sha256), request.trust)
            assertTrue(tv.pairing.prompts.isEmpty())
            assertEquals(stored, tv.storedCredentials())
        } finally {
            tv.close()
        }
    }

    /**
     * A set may report another MAC address after it moves between Wi-Fi and Ethernet (§12 item 6).
     * Its UUID alone still leads back.
     */
    @Test
    fun anotherMacAddressStillLeadsBack() = runTest {
        val year = assertNotNull(tokenYears().firstOrNull { it.info == INFO_2020 })
        val pairedId = pairInFirstInstallation(year)

        val foundAgain = discovered(year.info).copy(macAddress = MacAddress.parse("02:00:00:65:43:21"))
        assertEquals(pairedId, installApp().rememberedId(foundAgain))
    }

    /**
     * The first installation: discovery finds the TV and the user chooses Allow on the TV. The app
     * then saves the TV, followed by what the TV reported about itself (the pairing flow, then the
     * session's refresh). Returns the TV's id.
     */
    private suspend fun TestScope.pairInFirstInstallation(year: SamsungModelYear): DeviceId {
        val tv = SamsungTestTv(this, year.info, discovered(year.info), keystore)
        try {
            val controller = tv.controller
            val pairing = tv.pairing
            val connect = SamsungFixtures.tvFrame("ws-connect-token-new", "ms.channel.connect")
            val task = tv.start { controller.connect(pairing) }
            val socket = tv.socket()
            tv.advance(SamsungTiming.PROMPT_SHOWN)
            tv.waitForConnection(ConnectionState.Pairing(PairingPrompt.AcceptOnTV))
            socket.receive(WebSocketMessage.Text(connect))
            task.finish()
            assertEquals(listOf<PairingPrompt>(PairingPrompt.AcceptOnTV), pairing.prompts)

            val repository = installApp()
            val saved = repository.save(controller.device)
            val reported = assertNotNull(controller.refreshedDevice())
            repository.refresh(reported)
            // The app is deleted, and its connection ends with it.
            controller.disconnect()
            return saved.id
        } finally {
            tv.close()
        }
    }

    /** A new installation of the app: an empty TV list, and the Keystore as it was. */
    private fun installApp(): DeviceRepository =
        DeviceRepository(store = InMemoryDeviceStore(), credentials = keystore, identities = identities)

    companion object {
        /** Every year that keeps a token for port 8002. 2016 sets pair by name on port 8001 and keep no secret (§4.1). */
        @JvmStatic
        fun tokenYears(): List<SamsungModelYear> = SamsungSourceKeyTest.YEARS.filter { it.credentials.token != null }

        /**
         * The TV as discovery reports it from the device info in fixture [info], under a new id.
         * Discovery records `device.id` (`uuid:<UUID>`) lower-cased as a hardware id, along with the
         * Wi-Fi MAC address.
         */
        fun discovered(info: String): TVDevice {
            val device = SamsungFixtures.load(info)["exchanges"]?.get(0)?.get("response")?.get("json")?.get("device")
            val uuid = device?.get("id")?.stringValue
            val mac = device?.get("wifiMac")?.stringValue?.let(MacAddress::parse)
            if (uuid == null || !uuid.startsWith("uuid:") || mac == null) fail("No uuid or Wi-Fi MAC address in $info")
            return TVDevice(
                tvProtocol = TVProtocol.SamsungTizen,
                name = "Test TV",
                host = HOST,
                macAddress = mac,
                hardwareIds = setOf(uuid.lowercase()),
            )
        }
    }
}
