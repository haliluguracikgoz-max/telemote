package app.telemote.core

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

class ContractTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun macAddressParsesEverySeparatorStyle() {
        val expected = "AA:BB:CC:0D:EE:FF"
        listOf("aa:bb:cc:0d:ee:ff", "AA-BB-CC-0D-EE-FF", "aabb.cc0d.eeff", "aabbcc0deeff").forEach {
            assertEquals(expected, MacAddress.parse(it).toString(), it)
        }
        listOf("aa:bb:cc:dd:ee", "aa:bb:cc:dd:ee:ff:00", "gg:bb:cc:dd:ee:ff", "aa_bb_cc_dd_ee_ff", "").forEach {
            assertNull(MacAddress.parse(it), it)
        }
    }

    @Test
    fun codeFormatNormalizesDigitsFromAnyScriptAndHex() {
        assertEquals("A1B2C3", CodeFormat.SIX_HEX.normalized("a1-b2 c3"))
        assertEquals("4567", CodeFormat.FOUR_DIGITS.normalized("٤٥٦٧"))
        assertEquals("ABCDEF", CodeFormat.SIX_HEX.normalized("ＡＢＣｄｅｆ"))
        assertNull(CodeFormat.FOUR_DIGITS.normalized("12a4"))
        assertNull(CodeFormat.SIX_HEX.normalized("A1B2C"))
        assertNull(CodeFormat.SIX_HEX.normalized("A1B2CG"))
    }

    @Test
    fun deviceDecodingDropsUnknownKeysAndCapabilities() {
        val stored = """{"id":"x","tvProtocol":"lg","name":"TV","host":"192.168.1.2",
            "capabilities":["dpad","hologram"],"supportedKeys":["up","teleport"],"hardwareIds":[]}"""
        val device = json.decodeFromString<TVDevice>(stored)
        assertEquals(setOf(Capability.Dpad), device.capabilities)
        assertEquals(setOf(RemoteKey.Up), device.supportedKeys)
        val damaged = json.decodeFromString<TVDevice>(stored.replace("""["up","teleport"]""", "42"))
        assertEquals(emptySet(), damaged.supportedKeys)
        assertEquals(device, json.decodeFromString<TVDevice>(json.encodeToString(device)))
    }

    @Test
    fun commandsUseTheTypeDiscriminatorAndEnforceLimits() {
        val command: Command = Command.Key(RemoteKey.VolumeUp, KeyAction.Down)
        val text = json.encodeToString(command)
        assertEquals("""{"type":"key","key":"volumeUp","action":"down"}""", text)
        assertEquals(command, json.decodeFromString<Command>(text))
        assertEquals(Command.PowerOn, json.decodeFromString<Command>("""{"type":"powerOn"}"""))
        assertFailsWith<IllegalArgumentException> { json.decodeFromString<Command>("""{"type":"setVolume","level":101}""") }
        assertFailsWith<SerializationException> { json.decodeFromString<Command>("""{"type":"teleport"}""") }
        assertFailsWith<IllegalArgumentException> { Command.Text("x".repeat(1_001)) }
    }

    @Test
    fun backoffGrowsAndCaps() {
        val backoff = ExponentialBackoff(initial = 250.milliseconds, maximum = 2.seconds, jitter = 0.0)
        assertEquals(250.milliseconds, backoff.delay(1))
        assertEquals(500.milliseconds, backoff.delay(2))
        assertEquals(2.seconds, backoff.delay(10))
        assertEquals(2.seconds, backoff.delay(Int.MAX_VALUE))
    }

    @Test
    fun credentialsNeverPrintSecrets() {
        val text = DeviceCredentials(token = "secret-token", clientKey = "secret-key").toString()
        assertEquals(false, text.contains("secret"))
    }
}
