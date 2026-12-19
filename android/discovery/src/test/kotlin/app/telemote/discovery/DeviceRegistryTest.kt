// Ported from ios/Packages/Discovery/Tests/DiscoveryTests/DeviceRegistryTests.swift.
package app.telemote.discovery

import app.telemote.core.Capability
import app.telemote.core.DeviceId
import app.telemote.core.MacAddress
import app.telemote.core.RemoteKey
import app.telemote.core.TVDevice
import app.telemote.core.TVProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceRegistryTest {
    /**
     * A Roku's SSDP answer (Wake-on-LAN MAC) and its device-info (Wi-Fi and Ethernet MACs) share the
     * serial number.
     */
    @Test
    fun mergesBySharedHardwareIdEvenWithDifferentMacs() {
        val registry = DeviceRegistry(emptyList())
        val first = roku(ids = setOf("serial:x1", "mac:02:1a:2b:3c:4d:5e"), mac = "02:1a:2b:3c:4d:5e", source = DiscoverySource.Ssdp)
        registry.add(first, NOW)
        registry.add(roku(ids = setOf("serial:x1", "uuid:abc"), mac = "02:1a:2b:3c:4d:5f"), NOW)
        assertEquals(1, registry.results.size)
        val result = registry.results.first()
        assertEquals(setOf(DiscoverySource.Ssdp, DiscoverySource.UnicastProbe), result.sources)
        assertEquals(setOf("serial:x1", "mac:02:1a:2b:3c:4d:5e", "uuid:abc"), result.device.hardwareIds)
        assertEquals(MacAddress.parse("02:1a:2b:3c:4d:5e"), result.device.macAddress)
    }

    @Test
    fun differentMacAddressesStayApart() {
        val registry = DeviceRegistry(emptyList())
        registry.add(roku(mac = "02:00:00:00:00:01"), NOW)
        registry.add(roku(mac = "02:00:00:00:00:02"), NOW)
        assertEquals(2, registry.results.size)
    }

    @Test
    fun theSameAddressMergesWhenAMacAddressIsUnknown() {
        val registry = DeviceRegistry(emptyList())
        registry.add(roku(mac = "02:00:00:00:00:01"), NOW)
        registry.add(roku(), NOW)
        assertEquals(1, registry.results.size)
        assertTrue(registry.hasEntry(TVProtocol.RokuEcp, "192.168.1.134"))
        assertFalse(registry.hasEntry(TVProtocol.RokuEcp, "192.168.1.135"))
        assertFalse(registry.hasEntry(TVProtocol.SamsungTizen, "192.168.1.134"))
    }

    @Test
    fun protocolsNeverMerge() {
        val registry = DeviceRegistry(emptyList())
        registry.add(roku(), NOW)
        registry.add(CandidateFactory.androidTv("192.168.1.134", name = null, bluetoothMac = null, source = DiscoverySource.Mdns), NOW)
        assertEquals(listOf(TVProtocol.RokuEcp, TVProtocol.AndroidTvRemote), registry.results.map { it.device.tvProtocol })
    }

    @Test
    fun followsATvToItsNewAddress() {
        val registry = DeviceRegistry(emptyList())
        registry.add(roku(mac = "02:00:00:00:00:01"), NOW)
        val id = registry.results.first().id
        registry.add(roku(host = "192.168.1.200", mac = "02:00:00:00:00:01"), NOW)
        assertEquals(1, registry.results.size)
        assertEquals(id, registry.results.first().id)
        assertEquals("192.168.1.200", registry.results.first().device.host)
    }

    @Test
    fun aKnownTvKeepsItsIdentityAndSettings() {
        val known = TVDevice(
            id = DeviceId("saved-roku"),
            tvProtocol = TVProtocol.RokuEcp,
            name = "Old name",
            customName = "Salon",
            host = "192.168.1.134",
            room = "Living room",
            capabilities = setOf(Capability.Dpad, Capability.Volume),
            supportedKeys = setOf(RemoteKey.Home),
            hardwareIds = setOf("serial:x1"),
        )
        val registry = DeviceRegistry(listOf(known))
        val found = roku(
            host = "192.168.1.77",
            ids = setOf("serial:x1"),
            name = RankedName("New name", RankedName.Rank.DeviceApi),
        )
        registry.add(found, NOW)
        val result = registry.results.first()
        assertEquals(known.id, result.id)
        assertTrue(result.isKnown)
        assertEquals(setOf(DiscoverySource.UnicastProbe, DiscoverySource.KnownDevice), result.sources)
        assertEquals("Salon", result.device.customName)
        assertEquals("Living room", result.device.room)
        assertEquals(setOf(Capability.Dpad, Capability.Volume), result.device.capabilities)
        // Android keeps the keys the TV reported at its last connection too.
        assertEquals(setOf(RemoteKey.Home), result.device.supportedKeys)
        assertEquals("New name", result.device.name)
        assertEquals("192.168.1.77", result.device.host)
        assertEquals(NOW, result.device.lastSeenEpochMillis)

        val unnamed = DeviceRegistry(listOf(known))
        unnamed.add(roku(), NOW)
        assertEquals("Old name", unnamed.results.first().device.name)
    }

    @Test
    fun higherRankedNamesWin() {
        val registry = DeviceRegistry(emptyList())
        val steps: List<Pair<RankedName?, String>> = listOf(
            RankedName("Model X", RankedName.Rank.Model) to "Model X",
            RankedName("Announced", RankedName.Rank.Announced) to "Announced",
            RankedName("Model Y", RankedName.Rank.Model) to "Announced",
            RankedName("From the TV", RankedName.Rank.DeviceApi) to "From the TV",
            RankedName("Announced again", RankedName.Rank.Announced) to "From the TV",
            null to "From the TV",
        )
        for ((name, expected) in steps) {
            registry.add(roku(name = name), NOW)
            assertEquals(expected, registry.results.first().device.name)
        }
    }

    @Test
    fun hintsApplyToEveryEntryAtTheirAddress() {
        val registry = DeviceRegistry(emptyList())
        val hint = HostHint(
            name = RankedName("Den TV", RankedName.Rank.Announced),
            manufacturer = "Roku",
            hardwareIds = setOf("uuid:abc"),
        )
        registry.addHint(hint, "192.168.1.134")
        registry.add(roku(), NOW)
        val device = registry.results.first().device
        assertEquals("Den TV", device.name)
        assertEquals("Roku", device.manufacturer)
        assertTrue("uuid:abc" in device.hardwareIds)

        registry.addHint(HostHint(model = "Ultra"), "192.168.1.134")
        registry.addHint(HostHint(name = RankedName("Lower", RankedName.Rank.Model)), "192.168.1.134")
        assertEquals("Ultra", registry.results.first().device.model)
        assertEquals("Den TV", registry.results.first().device.name)
        registry.addHint(HostHint(name = RankedName("Elsewhere", RankedName.Rank.DeviceApi)), "192.168.1.135")
        assertEquals("Den TV", registry.results.first().device.name)
    }

    @Test
    fun theLatestKnownSupportWins() {
        val registry = DeviceRegistry(emptyList())
        val disabled = roku().copy(support = TVSupport.NeedsSettingChange(SettingChange.RokuMobileControl))
        registry.add(disabled, NOW)
        assertEquals(TVSupport.NeedsSettingChange(SettingChange.RokuMobileControl), registry.results.first().support)
        registry.add(roku(), NOW)
        assertEquals(TVSupport.NeedsSettingChange(SettingChange.RokuMobileControl), registry.results.first().support)
        registry.add(roku().copy(support = TVSupport.Supported), NOW)
        assertEquals(TVSupport.Supported, registry.results.first().support)

        val fresh = DeviceRegistry(emptyList())
        fresh.add(roku(), NOW)
        assertEquals(TVSupport.Supported, fresh.results.first().support)
    }

    @Test
    fun onlySupportedTvsAreDevices() {
        val unsupported = DiscoveryResult(
            device = TVDevice(tvProtocol = TVProtocol.SamsungTizen, name = "Old", host = "192.168.1.20"),
            sources = setOf(DiscoverySource.UnicastProbe),
            support = TVSupport.Unsupported(UnsupportedReason.EncryptedPairing),
            isKnown = false,
        )
        val supported = DiscoveryResult(
            device = TVDevice(tvProtocol = TVProtocol.RokuEcp, name = "Den", host = "192.168.1.134"),
            sources = setOf(DiscoverySource.Ssdp),
            support = TVSupport.Supported,
            isKnown = false,
        )
        val snapshot = DiscoverySnapshot(results = listOf(unsupported, supported))
        assertEquals(listOf("Den"), snapshot.devices.map { it.name })
        assertEquals(DiscoverySnapshot.Access.Undetermined, snapshot.access)
        assertTrue(snapshot.isSearching)
    }

    private companion object {
        const val NOW = 1_800_000_000_000L

        fun roku(
            host: String = "192.168.1.134",
            ids: Set<String> = emptySet(),
            mac: String? = null,
            name: RankedName? = null,
            source: DiscoverySource = DiscoverySource.UnicastProbe,
        ): DeviceCandidate = DeviceCandidate(
            tvProtocol = TVProtocol.RokuEcp,
            host = host,
            name = name,
            macAddress = mac?.let { MacAddress.parse(it) },
            hardwareIds = ids,
            capabilities = setOf(Capability.Dpad),
            source = source,
        )
    }
}
