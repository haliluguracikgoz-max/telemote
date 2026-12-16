// Ported from ios/Packages/Protocols/Tests/SamsungTizenTests/SamsungCommandTests.swift.
package app.telemote.protocols.samsung

import app.telemote.core.Bytes
import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.KeyAction
import app.telemote.core.MacAddress
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.protocols.samsung.SamsungTestTv.Companion.HOST
import app.telemote.protocols.samsung.SamsungTestTv.Companion.MAC
import app.telemote.protocols.samsung.SamsungTestTv.Companion.PAIRED_CREDENTIALS
import app.telemote.protocols.samsung.SamsungTizenTest.Companion.INFO_2020
import app.telemote.protocols.samsung.SamsungTizenTest.Companion.INFO_2020_STANDBY
import app.telemote.protocols.samsung.SamsungTizenTest.Companion.INFO_FRAME_2022
import app.telemote.protocols.support.JsonValue
import app.telemote.transport.WakeOnLan
import app.telemote.transport.WebSocketMessage
import app.telemote.transport.testing.FakeWebSocketConnection
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/** The app frames of [fixture], for comparisons that ignore key order. */
internal fun appFrames(fixture: String): List<JsonValue?> =
    SamsungFixtures.frames(SamsungFixtures.load(fixture), "app").map(SamsungFixtures::json)

/** What the app sent after the app list request that every connection starts with. */
internal fun commandFrames(socket: FakeWebSocketConnection): List<JsonValue?> =
    socket.sentText.drop(1).map(SamsungFixtures::json)

/** A responder that answers frames containing [marker] with [reply]. */
internal fun answering(marker: String, reply: String): (WebSocketMessage) -> List<WebSocketMessage> = { message ->
    if (message is WebSocketMessage.Text && message.text.contains(marker)) {
        listOf(WebSocketMessage.Text(reply))
    } else {
        emptyList()
    }
}

private fun key(key: RemoteKey, action: KeyAction = KeyAction.Tap): Command = Command.Key(key, action)

