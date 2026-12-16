// Ported from ios/Packages/Protocols/Tests/LGWebOSTests/LGPointerTests.swift.
package app.telemote.protocols.lg

import app.telemote.core.Capability
import app.telemote.core.RemoteKey
import app.telemote.core.TVApp
import app.telemote.transport.testing.FakeWebSocketConnection
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

internal class LgPointerTest {
    @Test
    fun messagesMatchTheFixtures() {
        val keys = listOf(
            RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Right, RemoteKey.Select,
            RemoteKey.Back, RemoteKey.Home, RemoteKey.Digit5, RemoteKey.Red,
        )
        val buttons = keys.map { LgKeyMap.buttonName(it) ?: fail("$it has a button") }
        val expected = LgFixtures.texts("pointer.json", "session.buttons", "client", "pointer")
        assertEquals(expected, buttons.map { LgPointerMessage.Button(it).text })
        val session = LgFixtures.texts("pointer.json", "session.pointer", "client", "pointer")
        val messages = listOf(
            LgPointerMessage.Move(10, -5, drag = false),
            LgPointerMessage.Move(3, 4, drag = true),
            LgPointerMessage.Click,
            LgPointerMessage.Scroll(0, 3),
        )
        assertEquals(session, messages.map { it.text })
    }

    @Test
    fun everyButtonNameIsKnown() {
        val file = LgFixtures.file("pointer.json")
        val names = file["buttonNames"]?.arrayValue.orEmpty() + file["buttonNamesExtra"]?.arrayValue.orEmpty()
        val known = names.mapNotNull { it.stringValue }.toSet()
        val used = RemoteKey.entries.mapNotNull { LgKeyMap.buttonName(it) }
        assertTrue(used.isNotEmpty())
        assertTrue(known.containsAll(used))
        assertFalse("POWER" in used)
    }

    @Test
    fun movesCarryTheirFractions() {
        val moves = listOf(1.5 to -0.25, 0.25 to -0.25, 0.25 to -0.5, -0.25 to 0.0, -0.75 to 0.0)
        assertEquals(listOf(1 to 0, 0 to 0, 1 to -1, 0 to 0, -1 to 0), steps(moves))
    }

    @Test
    fun movesAreCapped() {
        val moves = listOf(Double.NaN to Double.POSITIVE_INFINITY, 1e9 to -1e9)
        assertEquals(listOf(0 to 0, 10_000 to -10_000), steps(moves))
        assertEquals(0.0, LgPointerRemainder.capped(Double.NEGATIVE_INFINITY))
        assertEquals(42.5, LgPointerRemainder.capped(42.5))
    }

    @Test
    fun followsTheSocketPathOfTheTV() {
        val secure = LgPointerSocket.url(SOCKET_PATH, LgFixtures.TV_HOST, TLS)
        assertEquals(SOCKET_PATH, secure?.toString())
        val payload = LgFixtures.replyPayload("pointer.json", "getPointerInputSocket.ws")
        val path = payload["socketPath"]?.stringValue ?: fail("a socket path")
        assertEquals(SOCKET_PATH, LgPointerSocket.url(path, LgFixtures.TV_HOST, TLS)?.toString())
        assertEquals(path, LgPointerSocket.url(path, LgFixtures.TV_HOST, PLAIN)?.toString())
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "wss://203.0.113.7:3001/resources/0123456789abcdef/netinput.pointer.sock",
            "file:///etc/passwd",
            "https://192.168.1.50:3001/resources/0123456789abcdef/netinput.pointer.sock",
            "wss://user:pw@192.168.1.50:3001/resources/0123456789abcdef/netinput.pointer.sock",
            "wss://192.168.1.50:3001/resources/0123456789abcdef/netinput.pointer.sock?x=1",
            "wss://192.168.1.50:3001/resources/0123456789abcdef/netinput.pointer.sock#top",
            "wss://192.168.1.50:3001/resources/../netinput.pointer.sock",
            "wss://192.168.1.50:3001/resources//netinput.pointer.sock",
            "wss://192.168.1.50:3001/resources/abc-def/netinput.pointer.sock",
            "wss://192.168.1.50:3001/resources/abc/other.sock",
            "wss://192.168.1.50:3001/resources/abc/def/netinput.pointer.sock",
            "",
        ],
    )
    fun refusesOtherSocketPaths(path: String) {
        assertNull(LgPointerSocket.url(path, LgFixtures.TV_HOST, TLS))
    }

    @Test
    fun refusesOverlongTokens() {
        val path = "wss://192.168.1.50:3001/resources/${"a".repeat(129)}/netinput.pointer.sock"
        assertNull(LgPointerSocket.url(path, LgFixtures.TV_HOST, TLS))
        assertTrue(LgPointerSocket.isValidPath("/resources/${"a".repeat(128)}/netinput.pointer.sock"))
    }

    companion object {
        const val TOKEN = "0123456789abcdef0123456789abcdef01234567"
        const val SOCKET_PATH = "wss://192.168.1.50:3001/resources/$TOKEN/netinput.pointer.sock"
        val TLS = LgEndpoint(usesTls = true, port = 3_001)
        val PLAIN = LgEndpoint(usesTls = false, port = 3_000)

        /** The whole pixels sent for each move `(dx, dy)`, in order. */
        fun steps(moves: List<Pair<Double, Double>>): List<Pair<Int, Int>> {
            val remainder = LgPointerRemainder()
            return moves.map { (dx, dy) -> remainder.add(dx, dy) }
        }
    }
}

