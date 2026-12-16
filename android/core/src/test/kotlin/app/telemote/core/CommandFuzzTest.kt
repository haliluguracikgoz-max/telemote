package app.telemote.core

import app.telemote.core.testing.mutate
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.Test

/**
 * Ported from RemoteCoreTests/CommandFuzzTests.swift. Commands come from stored macros, widgets and
 * shortcuts; MAC addresses from TVs and the saved TV list. Random, mutated and truncated input must
 * never break their parsers (a decoder may only throw [IllegalArgumentException], which includes
 * the serialization errors), and whatever they accept stays within the limits. Seeds are fixed, so a
 * failure always reproduces.
 */
class CommandFuzzTest {
    @Test
    fun mutatedCommandsDecodeOnlyWithinTheLimits() {
        val seeds = COMMANDS.map { encode(it) }
        for ((command, seed) in COMMANDS.zip(seeds)) {
            assertEquals(command, decodeCommand(seed))
        }
        val random = Random(0x7E1E_0011)
        var decoded = 0
        repeat(4_000) {
            val mutated = mutate(seeds[random.nextInt(seeds.size)], random)
            val command = decodeCommand(mutated) ?: return@repeat
            decoded += 1
            assertTrue(isWithinLimits(command), command.toString())
        }
        assertTrue(decoded > 0)
    }

    @Test
    fun mutatedPlansDecodeOnlyWithinTheLimits() {
        val seed = encode(PLAN)
        assertEquals(PLAN, decodePlan(seed))
        val random = Random(0x7E1E_0012)
        var decoded = 0
        repeat(2_000) {
            val plan = decodePlan(mutate(seed, random)) ?: return@repeat
            decoded += 1
            assertTrue(plan.steps.size <= CommandPlan.MAXIMUM_STEPS)
            for (step in plan.steps) {
                assertTrue(step.delayAfterMilliseconds in 0..CommandPlan.MAXIMUM_DELAY_MILLISECONDS)
                assertTrue(isWithinLimits(step.command), step.command.toString())
            }
        }
        assertTrue(decoded > 0)
    }

    @Test
    fun truncatedCommandsAndPlansNeverDecode() {
        for (data in COMMANDS.map { encode(it) } + encode(PLAN)) {
            for (length in 0 until data.size) {
                val prefix = data.copyOf(length)
                assertNull(decodeCommand(prefix))
                assertNull(decodePlan(prefix))
            }
        }
    }

    @Test
    fun everyLimitHoldsAtItsEdge() {
        fun decodes(json: String) = decodeCommand(json.toByteArray(Charsets.UTF_8)) != null
        fun letters(count: Int) = "a".repeat(count)
        val text = Command.Limits.MAXIMUM_TEXT_LENGTH
        val id = Command.Limits.MAXIMUM_IDENTIFIER_LENGTH
        assertTrue(decodes("""{"type":"text","text":"${letters(text)}"}"""))
        assertFalse(decodes("""{"type":"text","text":"${letters(text + 1)}"}"""))
        assertTrue(decodes("""{"type":"launchApp","id":"${letters(id)}","deepLink":"${letters(id)}"}"""))
        assertFalse(decodes("""{"type":"launchApp","id":"${letters(id + 1)}"}"""))
        assertFalse(decodes("""{"type":"launchApp","id":"a","deepLink":"${letters(id + 1)}"}"""))
        assertFalse(decodes("""{"type":"openChannel","id":"${letters(id + 1)}"}"""))
        assertTrue(decodes("""{"type":"deleteBackward","count":1000}"""))
        assertFalse(decodes("""{"type":"deleteBackward","count":1001}"""))
        assertTrue(decodes("""{"type":"pointerScroll","dx":-10000,"dy":10000}"""))
        assertFalse(decodes("""{"type":"pointerScroll","dx":0,"dy":10000.5}"""))
        assertFalse(decodes("""{"type":"pointerMove","dx":1e400,"dy":0}"""))

        fun plan(steps: Int): ByteArray {
            val step = """{"command":{"type":"pointerClick"},"delayAfterMilliseconds":60000}"""
            return """{"steps":[${List(steps) { step }.joinToString(",")}]}""".toByteArray(Charsets.UTF_8)
        }
        assertNotNull(decodePlan(plan(CommandPlan.MAXIMUM_STEPS)))
        assertNull(decodePlan(plan(CommandPlan.MAXIMUM_STEPS + 1)))
    }

    @Test
    fun randomTextParsesAsAMacOnlyWithTwelveHexDigits() {
        val unusual = listOf(
            Char(0xFF10).toString(), // A full-width zero.
            Char(0xFF21).toString(), // A full-width A.
            Char(0x0660).toString(), // An Arabic-Indic zero.
            "e" + Char(0x0301), // An e and a combining acute accent.
            "\r\n",
            String(Character.toChars(0x1F600)), // An emoji: two UTF-16 units.
        )
        val alphabet = "0123456789abcdefABCDEFgG:-. /,\t".map { it.toString() } + unusual
        val random = Random(0x7E1E_0013)
        repeat(4_000) {
            val text = (0 until random.nextInt(0, 25)).joinToString("") { alphabet[random.nextInt(alphabet.size)] }
            val mac = MacAddress.parse(text) ?: return@repeat
            assertEquals(mac, MacAddress.parse(mac.toString()), text)
            assertEquals(12, text.count(::isAsciiHexDigit), text)
            assertTrue(text.all { isAsciiHexDigit(it) || it in ":-. " }, text)
        }
    }

