package app.telemote.protocols.androidtv

import app.telemote.core.Capability
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.core.VolumeState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemoteSessionTest {
    private fun RemoteSession.receive(ids: List<String>): List<String> = ids.flatMap { id ->
        receive(RemoteMessage.decode(AndroidTvFixtures.controlMessage(id).payload)).map { it.serialized().toHex() }
    }

    private fun connectedSession(features: Int = 639): RemoteSession {
        val session = RemoteSession(RemoteSession.ClientInfo.TELEMOTE)
        session.receive(RemoteMessage(configure = RemoteConfigure(code1 = features)))
        session.receive(RemoteMessage(start = RemoteStart(started = true)))
        return session
    }

    @Test
    fun theTypicalSequenceGetsTheFixtureReplies() {
        val file = AndroidTvFixtures.controlFile()
        val session = RemoteSession(RemoteSession.ClientInfo.TELEMOTE)
        val replies = ArrayList<String>()
        val expected = ArrayList<String>()
        for (id in file.typicalSequence) {
            val fixture = file.messages.first { it.id == id }
            if (fixture.isFromTv) {
                replies += session.receive(RemoteMessage.decode(fixture.payload)).map { it.serialized().toHex() }
            } else {
                expected += fixture.payloadHex
            }
        }
        assertEquals(expected, replies)
        assertTrue(session.isReady)
        assertEquals(true, session.isPoweredOn)
        assertEquals(RemoteFeatures.REQUESTED, session.negotiated)
        val state = session.controllerState(ConnectionState.Connected)
        val expectedCapabilities = setOf(
            Capability.Dpad,
            Capability.Volume,
            Capability.Mute,
            Capability.Keyboard,
            Capability.AppLaunch,
            Capability.DeepLink,
        )
        assertTrue(state.capabilities.containsAll(expectedCapabilities))
        assertFalse(Capability.AbsoluteVolume in state.capabilities)
        assertFalse(Capability.AppList in state.capabilities)
        assertFalse(Capability.PowerOn in state.capabilities)
        // No input key, list or switch: Remote v2 cannot read a TV's inputs (androidtv.md §7.9, #27).
        assertFalse(Capability.InputList in state.capabilities)
        assertFalse(Capability.InputSwitch in state.capabilities)
        assertNull(state.currentInputId)
        assertEquals(AndroidKeyCode.supportedKeys, state.supportedKeys)
        assertEquals(AndroidKeyCode.supportedKeys, state.holdableKeys)
        assertEquals(VolumeState(level = 10, isMuted = false), state.volume)
        assertEquals("com.google.android.youtube.tv", state.foregroundAppId)
    }

    @Test
    fun featuresAreWhatBothSidesSupport() {
        // A TV without PING (622, wiki capture): no ping bit, the rest stays.
        val session = connectedSession(features = 622)
        val withoutPing = RemoteFeatures.KEY + RemoteFeatures.IME + RemoteFeatures.POWER + RemoteFeatures.VOLUME +
            RemoteFeatures.APP_LINK
        assertEquals(withoutPing, session.negotiated)
        // A TV with keys only: no keyboard, no app links.
        val keysOnly = connectedSession(features = 3)
        assertEquals(RemoteFeatures.PING + RemoteFeatures.KEY, keysOnly.negotiated)
        val state = keysOnly.controllerState(ConnectionState.Connected)
        assertFalse(Capability.Keyboard in state.capabilities)
        assertFalse(Capability.AppLaunch in state.capabilities)
        assertTrue(Capability.Dpad in state.capabilities)
        // Before the TV's configure nothing is negotiated.
        val fresh = RemoteSession(RemoteSession.ClientInfo.TELEMOTE)
        assertTrue(fresh.negotiated.isEmpty())
        assertTrue(fresh.controllerState(ConnectionState.Connecting).supportedKeys.isEmpty())
    }

    @Test
    fun setActiveAnswersWithTheNegotiatedBits() {
        val session = connectedSession(features = 622)
        val replies = session.receive(RemoteMessage(setActive = RemoteSetActive()))
        assertEquals(listOf(RemoteMessage(setActive = RemoteSetActive(active = 614))), replies)
    }

    @Test
    fun pingsAreAnsweredWithVal1() {
        val session = connectedSession()
        val replies = session.receive(RemoteMessage(pingRequest = RemotePingRequest(val1 = -7, val2 = 99)))
        assertEquals(listOf(RemoteMessage(pingResponse = RemotePingResponse(val1 = -7))), replies)
    }

    @Test
    fun volumeReportsBecomePercentages() {
        fun level(value: UInt, maximum: UInt, muted: Boolean = false): VolumeState? =
            RemoteSession.volumeState(RemoteSetVolumeLevel(volumeMax = maximum, volumeLevel = value, volumeMuted = muted))
        assertEquals(VolumeState(level = 74, isMuted = false), level(74u, 100u))
        assertEquals(VolumeState(level = 47, isMuted = false), level(7u, 15u))
        assertEquals(VolumeState(level = 100, isMuted = true), level(30u, 15u, muted = true))
        assertNull(level(5u, 0u))
        assertEquals(VolumeState(level = 100, isMuted = false), level(UInt.MAX_VALUE, UInt.MAX_VALUE))
    }

    @Test
    fun aReportWithoutMaximumShowsNoVolume() {
        val session = connectedSession()
        session.receive(listOf("tv2c_volume"))
        assertEquals(10, session.volume?.level)
        session.receive(RemoteMessage.decode(hexBytes("92030f0809100a1a0754504d313731452001")))
        assertNull(session.volume)
    }

    @Test
    fun remoteStartTracksPower() {
        val session = connectedSession()
        session.receive(listOf("tv2c_start_off"))
        assertEquals(false, session.isPoweredOn)
        session.receive(listOf("tv2c_start_on"))
        assertEquals(true, session.isPoweredOn)
    }

    @Test
    fun imeCountersFollowTheTextField() {
        val session = connectedSession()
        session.receive(listOf("tv2c_ime_key_inject_text_field", "tv2c_ime_batch_edit_decoy"))
        assertTrue(session.isTextInputFocused)
        assertEquals(5, session.ime.imeCounter)
        assertEquals(68, session.ime.fieldCounter)
        assertEquals("com.google.android.katniss", session.foregroundAppId)
        session.receive(listOf("tv2c_ime_show_request"))
        assertEquals(71, session.ime.fieldCounter)
        // A new app without a text field: its counters are zero, so the decoy values count.
        session.receive(listOf("tv2c_ime_key_inject_app", "tv2c_ime_batch_edit_decoy"))
        assertFalse(session.isTextInputFocused)
        assertEquals(1, session.ime.imeCounter)
        assertEquals(3, session.ime.fieldCounter)
    }

    @Test
    fun typedTextIsNeverPrinted() {
        val status = RemoteTextFieldStatus(counterField = 1, value = "hunter2")
        val edit = RemoteImeObject(start = 7, end = 7, value = "hunter2")
        assertFalse("hunter2" in status.toString())
        assertFalse("hunter2" in edit.toString())
        assertFalse("hunter2" in RemoteMessage(imeShowRequest = RemoteImeShowRequest(status)).toString())
    }
}