/** Samsung keys, text and pointer. */
class SamsungCommandTest {
    @Test
    fun keysAndChannelDigitsMatchTheFixture() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired()
        val controller = tv.controller
        controller.perform(key(RemoteKey.VolumeUp))
        controller.perform(key(RemoteKey.VolumeUp))
        controller.perform(key(RemoteKey.Right, KeyAction.Down))
        controller.perform(key(RemoteKey.Right, KeyAction.Up))
        val channel = tv.start { controller.perform(Command.OpenChannel("101")) }
        repeat(3) { tv.advance(SamsungTiming.SEQUENCE_GAP) }
        channel.finish()
        assertEquals(appFrames("ws-keys"), commandFrames(socket))
    }

    @Test
    fun aHeldKeyIsReleasedAfterTheLimit() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired()
        val release = SamsungMessages.key("KEY_VOLDOWN", SamsungKeyCommand.Release)
        tv.controller.perform(key(RemoteKey.VolumeDown, KeyAction.Down))
        tv.advance(SamsungTiming.MAXIMUM_HOLD)
        tv.waitForSent(3, socket)
        assertEquals(release, socket.sentText.last())
        tv.controller.perform(key(RemoteKey.VolumeDown, KeyAction.Up))
        assertEquals(3, socket.sentText.size)
    }

    @Test
    fun aNewHoldReleasesThePreviousKey() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired()
        tv.controller.perform(key(RemoteKey.Right, KeyAction.Down))
        tv.controller.perform(key(RemoteKey.Left, KeyAction.Down))
        tv.controller.perform(key(RemoteKey.Right, KeyAction.Up))
        tv.controller.perform(key(RemoteKey.Left, KeyAction.Up))
        val expected = listOf(
            SamsungMessages.key("KEY_RIGHT", SamsungKeyCommand.Press),
            SamsungMessages.key("KEY_RIGHT", SamsungKeyCommand.Release),
            SamsungMessages.key("KEY_LEFT", SamsungKeyCommand.Press),
            SamsungMessages.key("KEY_LEFT", SamsungKeyCommand.Release),
        )
        assertEquals(expected, socket.sentText.drop(1))
    }

    @Test
    fun textFollowsTheFocusedField() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired("ws-text-input")
        val end = SamsungFixtures.tvFrame("ws-text-input", "ms.remote.imeEnd")
        tv.waitForState { it.isTextInputFocused }
        tv.waitForText("Hel")
        tv.controller.perform(Command.Text("lo"))
        tv.controller.perform(Command.Text(" world"))
        tv.controller.perform(Command.SubmitText)
        assertEquals(appFrames("ws-text-input"), commandFrames(socket))
        socket.receive(WebSocketMessage.Text(end))
        tv.waitForState { !it.isTextInputFocused }
        assertThrowsTv(TVError.Unsupported) { tv.controller.perform(Command.Text("x")) }
    }

    @Test
    fun deleteBackwardResendsTheShorterText() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired("ws-text-input")
        val shorter = SamsungMessages.inputString("H")
        val empty = SamsungMessages.inputString("")
        tv.waitForText("Hel")
        tv.controller.perform(Command.DeleteBackward(2))
        assertEquals(shorter, socket.sentText.last())
        tv.controller.perform(Command.DeleteBackward(5))
        assertEquals(empty, socket.sentText.last())
        tv.controller.perform(Command.DeleteBackward(1))
        assertEquals(empty, socket.sentText.last())
    }

    @Test
    fun textIsLimitedToAThousandCharacters() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        tv.connectPaired("ws-text-input")
        tv.waitForText("Hel")
        tv.controller.perform(Command.Text("a".repeat(Command.Limits.MAXIMUM_TEXT_LENGTH - 3)))
        assertThrowsTv(TVError.Unsupported) { tv.controller.perform(Command.Text("b")) }
    }

    @Test
    fun textNeedsAFocusedField() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired()
        for (command in listOf(Command.Text("x"), Command.DeleteBackward(1), Command.SubmitText)) {
            assertThrowsTv(TVError.Unsupported) { tv.controller.perform(command) }
        }
        assertEquals(1, socket.sentText.size)
    }

    @Test
    fun pointerFollowsTheTouchEvents() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired("ws-pointer")
        val disable = SamsungFixtures.tvFrame("ws-pointer", "ms.remote.touchDisable")
        tv.waitForState { Capability.Pointer in it.capabilities }
        tv.controller.perform(Command.PointerMove(10.2, -4.8))
        tv.controller.perform(Command.PointerMove(0.1, -0.2))
        tv.controller.perform(Command.PointerMove(-3.0, 7.0))
        tv.controller.perform(Command.PointerClick)
        assertEquals(appFrames("ws-pointer"), commandFrames(socket))
        socket.receive(WebSocketMessage.Text(disable))
        tv.waitForState { Capability.Pointer !in it.capabilities }
        assertThrowsTv(TVError.Unsupported) { tv.controller.perform(Command.PointerClick) }
    }

    @Test
    fun unsupportedCommandsSendNothing() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired()
        // iOS also sends an empty channel and an empty app id; the Kotlin `Command` refuses empty
        // identifiers when it is made, so neither can reach the adapter.
        val commands = listOf(
            Command.SetVolume(5), Command.SetMute(true), Command.SwitchInput("HDMI1"), Command.ScreenOff,
            Command.PointerScroll(0.0, 1.0), key(RemoteKey.Red), key(RemoteKey.Stop, KeyAction.Down),
            Command.OpenChannel("12a"), Command.OpenChannel("12345"), Command.PointerMove(1.0, 1.0),
            Command.PointerClick,
        )
        for (command in commands) {
            assertThrowsTv(TVError.Unsupported) { tv.controller.perform(command) }
        }
        assertEquals(1, socket.sentText.size)
    }
}