    @Test
    fun anySeparatorsParseButLookAlikeDigitsDoNot() {
        val digits = "0123456789abcdef"
        val separators = ":-. "
        // Full-width 0, A and f, and an Arabic-Indic zero.
        val lookAlikes = listOf(Char(0xFF10), Char(0xFF21), Char(0x0660), Char(0xFF46))
        val random = Random(0x7E1E_0014)
        repeat(1_000) {
            val bytes = random.nextBytes(6)
            val builder = StringBuilder()
            val nibbles = bytes.flatMap { listOf((it.toInt() shr 4) and 0x0F, it.toInt() and 0x0F) }
            nibbles.forEachIndexed { position, nibble ->
                if (position > 0 && random.nextInt(3) == 0) {
                    builder.append(separators[random.nextInt(separators.length)])
                }
                val digit = digits[nibble]
                builder.append(if (random.nextBoolean()) digit.uppercaseChar() else digit)
            }
            val text = builder.toString()
            assertContentEquals(bytes, MacAddress.parse(text)?.bytes, text)
            assertNull(MacAddress.parse(text + "0"), text)
            assertNull(MacAddress.parse(text.dropLast(1)), text)

            val characters = text.toCharArray()
            val positions = characters.indices.filter { isAsciiHexDigit(characters[it]) }
            characters[positions[random.nextInt(positions.size)]] = lookAlikes[random.nextInt(lookAlikes.size)]
            val lookingAlike = String(characters)
            assertNull(MacAddress.parse(lookingAlike), lookingAlike)
        }
    }

    /** Whether [character] is 0-9, a-f or A-F: never a look-alike from another script. */
    private fun isAsciiHexDigit(character: Char): Boolean =
        character in '0'..'9' || character in 'a'..'f' || character in 'A'..'F'

    private fun encode(command: Command): ByteArray =
        storedJson.encodeToString<Command>(command).toByteArray(Charsets.UTF_8)

    private fun encode(plan: CommandPlan): ByteArray =
        storedJson.encodeToString<CommandPlan>(plan).toByteArray(Charsets.UTF_8)

    private fun decodeCommand(bytes: ByteArray): Command? = try {
        storedJson.decodeFromString<Command>(bytes.toString(Charsets.UTF_8))
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun decodePlan(bytes: ByteArray): CommandPlan? = try {
        storedJson.decodeFromString<CommandPlan>(bytes.toString(Charsets.UTF_8))
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Whether [command] keeps every limit its constructor enforces (the text limit counts code points). */
    private fun isWithinLimits(command: Command): Boolean {
        val limits = Command.Limits
        fun isIdentifier(value: String) = value.isNotEmpty() && value.length <= limits.MAXIMUM_IDENTIFIER_LENGTH
        fun isDelta(value: Double) = value.isFinite() && abs(value) <= limits.MAXIMUM_POINTER_DELTA
        return when (command) {
            is Command.Text -> command.text.codePointCount(0, command.text.length) <= limits.MAXIMUM_TEXT_LENGTH
            is Command.DeleteBackward -> command.count in 1..limits.MAXIMUM_DELETE_COUNT
            is Command.SetVolume -> command.level in 0..100
            is Command.LaunchApp ->
                isIdentifier(command.id) && (command.deepLink?.length ?: 0) <= limits.MAXIMUM_IDENTIFIER_LENGTH
            is Command.SwitchInput -> isIdentifier(command.id)
            is Command.OpenChannel -> isIdentifier(command.id)
            is Command.PointerMove -> isDelta(command.dx) && isDelta(command.dy)
            is Command.PointerScroll -> isDelta(command.dx) && isDelta(command.dy)
            is Command.Key, is Command.SetMute, Command.SubmitText, Command.PowerOn, Command.PowerOff,
            Command.ScreenOff, Command.PointerClick -> true
        }
    }

    private companion object {
        val COMMANDS: List<Command> = listOf(
            Command.Key(RemoteKey.VolumeUp, KeyAction.Tap),
            Command.Key(RemoteKey.Select, KeyAction.Down),
            Command.Text("Hello, TV"),
            Command.DeleteBackward(3),
            Command.SubmitText,
            Command.SetVolume(15),
            Command.SetMute(true),
            Command.LaunchApp("netflix", deepLink = "m=1"),
            Command.LaunchApp("youtube"),
            Command.SwitchInput("HDMI_2"),
            Command.OpenChannel("7-1"),
            Command.PowerOn,
            Command.PowerOff,
            Command.ScreenOff,
            Command.PointerMove(3.5, -2.0),
            Command.PointerClick,
            Command.PointerScroll(0.0, 120.0),
        )

        val PLAN = CommandPlan(
            listOf(
                CommandPlan.Step(Command.PowerOn, delayAfterMilliseconds = 8_000),
                CommandPlan.Step(Command.SwitchInput("HDMI_2"), delayAfterMilliseconds = 500),
                CommandPlan.Step(Command.SetVolume(15)),
                CommandPlan.Step(Command.LaunchApp("netflix", deepLink = "m=1")),
                CommandPlan.Step(Command.Text("movie night")),
            ),
        )
    }
}
