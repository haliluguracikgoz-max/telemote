package app.telemote.approot

import app.telemote.core.DeviceCredentials
import app.telemote.core.SavedDevices
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import app.telemote.core.testing.FakeKillSwitches
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The TV side of the composition root. */
class TVServicesTest {
    @Test
    fun theShippingAppRegistersEveryBrandAndTheDemoTv() {
        assertEquals(
            listOf(TVProtocol.RokuEcp, TVProtocol.AndroidTvRemote, TVProtocol.SamsungTizen, TVProtocol.LgWebOs, TVProtocol.Demo),
            TVServices.ADAPTERS.map { it.tvProtocol },
        )
        assertEquals(TVServices.ADAPTERS.map { it.tvProtocol }.toSet(), TestTVs.PROTOCOLS)
    }

    @Test
    fun discoveryOffersTheBrandsThatAreNotSwitchedOff() = runTest {
        val services = TestTVs().services(backgroundScope, FakeKillSwitches())

        val offered = services.supportedProtocols { it == TVProtocol.LgWebOs }

        assertEquals(setOf(TVProtocol.RokuEcp, TVProtocol.AndroidTvRemote, TVProtocol.SamsungTizen), offered)
        assertTrue(services.isDemoAvailable)
    }

    @Test
    fun removingEverythingForgetsTheSavedTvsAndTheirSecrets() = runTest {
        val tv = TVDevice(tvProtocol = TVProtocol.SamsungTizen, name = "Living room", host = "192.168.1.20")
        val tvs = TestTVs(saved = SavedDevices(listOf(tv), lastUsedId = tv.id))
        tvs.credentials.setCredentials(DeviceCredentials(token = "secret"), tv.id)
        val services = tvs.services(backgroundScope, FakeKillSwitches())
        services.devices.load()

        services.removeAll()

        assertTrue(services.devices.saved.value.devices.isEmpty())
        assertNull(services.devices.saved.value.lastUsed)
        assertNull(tvs.credentials.credentials(tv.id))
        assertEquals(1, tvs.secretRemovals)
    }
}
