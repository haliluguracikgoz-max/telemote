// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGPayloadTests.swift.
package app.telemote.protocols.lg

import app.telemote.core.DeviceCredentials
import app.telemote.core.MacAddress
import app.telemote.core.TVApp
import app.telemote.core.TVError
import app.telemote.protocols.support.JsonValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class LgPayloadTest {
    @Test
    fun readsBothVolumeShapes() {
        val webOs5 = LgFixtures.replyPayload("ssap-audio.json", "getVolume.webos5")
        assertEquals(LgVolumeStatus(level = 9, isMuted = false, acceptsLevel = true), LgVolumeStatus.parse(webOs5))
        val flat = LgFixtures.replyPayload("ssap-audio.json", "getVolume.webos3-flat")
        assertEquals(LgVolumeStatus(level = 9, isMuted = false, acceptsLevel = true), LgVolumeStatus.parse(flat))
        val legacy = LgFixtures.replyPayload("ssap-audio.json", "getStatus.legacy-capture")
        assertEquals(LgVolumeStatus(level = 0, isMuted = false, acceptsLevel = true), LgVolumeStatus.parse(legacy))
        val short = LgFixtures.replyPayload("ssap-audio.json", "getStatus.short-capture")
        assertEquals(98, LgVolumeStatus.parse(short)?.level)
        val push = LgFixtures.replyPayload("ssap-audio.json", "getVolume.setVolume-push-capture")
        assertEquals(25, LgVolumeStatus.parse(push)?.level)
    }

    @Test
    fun externalSpeakersReportNoLevel() {
        val soundbar = payload(
            """{"volumeStatus":{"volume":-1,"muteStatus":false,"adjustVolume":false,"maxVolume":100}}""",
        )
        assertEquals(LgVolumeStatus(level = null, isMuted = false, acceptsLevel = false), LgVolumeStatus.parse(soundbar))
        assertNull(LgVolumeStatus.parse(payload("""{"volumeStatus":{"volume":60,"maxVolume":50}}""")))
        val fraction = LgVolumeStatus.parse(payload("""{"volume":12.5,"muted":true}"""))
        assertEquals(LgVolumeStatus(level = null, isMuted = true, acceptsLevel = false), fraction)
        assertNull(LgVolumeStatus.parse(payload("""{"volume":-0.0}""")))
        assertNull(LgVolumeStatus.parse(payload("""{"returnValue":true}""")))
    }

    @Test
    fun readsPowerStates() {
        val active = LgPowerState.parse(LgFixtures.replyPayload("ssap-power.json", "getPowerState")) ?: fail("a state")
        assertFalse(active.isTurningOff)
        assertFalse(active.isScreenOff)
        val turnOff = LgFixtures.frames("subscriptions.json", "power-state.turn-off", "tv")
        assertEquals(true, LgPowerState.parse(turnOff.last().payloadObject())?.isTurningOff)
        val quickStart = LgFixtures.frames("subscriptions.json", "power-state.quick-start", "tv")
        assertEquals(true, LgPowerState.parse(quickStart.last().payloadObject())?.isTurningOff)
        val screen = LgFixtures.frames("subscriptions.json", "power-state.screen-off-on", "tv")
        val states = screen.mapNotNull { LgPowerState.parse(it.payloadObject()) }
        assertEquals(listOf(false, true, false), states.map { it.isScreenOff })
        assertNull(LgPowerState.parse(payload("""{"state":3}""")))
        assertNull(LgPowerState.parse(mapOf("state" to JsonValue.Str("x".repeat(65)))))
    }

    @Test
    fun processingTextsThatMeanOff() {
        val frames = LgFixtures.frames("subscriptions.json", "power-state.processing-capture", "tv")
        val states = frames.map { LgPowerState.parse(it.payloadObject()) ?: fail("a state") }
        assertEquals(listOf(true, true, true, true, false, false, false, true, false), states.map { it.isTurningOff })
    }

    @Test
    fun readsTheForegroundApp() {
        val payload = LgFixtures.replyPayload("ssap-apps.json", "getForegroundAppInfo")
        assertEquals(LgForegroundApp.LIVE_TV, LgForegroundApp.appId(payload))
        assertNull(LgForegroundApp.appId(payload("""{"appId":""}""")))
        assertNull(LgForegroundApp.appId(payload("""{"appId":7}""")))
    }

    @Test
    fun readsServiceNames() {
        val names = LgServices.names(LgFixtures.replyPayload("ssap-system.json", "getServiceList"))
        assertTrue(names.containsAll(listOf("api", "audio", "media.controls", "system.launcher", "tv")))
        assertEquals(12, names.size)
        assertTrue(LgServices.names(payload("""{"services":"tv"}""")).isEmpty())
    }

    @Test
    fun wakeAddressesAreWiredThenWiFi() {
        val macs = LgNetworkInfo.macAddresses(LgFixtures.replyPayload("ssap-system.json", "getinfo")).map { it.toString() }
        assertEquals(listOf(LgFixtures.WIRED_MAC, LgFixtures.WIFI_MAC), macs)
        val unusable = payload(
            """{"wiredInfo":{"macAddress":"00:00:00:00:00:00"},"wifiInfo":{"macAddress":"01:00:5E:00:00:01"},""" +
                """"p2pInfo":{"macAddress":"00:00:5E:00:53:03"}}""",
        )
        assertTrue(LgNetworkInfo.macAddresses(unusable).isEmpty())
        assertTrue(LgNetworkInfo.macAddresses(payload("""{"wiredInfo":{"macAddress":"not a mac"}}""")).isEmpty())
    }

    @Test
    fun storedAddressesRoundTrip() {
        val macs = listOf(LgFixtures.WIRED_MAC, LgFixtures.WIFI_MAC).map { MacAddress.parse(it) ?: fail(it) }
        val credentials = DeviceCredentials(extras = mapOf(LgCredentialKey.MAC_ADDRESSES to LgCredentialKey.text(macs)))
        assertEquals(macs, LgCredentialKey.storedMacAddresses(credentials))
        val garbage = DeviceCredentials(extras = mapOf(LgCredentialKey.MAC_ADDRESSES to "garbage,${LgFixtures.WIFI_MAC}"))
        assertEquals(listOf(LgFixtures.WIFI_MAC), LgCredentialKey.storedMacAddresses(garbage).map { it.toString() })
        assertTrue(LgCredentialKey.storedMacAddresses(DeviceCredentials()).isEmpty())
    }

    @Test
    fun readsTextFieldFocus() {
        val frames = LgFixtures.frames("ssap-ime.json", "registerRemoteKeyboard", "tv")
        assertEquals(listOf(null, true), frames.map { LgKeyboard.isFocused(it.payloadObject()) })
    }

    @Test
    fun readsLaunchPoints() {
        val payload = LgFixtures.replyPayload("ssap-apps.json", "listLaunchPoints")
        val apps = LgLaunchPoints.apps(payload, LgFixtures.TV_HOST) ?: fail("apps")
        assertEquals(listOf("com.webos.app.livetv", "netflix", "youtube.leanback.v4", "com.webos.app.browser"), apps.map { it.id })
        assertEquals(listOf("Live TV", "Netflix", "YouTube", "Web Browser"), apps.map { it.name })
        assertTrue(apps.all { it.iconUrl?.startsWith("http://192.168.1.50:3000/resources/") == true })
        assertNull(LgLaunchPoints.apps(payload("""{"returnValue":true}"""), LgFixtures.TV_HOST))
    }

    @Test
    fun readsLaunchPointChanges() {
        val frames = LgFixtures.frames("subscriptions.json", "launch-points.delta", "tv")
        val removal = frames.last().payloadObject()
        assertEquals(LgLaunchPoints.Change.Remove("youtube.leanback.v4"), LgLaunchPoints.change(removal, LgFixtures.TV_HOST))
        val added = payload("""{"id":"com.example.app","title":"Example","change":"added"}""")
        assertEquals(
            LgLaunchPoints.Change.Upsert(TVApp(id = "com.example.app", name = "Example")),
            LgLaunchPoints.change(added, LgFixtures.TV_HOST),
        )
        assertNull(LgLaunchPoints.change(payload("""{"id":"x"}"""), LgFixtures.TV_HOST))
    }

    @Test
    fun readsInputs() {
        val inputs = LgInputs.inputs(LgFixtures.replyPayload("ssap-tv.json", "getExternalInputList")) ?: fail("inputs")
        assertEquals(listOf("HDMI_1", "HDMI_2", "HDMI_3", "HDMI_4"), inputs.map { it.id })
        assertEquals(listOf("PC", "HDMI 2", "HDMI 3", "HDMI 4"), inputs.map { it.name })
        assertNull(LgInputs.inputs(payload("""{"returnValue":true}""")))
    }

    @Test
    fun readsChannels() {
        val channels = LgChannels.channels(LgFixtures.replyPayload("ssap-tv.json", "getChannelList")) ?: fail("channels")
        assertEquals(listOf("1_25_14_14_2_514_8441", "1_25_15_15_2_515_8442", "1_31_16_16_3_516_8443"), channels.map { it.id })
        assertEquals(listOf("14", "15", "16"), channels.map { it.number })
        assertEquals(listOf("Channel Fourteen", "BFM TV", "Channel Sixteen"), channels.map { it.name })
        val list = payload(
            """{"channelList":[{"channelId":"a","channelNumber":"1","isInvisible":true},""" +
                """{"channelId":"b","channelNumber":"2","isSkipped":true},{"channelId":"c","channelNumber":"3"},""" +
                """{"channelId":"c","channelNumber":"3"},{"channelNumber":"4"}]}""",
        )
        assertEquals(listOf("c"), LgChannels.channels(list)?.map { it.id })
    }

    @Test
    fun iconsOnlyFromTheTV() {
        val host = LgFixtures.TV_HOST
        assertNotNull(LgIcons.url("http://192.168.1.50:3000/resources/a/icon.png", host))
        assertNotNull(LgIcons.url("https://192.168.1.50/icon.png", host))
        assertNull(LgIcons.url("http://203.0.113.7/icon.png", host))
        assertNull(LgIcons.url("file:///etc/passwd", host))
        assertNull(LgIcons.url("http://user:secret@192.168.1.50/icon.png", host))
        assertNull(LgIcons.url("javascript:alert(1)", host))
        assertNull(LgIcons.url(null, host))
    }

    @Test
    fun cleansDisplayNames() {
        assertEquals("Netflix", LgText.displayName("  Netflix \n"))
        assertEquals("LiveTV", LgText.displayName("Live\u0000TV‮ "))
        assertNull(LgText.displayName("⁦‏"))
        val long = LgText.displayName("é".repeat(300)) ?: fail("a name")
        assertEquals(LgText.MAXIMUM_NAME_LENGTH, LgText.characterCount(long))
        assertEquals("Canal+ «HD» 📺", LgText.displayName("Canal+ «HD» 📺"))
        assertNull(LgText.displayName(null))
    }

    @Test
    fun checksIdentifiers() {
        assertEquals("1_25_14_14_2_514_8441", LgText.identifier("1_25_14_14_2_514_8441"))
        assertNull(LgText.identifier(""))
        assertNull(LgText.identifier("a\u0007b"))
        assertNull(LgText.identifier("a".repeat(513)))
        assertNotNull(LgText.identifier("a".repeat(512)))
    }

    @Test
    fun checksClientKeys() {
        val reuse = LgFixtures.replyPayload("handshake.json", "register.client-key-reuse")
        assertEquals(LgFixtures.CLIENT_KEY, LgClientKey.parse(reuse))
        assertNull(LgClientKey.parse(emptyMap()))
        assertNull(LgClientKey.parse(mapOf("client-key" to JsonValue.Null)))
        assertThrows<TVError> { LgClientKey.parse(payload("""{"client-key":12345}""")) }
        assertThrows<TVError> { LgClientKey.parse(payload("""{"client-key":"has space"}""")) }
        assertThrows<TVError> { LgClientKey.parse(payload("""{"client-key":""}""")) }
        assertThrows<TVError> { LgClientKey.parse(mapOf("client-key" to JsonValue.Str("a".repeat(257)))) }
    }

    @Test
    fun comparesHosts() {
        assertTrue(LgHost.isSame("192.168.1.50", "192.168.1.50"))
        assertFalse(LgHost.isSame("192.168.1.51", "192.168.1.50"))
        assertTrue(LgHost.isSame("[fe80::1%en0]", "fe80::1"))
        assertTrue(LgHost.isSame("TV.local", "tv.local"))
        assertFalse(LgHost.isSame("", ""))
    }

    @Test
    fun readsMajorVersions() {
        assertEquals(11, LgHelloInfo.majorVersion("11.2.0"))
        assertEquals(4, LgHelloInfo.majorVersion("4"))
        assertNull(LgHelloInfo.majorVersion("1234.0"))
        assertNull(LgHelloInfo.majorVersion("-1.0"))
        assertNull(LgHelloInfo.majorVersion(""))
    }
}