/** Samsung apps, power and session events. */
class SamsungAppAndPowerTest {
    @Test
    fun theAppListComesFromTheTv() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val list = SamsungFixtures.tvFrame("ws-app-list", SamsungEvent.INSTALLED_APPS_EVENT)
        var answers = true
        val answer = answering(SamsungEvent.INSTALLED_APPS_EVENT, list)
        tv.responder = { message -> if (answers) answer(message) else emptyList() }
        tv.connectPaired()
        tv.waitForState { Capability.AppList in it.capabilities }
        val ids = listOf("111299001912", "11101200001", "3201512006785", "org.tizen.browser")
        assertEquals(ids, tv.controller.apps().map { it.id })
        // Without an answer the last list stays.
        answers = false
        val request = tv.start { tv.controller.apps() }
        tv.advance(SamsungTiming.APP_LIST)
        assertEquals(listOf("YouTube", "Netflix", "Prime Video", "Internet"), request.finish().map { it.name })
    }

    @Test
    fun withoutAnAppListAppsAreUnsupported() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        tv.connectPaired()
        assertFalse(Capability.AppList in tv.controller.state.value.capabilities)
        val request = tv.start { tv.controller.apps() }
        tv.advance(SamsungTiming.APP_LIST)
        assertThrowsTv(TVError.Unsupported) { request.finish() }
    }

    @Test
    fun launchesAppsWithTheirLaunchType() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val list = SamsungFixtures.tvFrame("ws-app-list", SamsungEvent.INSTALLED_APPS_EVENT)
        val ack = SamsungFixtures.tvFrame("ws-app-launch", SamsungEvent.LAUNCH_EVENT)
        val listAnswer = answering(SamsungEvent.INSTALLED_APPS_EVENT, list)
        val launchAnswer = answering(SamsungEvent.LAUNCH_EVENT, ack)
        tv.responder = { message -> listAnswer(message) + launchAnswer(message) }
        val socket = tv.connectPaired()
        tv.waitForState { Capability.AppList in it.capabilities }
        tv.controller.perform(Command.LaunchApp("111299001912"))
        tv.controller.perform(Command.LaunchApp("org.tizen.browser", "https://example.com/"))
        assertEquals(appFrames("ws-app-launch"), socket.sentText.takeLast(2).map(SamsungFixtures::json))
    }

    @Test
    fun aLaunchWithoutAcknowledgementCountsAsSent() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired()
        val launch = tv.start { tv.controller.perform(Command.LaunchApp("111299001912")) }
        tv.advance(SamsungTiming.LAUNCH_ACKNOWLEDGEMENT)
        launch.finish()
        assertEquals(appFrames("ws-app-launch-no-ack"), commandFrames(socket))
    }

    @Test
    fun aRefusedLaunchIsUnsupported() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val refusal = SamsungFixtures.tvFrame("ws-app-launch-unknown", SamsungEvent.LAUNCH_EVENT)
        tv.responder = answering(SamsungEvent.LAUNCH_EVENT, refusal)
        tv.connectPaired()
        assertThrowsTv(TVError.Unsupported) { tv.controller.perform(Command.LaunchApp("3201901017640")) }
    }

    @Test
    fun powerOffEndsTheSessionAsAsleep() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired()
        tv.controller.perform(Command.PowerOff)
        assertEquals(appFrames("ws-power-off"), commandFrames(socket))
        socket.close()
        tv.waitForConnection(ConnectionState.Asleep)
        assertEquals(setOf(Capability.PowerOn), tv.controller.state.value.capabilities)
    }

    @Test
    fun theFramePowersOffWithALongPress() = samsungTest(INFO_FRAME_2022, PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired("ws-power-frame")
        val power = tv.start { tv.controller.perform(Command.PowerOff) }
        // The Frame reports PowerState, so the standby poll waits too (every 10 s, after these 4 s).
        repeat(SamsungTiming.FRAME_POWER_PRESSES) { tv.advance(SamsungTiming.FRAME_POWER_INTERVAL) }
        power.finish()
        val press = SamsungMessages.key(SamsungKeys.POWER, SamsungKeyCommand.Press)
        val release = SamsungMessages.key(SamsungKeys.POWER, SamsungKeyCommand.Release)
        assertEquals(List(SamsungTiming.FRAME_POWER_PRESSES) { press } + release, socket.sentText.drop(1))
    }

    @Test
    fun powerOnWakesATvInNetworkStandby() = samsungTest(INFO_2020_STANDBY, PAIRED_CREDENTIALS) { tv ->
        val frames = SamsungFixtures.handshakeFrames(SamsungFixtures.load("ws-power-on-network-standby"))
        val power = tv.start { tv.controller.perform(Command.PowerOn) }
        val socket = tv.socket()
        for (frame in frames) socket.receive(WebSocketMessage.Text(frame))
        power.finish()
        assertEquals(appFrames("ws-power-on-network-standby"), commandFrames(socket))
        assertTrue(tv.datagrams.sent.isEmpty())
        assertEquals(ConnectionState.Connected, tv.controller.state.value.connection)
    }

    @Test
    fun powerOnSendsWakeOnLanWhenTheTvIsOff() = samsungTest(info = null, credentials = PAIRED_CREDENTIALS) { tv ->
        val mac = assertNotNull(MacAddress.parse(MAC))
        val power = tv.start { tv.controller.perform(Command.PowerOn) }
        repeat(SamsungWakeOnLan.REPEAT_COUNT - 1) { tv.advance(SamsungWakeOnLan.INTERVAL) }
        power.finish()
        val unicast = tv.datagrams.sent.filter { it.port == 9 }
        assertEquals(SamsungWakeOnLan.REPEAT_COUNT, unicast.size)
        assertTrue(unicast.all { it.host == HOST && it.payload == WakeOnLan.magicPacket(mac) })
        assertTrue(tv.datagrams.sent.any { it.port == 7 })
    }

    @Test
    fun powerOnWithoutAnAddressIsUnsupported() = samsungTest(info = null) { tv ->
        assertThrowsTv(TVError.Unsupported) { tv.controller.perform(Command.PowerOn) }
        assertTrue(tv.datagrams.sent.isEmpty())
    }

    @Test
    fun powerOnLeavesATvThatIsOnAlone() = samsungTest(INFO_2020, PAIRED_CREDENTIALS) { tv ->
        tv.controller.perform(Command.PowerOn)
        assertTrue(tv.datagrams.sent.isEmpty())
        assertEquals(0, tv.socketCount)
    }

    @Test
    fun aTvSwitchedOffWithItsOwnRemoteEndsAsleep() = samsungTest(INFO_2020, PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired()
        val standby = SamsungFixtures.infoBody(INFO_2020_STANDBY)
        tv.advance(SamsungTiming.STANDBY_POLL)
        assertEquals(ConnectionState.Connected, tv.controller.state.value.connection)
        tv.infoBody = standby
        tv.advance(SamsungTiming.STANDBY_POLL)
        tv.waitForConnection(ConnectionState.Asleep)
        tv.waitUntil("the socket to close") { socket.closed }
    }

    @Test
    fun anEncryptedTvErrorEndsTheSession() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired("ws-error-encrypted-tv")
        val error = SamsungFixtures.tvFrame("ws-error-encrypted-tv", "ms.error")
        socket.receive(WebSocketMessage.Text(error))
        tv.waitForConnection(ConnectionState.Failed(TVError.Unsupported))
    }

    @Test
    fun otherErrorsAndUnknownEventsKeepTheSession() = samsungTest(credentials = PAIRED_CREDENTIALS) { tv ->
        val socket = tv.connectPaired("ws-unsolicited-events")
        val error = SamsungFixtures.tvFrame("ws-error-unknown-method", "ms.error")
        val touch = SamsungFixtures.tvFrame("ws-pointer", "ms.remote.touchEnable")
        val messages = listOf(
            WebSocketMessage.Text(error), WebSocketMessage.Text("not json"),
            WebSocketMessage.Binary(Bytes.of(0xFF)), WebSocketMessage.Text(touch),
        )
        for (message in messages) socket.receive(message)
        // The reader keeps order: once touch is on, everything before it was handled.
        tv.waitForState { Capability.Pointer in it.capabilities }
        tv.controller.perform(key(RemoteKey.Home))
        assertEquals(ConnectionState.Connected, tv.controller.state.value.connection)
        // `ed.edenTV.update` asks for the app list again.
        tv.waitUntil("a second app list request") {
            socket.sentText.count { it.contains(SamsungEvent.INSTALLED_APPS_EVENT) } >= 2
        }
    }
}