internal class LgKeyMapTest {
    @Test
    fun keysUseThePointerSocketWhenThereIsOne() {
        assertEquals(LgKeyRoute.Button("UP"), LgKeyMap.route(RemoteKey.Up, pointer = true, services = emptySet()))
        assertEquals(LgKeyRoute.Button("ENTER"), LgKeyMap.route(RemoteKey.Select, pointer = true, services = emptySet()))
        assertEquals(LgKeyRoute.Button("MENU"), LgKeyMap.route(RemoteKey.Settings, pointer = true, services = emptySet()))
        assertEquals(LgKeyRoute.Button("CC"), LgKeyMap.route(RemoteKey.Captions, pointer = true, services = emptySet()))
        assertEquals(
            LgKeyRoute.Button("INPUT_HUB"),
            LgKeyMap.route(RemoteKey.Input, pointer = true, services = emptySet(), releaseMajor = 11),
        )
        assertEquals(LgKeyRoute.Button("7"), LgKeyMap.route(RemoteKey.Digit7, pointer = true, services = emptySet()))
        assertEquals(LgKeyRoute.Button("CHANNELUP"), LgKeyMap.route(RemoteKey.ChannelUp, pointer = true, services = SERVICES))
    }

    @Test
    fun volumeMuteAndPowerUseSsap() {
        for (pointer in listOf(true, false)) {
            assertEquals(LgKeyRoute.Request(LgUri.VOLUME_UP), LgKeyMap.route(RemoteKey.VolumeUp, pointer, emptySet()))
            assertEquals(LgKeyRoute.Request(LgUri.VOLUME_DOWN), LgKeyMap.route(RemoteKey.VolumeDown, pointer, emptySet()))
            assertEquals(LgKeyRoute.ToggleMute, LgKeyMap.route(RemoteKey.Mute, pointer, emptySet()))
            assertEquals(LgKeyRoute.PowerOff, LgKeyMap.route(RemoteKey.Power, pointer, emptySet()))
            assertEquals(LgKeyRoute.PowerOff, LgKeyMap.route(RemoteKey.PowerOff, pointer, emptySet()))
            assertEquals(LgKeyRoute.PowerOn, LgKeyMap.route(RemoteKey.PowerOn, pointer, emptySet()))
        }
    }

    @Test
    fun withoutThePointerSocketOnlySsapKeysRemain() {
        assertEquals(LgKeyRoute.Request(LgUri.CHANNEL_UP), LgKeyMap.route(RemoteKey.ChannelUp, pointer = false, services = SERVICES))
        assertEquals(LgKeyRoute.Request(LgUri.MEDIA_PLAY), LgKeyMap.route(RemoteKey.Play, pointer = false, services = SERVICES))
        assertNull(LgKeyMap.route(RemoteKey.ChannelUp, pointer = false, services = setOf("media.controls")))
        assertNull(LgKeyMap.route(RemoteKey.Up, pointer = false, services = SERVICES))
    }

    /**
     * `INPUT_HUB` is seen working only from release 10, and the pointer socket reports no error for an
     * unknown button (lg.md section 9.3).
     */
    @Test
    fun theInputKeyNeedsReleaseTen() {
        val hub = LgKeyRoute.Button("INPUT_HUB")
        for (release in listOf(null, 0, 4, 5, 9)) {
            assertNull(LgKeyMap.route(RemoteKey.Input, pointer = true, services = SERVICES, releaseMajor = release))
            assertEquals(
                LgKeyRoute.Button("HOME"),
                LgKeyMap.route(RemoteKey.Home, pointer = true, services = emptySet(), releaseMajor = release),
            )
        }
        for (release in listOf(10, 11, 12)) {
            assertEquals(hub, LgKeyMap.route(RemoteKey.Input, pointer = true, services = emptySet(), releaseMajor = release))
        }
        assertNull(LgKeyMap.route(RemoteKey.Input, pointer = false, services = SERVICES, releaseMajor = 11))
        assertEquals(10, LgKeyMap.INPUT_HUB_RELEASE_MAJOR)
    }

