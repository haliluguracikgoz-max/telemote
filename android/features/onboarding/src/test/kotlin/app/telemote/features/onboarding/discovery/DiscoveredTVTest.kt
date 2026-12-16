package app.telemote.features.onboarding.discovery

import app.telemote.core.TVProtocol
import app.telemote.features.onboarding.Samples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Port of the iOS suite "Discovered TV rows". */
class DiscoveredTVTest {
    @Test
    fun samsungAndLgUseTheirBrandName() {
        val samsung = DiscoveredTV(Samples.tv(TVProtocol.SamsungTizen, manufacturer = "Samsung Electronics", model = "QN65Q80C"))
        assertEquals("Samsung", samsung.brand)
        assertEquals("QN65Q80C", samsung.model)
        assertEquals(PairingHint.ConfirmOnTv, samsung.hint)

        val lg = DiscoveredTV(Samples.tv(TVProtocol.LgWebOs, manufacturer = "LG Electronics"))
        assertEquals("LG", lg.brand)
        assertEquals(PairingHint.ConfirmOnTv, lg.hint)
    }

    @Test
    fun multiMakerPlatformsShowTheMaker() {
        val sony = DiscoveredTV(Samples.tv(TVProtocol.AndroidTvRemote, manufacturer = "Sony"))
        assertEquals("Sony", sony.brand)
        assertEquals(PairingHint.CodeOnTv, sony.hint)

        assertEquals("Android TV", DiscoveredTV(Samples.tv(TVProtocol.AndroidTvRemote)).brand)

        val roku = DiscoveredTV(Samples.tv(TVProtocol.RokuEcp, manufacturer = "TCL"))
        assertEquals("TCL", roku.brand)
        assertEquals(PairingHint.NoPairing, roku.hint)
    }

    @Test
    fun hidesAModelThatRepeatsTheName() {
        val tv = DiscoveredTV(Samples.tv(TVProtocol.RokuEcp, name = "Roku Ultra", model = "Roku Ultra"))
        assertEquals("Roku Ultra", tv.name)
        assertNull(tv.model)
    }

    @Test
    fun fallsBackWhenTheTVHasNoName() {
        assertEquals("OLED55C3", DiscoveredTV(Samples.tv(TVProtocol.LgWebOs, name = " ", model = "OLED55C3")).name)
        assertEquals("LG", DiscoveredTV(Samples.tv(TVProtocol.LgWebOs, name = "")).name)
        assertEquals("192.168.1.9", DiscoveredTV(Samples.tv(TVProtocol.Dlna, name = "", host = "192.168.1.9")).name)
    }

    @Test
    fun cleansTextFromTheNetwork() {
        val tv = DiscoveredTV(Samples.tv(TVProtocol.SamsungTizen, name = "\u202ELiving\nRoom\u2066\t"))
        assertEquals("Living Room", tv.name)
        val long = DiscoveredTV(Samples.tv(TVProtocol.SamsungTizen, name = "x".repeat(500)))
        assertEquals(DiscoveredTV.MAXIMUM_TEXT_LENGTH, long.name.length)
    }

    @Test
    fun capsTextWithoutSplittingACharacter() {
        // 100 flags of two code points each: the cap counts what people see as one character.
        val flags = "🇹🇷".repeat(100)
        val name = DiscoveredTV(Samples.tv(TVProtocol.SamsungTizen, name = flags)).name
        assertEquals("🇹🇷".repeat(DiscoveredTV.MAXIMUM_TEXT_LENGTH), name)
    }

    @Test
    fun keepsJoinersThatScriptsNeed() {
        val name = "تلفاز\u200Cالصالة"
        assertEquals(name, DiscoveredTV(Samples.tv(TVProtocol.SamsungTizen, name = name)).name)
    }

    @Test
    fun protocolsWithoutPairingHaveNoHint() {
        assertNull(PairingHint.of(TVProtocol.Dlna))
        assertNull(PairingHint.of(TVProtocol.Demo))
    }

    @Test
    fun brandNamesCoverEveryControllableProtocol() {
        for (tvProtocol in TVProtocol.entries) {
            if (tvProtocol == TVProtocol.Dlna || tvProtocol == TVProtocol.Demo) continue
            assertTrue(TVBrandName.names(tvProtocol).isNotEmpty())
        }
        assertEquals(listOf("Android TV", "Google TV"), TVBrandName.names(TVProtocol.AndroidTvRemote))
    }
}
