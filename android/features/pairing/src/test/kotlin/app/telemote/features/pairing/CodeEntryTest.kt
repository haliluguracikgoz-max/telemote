package app.telemote.features.pairing

import app.telemote.core.CodeFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeEntryTest {
    @Test
    fun `lower-case hex becomes upper-case and completes the code`() {
        val entry = CodeEntry(CodeFormat.SIX_HEX, "a1b2c3")
        assertEquals("A1B2C3", entry.characters)
        assertTrue(entry.isComplete)
        assertEquals("A1B2C3", entry.code)
        assertFalse(entry.hasRejectedInput)
    }

    @Test
    fun `digits from any script and full-width letters are converted`() {
        assertEquals("123ABC", CodeEntry(CodeFormat.SIX_HEX, "١٢٣abc").code)
        assertEquals("456DEF", CodeEntry(CodeFormat.SIX_HEX, "۴۵۶DEF").code)
        assertEquals("ABC123", CodeEntry(CodeFormat.SIX_HEX, "ＡＢＣ１２３").code)
        assertEquals("4567", CodeEntry(CodeFormat.FOUR_DIGITS, "٤٥٦٧").code)
        assertEquals("1234", CodeEntry(CodeFormat.FOUR_DIGITS, "१२३४").code)
    }

    @Test
    fun `spaces and dashes between groups are ignored`() {
        for (input in listOf("A1B 2C3", "a1b-2c3", "A1B–2C3", "A1B−2C3", " a1b2c3 ", "A1B 2C3", "A1B 2C3")) {
            val entry = CodeEntry(CodeFormat.SIX_HEX, input)
            assertEquals("input $input", "A1B2C3", entry.code)
            assertFalse("input $input", entry.hasRejectedInput)
        }
    }

    @Test
    fun `characters outside the alphabet are rejected and flagged`() {
        val entry = CodeEntry(CodeFormat.SIX_HEX, "A1G2")
        assertEquals("A12", entry.characters)
        assertTrue(entry.hasRejectedInput)
        assertFalse(entry.isComplete)
        assertEquals(3, entry.remainingCount)

        val digits = CodeEntry(CodeFormat.FOUR_DIGITS, "12a4")
        assertEquals("124", digits.characters)
        assertTrue(digits.hasRejectedInput)
    }

    @Test
    fun `Turkish dotted and dotless i are never hex letters, and a-f map without locale rules`() {
        val entry = CodeEntry(CodeFormat.SIX_HEX, "ıİiIabcdef")
        assertEquals("ABCDEF", entry.characters)
        assertTrue(entry.hasRejectedInput)
    }

    @Test
    fun `input beyond the code length is ignored`() {
        val entry = CodeEntry(CodeFormat.SIX_HEX, "A1B2C3D4")
        assertEquals("A1B2C3", entry.characters)
        assertEquals(0, entry.remainingCount)
    }

    @Test
    fun `updating replaces the previous content and clears the rejection flag`() {
        var entry = CodeEntry(CodeFormat.SIX_HEX, "zz")
        assertTrue(entry.hasRejectedInput)
        entry = entry.updated("ab")
        assertEquals("AB", entry.characters)
        assertFalse(entry.hasRejectedInput)
        entry = entry.updated("")
        assertTrue(entry.characters.isEmpty())
        assertEquals(6, entry.remainingCount)
    }

    @Test
    fun `emoji, surrogates and control characters are rejected without throwing`() {
        val entry = CodeEntry(CodeFormat.SIX_HEX, "1😀\uD800\u0000​2")
        assertEquals("12", entry.characters)
        assertTrue(entry.hasRejectedInput)
    }

    @Test
    fun `the description never shows the code`() {
        val entry = CodeEntry(CodeFormat.SIX_HEX, "C0FFEE")
        assertFalse(entry.toString().contains("C0FFEE"))
        assertEquals(CodeEntry(CodeFormat.SIX_HEX, "c0ffee"), entry)
    }

    @Test
    fun `random input never throws and never exceeds the length`() {
        val random = kotlin.random.Random(42)
        repeat(2_000) {
            val input = buildString {
                repeat(random.nextInt(0, 12)) { appendCodePoint(random.nextInt(0, 0x30000)) }
            }
            for (format in listOf(CodeFormat.SIX_HEX, CodeFormat.FOUR_DIGITS)) {
                val entry = CodeEntry(format, input)
                assertTrue(entry.characters.length <= format.length)
                assertTrue(entry.characters.all { it in "0123456789ABCDEF" })
            }
        }
    }
}