    @Test
    fun someKeysHaveNoRoute() {
        val keys = listOf(
            RemoteKey.Search, RemoteKey.PlayPause, RemoteKey.SkipForward, RemoteKey.SkipBackward,
            RemoteKey.PreviousChannel, RemoteKey.ButtonA,
        )
        for (key in keys) {
            assertNull(LgKeyMap.route(key, pointer = true, services = SERVICES), "$key")
        }
    }

    @Test
    fun aMinimalTVOffersTheBasics() {
        val link = link()
        val capabilities = LgCapabilities.capabilities(link, FakeLgTv.device())
        assertEquals(setOf(Capability.Volume, Capability.Mute, Capability.Power, Capability.Keyboard), capabilities)
        assertEquals(
            setOf(RemoteKey.VolumeUp, RemoteKey.VolumeDown, RemoteKey.Mute, RemoteKey.Power, RemoteKey.PowerOff),
            LgCapabilities.keys(link, capabilities),
        )
    }

    @Test
    fun capabilitiesFollowWhatTheTVAnswered() {
        val link = link()
        link.services = SERVICES
        link.hello = LgHelloInfo.from(payload("""{"deviceOSReleaseVersion":"4.4.3"}"""))
        link.volume = LgVolumeStatus.parse(payload("""{"volume":9,"muted":false}"""))
        link.apps = listOf(TVApp(id = "netflix", name = "Netflix"))
        link.inputs = emptyList()
        link.foregroundAppId = LgForegroundApp.LIVE_TV
        val device = FakeLgTv.device(macAddress = LgFixtures.WIRED_MAC)
        val capabilities = LgCapabilities.capabilities(link, device)
        val expected = setOf(
            Capability.Volume, Capability.Mute, Capability.Power, Capability.Keyboard, Capability.Channel,
            Capability.MediaTransport, Capability.AbsoluteVolume, Capability.ScreenOff, Capability.PowerOn,
            Capability.AppList, Capability.AppLaunch, Capability.DeepLink, Capability.InputList,
            Capability.InputSwitch, Capability.ChannelList,
        )
        assertEquals(expected, capabilities)
        assertTrue(RemoteKey.PowerOn in LgCapabilities.keys(link, capabilities))
    }

    @Test
    fun thePointerSocketAddsNavigation() {
        val link = link()
        link.pointerAvailable = true
        link.hello = LgHelloInfo.from(payload("""{"deviceOSReleaseVersion":"3.5.0"}"""))
        link.apps = listOf(TVApp(id = "netflix", name = "Netflix", iconUrl = "http://192.168.1.50:3000/i.png"))
        link.foregroundAppId = LgForegroundApp.LIVE_TV
        val capabilities = LgCapabilities.capabilities(link, FakeLgTv.device())
        assertTrue(
            capabilities.containsAll(
                listOf(
                    Capability.Dpad, Capability.NumberPad, Capability.ColorKeys, Capability.Pointer,
                    Capability.Touchpad, Capability.AppIcons,
                ),
            ),
        )
        assertFalse(Capability.ScreenOff in capabilities)
        assertFalse(Capability.ChannelList in capabilities)
        assertFalse(Capability.PowerOn in capabilities)
        val keys = LgCapabilities.keys(link, capabilities)
        assertTrue(
            keys.containsAll(
                listOf(
                    RemoteKey.Up, RemoteKey.Select, RemoteKey.Back, RemoteKey.Home, RemoteKey.Digit0,
                    RemoteKey.Red, RemoteKey.Play, RemoteKey.Captions,
                ),
            ),
        )
        assertFalse(RemoteKey.PowerOn in keys)
        assertFalse(RemoteKey.Input in keys)
    }

    companion object {
        val SERVICES = setOf("tv", "media.controls")

        fun link(): LgLink = LgLink(
            id = 1,
            connection = FakeWebSocketConnection(),
            endpoint = LgPointerTest.TLS,
            scope = CoroutineScope(Job()),
            timeSource = TimeSource.Monotonic,
        )
    }
}