class CommandEncoderTest {
    private fun session(features: Int = 639, volume: String? = "tv2c_volume"): RemoteSession {
        val session = RemoteSession(RemoteSession.ClientInfo.TELEMOTE)
        session.receive(RemoteMessage(configure = RemoteConfigure(code1 = features)))
        session.receive(RemoteMessage(start = RemoteStart(started = true)))
        if (volume != null) session.receive(RemoteMessage.decode(AndroidTvFixtures.controlMessage(volume).payload))
        return session
    }

    private fun hex(command: Command, session: RemoteSession): List<String> =
        CommandEncoder.messages(command, session).map { it.serialized().toHex() }

    private fun assertUnsupported(message: String? = null, block: () -> Unit) {
        assertEquals(TVError.Unsupported, assertFailsWith<TVError>(message) { block() }, message)
    }

    @Test
    fun keysUseShortAndLongPresses() {
        val session = session()
        assertEquals(listOf("520408131003"), hex(Command.Key(RemoteKey.Up, KeyAction.Tap), session))
        assertEquals(listOf("520408171001"), hex(Command.Key(RemoteKey.Select, KeyAction.Down), session))
        assertEquals(listOf("520408171002"), hex(Command.Key(RemoteKey.Select, KeyAction.Up), session))
        assertEquals(listOf("520508a6011003"), hex(Command.Key(RemoteKey.ChannelUp, KeyAction.Tap), session))
        assertEquals(listOf("520408541003"), hex(Command.Key(RemoteKey.Search, KeyAction.Tap), session))
    }

    @Test
    fun keysWithoutATvCodeAreUnsupported() {
        val session = session()
        for (key in listOf(RemoteKey.Exit, RemoteKey.PreviousChannel, RemoteKey.PowerOn, RemoteKey.PowerOff, RemoteKey.Input)) {
            val command = Command.Key(key, KeyAction.Tap)
            assertFalse(CommandEncoder.isEverSupported(command), "$key")
            assertUnsupported("$key") { CommandEncoder.messages(command, session) }
        }
    }

