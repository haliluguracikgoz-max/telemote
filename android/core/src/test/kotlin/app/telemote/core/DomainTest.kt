package app.telemote.core

import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

/** Ported from RemoteCoreTests/DomainTests.swift: MAC addresses, commands, pairing codes and credentials. */
class DomainTest {
    // MAC addresses

    @ParameterizedTest
    @ValueSource(strings = ["aa:bb:cc:dd:ee:0f", "AA-BB-CC-DD-EE-0F", "aabb.ccdd.ee0f", "aabbccddee0f"])
    fun macAddressesParseInTheCommonFormats(text: String) {
        val mac = checkNotNull(MacAddress.parse(text))
        val expected = intArrayOf(0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0x0F).map { it.toByte() }.toByteArray()
        assertContentEquals(expected, mac.bytes)
        assertEquals("AA:BB:CC:DD:EE:0F", mac.toString())
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "aa:bb:cc:dd:ee", "aa:bb:cc:dd:ee:ff:00", "aa:bb:cc:dd:ee:gg", "aa/bb/cc/dd/ee/ff"])
    fun malformedMacAddressesAreRefused(text: String) {
        assertNull(MacAddress.parse(text))
    }

    @Test
    fun macAddressesRoundTripThroughJson() {
        val mac = checkNotNull(MacAddress.parse("01:23:45:67:89:ab"))
        val text = storedJson.encodeToString<MacAddress>(mac)
        assertEquals("\"01:23:45:67:89:AB\"", text)
        assertEquals(mac, storedJson.decodeFromString<MacAddress>(text))
    }

    // Commands

    @ParameterizedTest
    @MethodSource("commands")
    fun commandsRoundTripThroughJson(command: Command) {
        assertEquals(command, storedJson.decodeFromString<Command>(storedJson.encodeToString<Command>(command)))
    }

    @Test
    fun commandsUseAStableWireFormat() {
        val command = storedJson.decodeFromString<Command>("""{"type":"key","key":"volumeUp"}""")
        assertEquals(Command.Key(RemoteKey.VolumeUp, KeyAction.Tap), command)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            """{"type":"setVolume","level":101}""",
            """{"type":"setVolume","level":-1}""",
            """{"type":"deleteBackward","count":0}""",
            """{"type":"launchApp","id":""}""",
            """{"type":"pointerMove","dx":1e9,"dy":0}""",
            """{"type":"teleport"}""",
            """{"type":"key","key":"selfDestruct"}""",
            "{}",
            "[]",
        ],
    )
    fun invalidCommandsAreRefused(json: String) {
        assertFailsWith<IllegalArgumentException> { storedJson.decodeFromString<Command>(json) }
    }

    @Test
    fun oversizedTextIsRefused() {
        val json = """{"type":"text","text":"${"a".repeat(1_001)}"}"""
        assertFailsWith<IllegalArgumentException> { storedJson.decodeFromString<Command>(json) }
    }

    @Test
    fun plansRoundTripAndEnforceLimits() {
        val plan = CommandPlan(
            listOf(
                CommandPlan.Step(Command.PowerOn, delayAfterMilliseconds = 8_000),
                CommandPlan.Step(Command.SwitchInput("HDMI_2")),
                CommandPlan.Step(Command.SetVolume(15)),
            ),
        )
        assertEquals(plan, storedJson.decodeFromString<CommandPlan>(storedJson.encodeToString(plan)))

        val tooSlow = """{"steps":[{"command":{"type":"powerOn"},"delayAfterMilliseconds":60001}]}"""
        assertFailsWith<IllegalArgumentException> { storedJson.decodeFromString<CommandPlan>(tooSlow) }
    }

    @Test
    fun digitsMapToNumberPadKeys() {
        assertEquals(RemoteKey.Digit0, RemoteKey.digit(0))
        assertEquals(RemoteKey.Digit9, RemoteKey.digit(9))
        assertNull(RemoteKey.digit(10))
        assertNull(RemoteKey.digit(-1))
        assertTrue(RemoteKey.VolumeUp.repeatsWhileHeld)
        assertFalse(RemoteKey.Power.repeatsWhileHeld)
    }

    // Pairing codes

    @Test
    fun hexCodesAreNormalized() {
        assertEquals("A1B2C3", CodeFormat.SIX_HEX.normalized("a1 b2-c3"))
        assertNull(CodeFormat.SIX_HEX.normalized("A1B2C"))
        assertNull(CodeFormat.SIX_HEX.normalized("A1B2CG"))
    }

    @Test
    fun digitsFromAnyScriptAreAccepted() {
        val arabic = String(intArrayOf(0x0664, 0x0665, 0x0666, 0x0667), 0, 4)
        assertEquals("4567", CodeFormat.FOUR_DIGITS.normalized(arabic))
        assertEquals("1234", CodeFormat.FOUR_DIGITS.normalized("12 34"))
        assertNull(CodeFormat.FOUR_DIGITS.normalized("12a4"))
    }

    @Test
    fun theTurkishDottedIIsNeverAHexDigit() {
        // "i" is never a hex digit, in any locale.
        assertNull(CodeFormat.SIX_HEX.normalized("ABCDEi"))
    }

    // Credentials

    @Test
    fun credentialTextNeverShowsSecrets() {
        val credentials = DeviceCredentials(token = "secret-token", clientKey = "secret-key")
        val rendered = listOf(
            credentials.toString(),
            "$credentials",
            listOf(credentials).toString(),
            mapOf(DeviceId("tv-1") to credentials).toString(),
        )
        for (text in rendered) {
            assertFalse("secret" in text, text)
        }
    }

    @Test
    fun theInMemoryStoreSavesAndDeletes() = runTest {
        val store = InMemoryCredentialStore()
        val id = DeviceId.random()
        store.setCredentials(DeviceCredentials(token = "t"), id)
        assertEquals("t", store.credentials(id)?.token)
        store.setCredentials(null, id)
        assertNull(store.credentials(id))
    }

    companion object {
        @JvmStatic
        fun commands(): List<Command> = listOf(
            Command.Key(RemoteKey.VolumeUp, KeyAction.Tap),
            Command.Key(RemoteKey.Select, KeyAction.Down),
            Command.Text("Hello, d" + Char(0x00FC) + "nya " + Char(0x0663)),
            Command.DeleteBackward(3),
            Command.SubmitText,
            Command.SetVolume(15),
            Command.SetMute(true),
            Command.LaunchApp("12"),
            Command.LaunchApp("netflix", deepLink = "content-id-1"),
            Command.SwitchInput("HDMI_2"),
            Command.OpenChannel("7-1"),
            Command.PowerOn,
            Command.PowerOff,
            Command.ScreenOff,
            Command.PointerMove(1.5, -2.0),
            Command.PointerClick,
            Command.PointerScroll(0.0, 12.0),
        )
    }
}
