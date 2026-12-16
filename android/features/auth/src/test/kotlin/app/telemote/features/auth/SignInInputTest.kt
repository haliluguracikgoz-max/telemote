package app.telemote.features.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SignInInputTest {
    @Test
    fun codesNormalizeLikeCodeFormat() {
        val cases = listOf(
            "482913" to "482913",
            "482 913" to "482913",
            "482-913" to "482913",
            " 4 8 2 9 1 3 " to "482913",
            "٤٨٢٩١٣" to "482913",
            "۴۸۲۹۱۳" to "482913",
            "４８２９１３" to "482913",
            "48291" to null,
            "4829134" to null,
            "48291a" to null,
            "" to null,
        )
        for ((input, expected) in cases) {
            assertEquals(input, expected, SignInCode.normalized(input))
        }
    }

    private data class CodeEdit(val previous: String, val input: String, val kept: String)

    @Test
    fun theCodeFieldKeepsOnlyTheCode() {
        val edits = listOf(
            CodeEdit(previous = "", input = "4", kept = "4"),
            CodeEdit(previous = "4", input = "4a", kept = "4"),
            CodeEdit(previous = "48291", input = "482913", kept = "482913"),
            CodeEdit(previous = "482913", input = "4829137", kept = "482913"),
            CodeEdit(previous = "", input = "Your code: ٤٨٢٩١٣. It expires in 10 minutes.", kept = "482913"),
            CodeEdit(previous = "", input = "Code 482 913", kept = "482913"),
            CodeEdit(previous = "12", input = "12482913", kept = "482913"),
            CodeEdit(previous = "1", input = "1482913", kept = "482913"),
            CodeEdit(previous = "", input = "123 456 789", kept = "123456"),
            CodeEdit(previous = "", input = "no digits", kept = ""),
        )
        for (edit in edits) {
            assertEquals("${edit.previous} -> ${edit.input}", edit.kept, SignInCode.sanitized(edit.input, previous = edit.previous))
        }
    }

    @Test
    fun otherLengthsWork() {
        assertEquals("1234", SignInCode.normalized("1234", length = 4))
        assertEquals("1234", SignInCode.sanitized("123456", length = 4))
        assertEquals("", SignInCode.sanitized("123456", length = -1))
    }

    @Test
    fun surrogatePairDigitsCount() {
        // Mathematical bold digits (U+1D7CE...) are decimal digits outside the Basic Multilingual Plane.
        assertEquals("482913", SignInCode.normalized("𝟒𝟖𝟐𝟗𝟏𝟑"))
    }

    @Test
    fun plausibleAddressesPass() {
        val cases = listOf(
            "user@example.com" to "user@example.com",
            "  User@Example.com \n" to "User@Example.com",
            "first.last+tag@mail.example.org" to "first.last+tag@mail.example.org",
            "a@b.co" to "a@b.co",
        )
        for ((input, expected) in cases) {
            assertEquals(input, expected, EmailAddress.validated(input))
        }
    }

    @Test
    fun implausibleAddressesFail() {
        val cases = listOf(
            "",
            "user",
            "user@",
            "@example.com",
            "user@example",
            "user@example.c",
            "user@@example.com",
            "us er@example.com",
            ".user@example.com",
            "user.@example.com",
            "user@.example.com",
            "user@example..com",
            "user@-example.com",
            "user@example-.com",
            "a".repeat(65) + "@example.com",
            "user@" + "a".repeat(64) + ".com",
            "user@" + "abcdefghi.".repeat(25) + "com",
            "user x@example.com",
            "user @example.com",
        )
        for (input in cases) {
            assertNull(input, EmailAddress.validated(input))
        }
    }
}