    @Test
    fun textGoesInOneBatchEditWithUtf16Positions() {
        val session = session()
        for (id in listOf("tv2c_ime_key_inject_text_field", "tv2c_ime_batch_edit_decoy")) {
            session.receive(RemoteMessage.decode(AndroidTvFixtures.controlMessage(id).payload))
        }
        val first = AndroidTvFixtures.controlMessage("c2tv_ime_batch_edit").payloadHex
        assertEquals(listOf(first), hex(Command.Text("stranger"), session))
        session.receive(RemoteMessage.decode(AndroidTvFixtures.controlMessage("tv2c_ime_show_request").payload))
        val unicode = AndroidTvFixtures.controlMessage("c2tv_ime_batch_edit_unicode").payloadHex
        assertEquals(listOf(unicode), hex(Command.Text("Şeker 🍬"), session))
        assertTrue(hex(Command.Text(""), session).isEmpty())
        // `Command.Text` refuses longer text when it is made, so the encoder's own check is tested directly.
        val tooLong = "a".repeat(Command.Limits.MAXIMUM_TEXT_LENGTH + 1)
        assertUnsupported { CommandEncoder.textEdit(tooLong, session.ime) }
        assertFailsWith<IllegalArgumentException> { Command.Text(tooLong) }
    }

    @Test
    fun deletingAndSubmittingUseKeys() {
        val session = session()
        assertEquals(List(3) { "520408431003" }, hex(Command.DeleteBackward(3), session))
        val maximum = Command.Limits.MAXIMUM_DELETE_COUNT
        assertEquals(maximum, hex(Command.DeleteBackward(maximum), session).size)
        // iOS clamps -2 and 5000 in the encoder; `Command.DeleteBackward` refuses them when it is made.
        assertFailsWith<IllegalArgumentException> { Command.DeleteBackward(-2) }
        assertFailsWith<IllegalArgumentException> { Command.DeleteBackward(5_000) }
        assertEquals(listOf("520408421003"), hex(Command.SubmitText, session))
    }

    @Test
    fun muteTogglesOnlyWhenTheStateDiffers() {
        val session = session()
        assertEquals(listOf("520508a4011003"), hex(Command.SetMute(true), session))
        assertTrue(hex(Command.SetMute(false), session).isEmpty())
        val unknown = session(volume = null)
        assertUnsupported { CommandEncoder.messages(Command.SetMute(true), unknown) }
    }

    @Test
    fun powerUsesThePowerKeyOnlyWhenNeeded() {
        val session = session()
        assertTrue(hex(Command.PowerOn, session).isEmpty())
        assertEquals(listOf("5204081a1003"), hex(Command.PowerOff, session))
        session.receive(RemoteMessage(start = RemoteStart(started = false)))
        assertEquals(listOf("5204081a1003"), hex(Command.PowerOn, session))
        assertTrue(hex(Command.PowerOff, session).isEmpty())
    }

    @Test
    fun appsLaunchThroughLinks() {
        val session = session()
        val market = AndroidTvFixtures.controlMessage("c2tv_app_link_market").payloadHex
        val https = AndroidTvFixtures.controlMessage("c2tv_app_link_https").payloadHex
        val link = "https://www.youtube.com/results?search_query=telemote"
        assertEquals(listOf(market), hex(Command.LaunchApp("com.google.android.youtube.tv"), session))
        assertEquals(listOf(https), hex(Command.LaunchApp("com.google.android.youtube.tv", deepLink = link), session))
        assertEquals(listOf(https), hex(Command.LaunchApp(link), session))
        // `Command.LaunchApp` refuses an empty id when it is made, so the encoder's own check is tested directly.
        assertUnsupported { CommandEncoder.appLink(id = "", deepLink = null) }
        assertFailsWith<IllegalArgumentException> { Command.LaunchApp("") }
    }

    @Test
    fun featuresTheTvLacksAreUnsupported() {
        val keysOnly = session(features = 3)
        for (command in listOf(Command.Text("hi"), Command.LaunchApp("com.example"))) {
            assertUnsupported("$command") { CommandEncoder.messages(command, keysOnly) }
        }
        val nothing = RemoteSession(RemoteSession.ClientInfo.TELEMOTE)
        assertUnsupported { CommandEncoder.messages(Command.Key(RemoteKey.Up, KeyAction.Tap), nothing) }
    }

    @Test
    fun commandsRemoteV2CannotSendAreUnsupported() {
        val session = session()
        val commands = listOf(
            Command.SetVolume(10),
            Command.SwitchInput("hdmi1"),
            Command.OpenChannel("1"),
            Command.ScreenOff,
            Command.PointerMove(1.0, 1.0),
            Command.PointerClick,
            Command.PointerScroll(0.0, 1.0),
        )
        for (command in commands) {
            assertFalse(CommandEncoder.isEverSupported(command), "$command")
            assertUnsupported("$command") { CommandEncoder.messages(command, session) }
        }
    }
}
