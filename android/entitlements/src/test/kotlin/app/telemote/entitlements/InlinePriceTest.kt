package app.telemote.entitlements

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Port of the iOS suite `InlinePriceTests`: an LRM keeps a trailing "$" with "US" inside Arabic sentences. */
class InlinePriceTest {
    private fun offer(price: String): SubscriptionOffer = Fixtures.annualOffer.copy(localizedPrice = price)

    @Test
    fun marksASignAfterALatinLetter() {
        for (price in SIGN_AFTER_A_LATIN_LETTER) {
            assertEquals("price \"${visible(price)}\"", price + LEFT_TO_RIGHT_MARK, offer(price).inlinePrice)
        }
    }

    @Test
    fun leavesOtherPricesAsTheyAre() {
        for (price in OTHER_PRICES) {
            assertEquals("price \"${visible(price)}\"", price, offer(price).inlinePrice)
        }
    }

    @Test
    fun addsTheMarkOnlyOnce() {
        val marked = offer("$ARABIC_DIGITS US\$").inlinePrice
        assertEquals(marked, offer(marked).inlinePrice)
    }

    @Test
    fun directionOfLettersAndMarks() {
        assertEquals(BidiStrength.LeftToRight, BidiStrength.of('U'.code))
        assertEquals(BidiStrength.RightToLeft, BidiStrength.of('\u0633'.code))
        assertEquals(BidiStrength.RightToLeft, BidiStrength.of('\u200F'.code))
        assertEquals(BidiStrength.LeftToRight, BidiStrength.of('\u200E'.code))
        assertNull(BidiStrength.of('$'.code))
        assertNull("Arabic-Indic digits set no direction", BidiStrength.of('\u0663'.code))
        assertNull(BidiStrength.of(' '.code))
    }

    private companion object {
        const val LEFT_TO_RIGHT_MARK = "\u200E"

        /** "٣٫٩٩" in Arabic-Indic digits, as the Arabic locales format 3.99. */
        const val ARABIC_DIGITS = "\u0663\u066B\u0669\u0669"

        /**
         * A currency sign after a Latin letter: Arabic formats of US, Canadian and Australian dollars (with and
         * without CLDR's leading right-to-left mark), and an English one.
         */
        val SIGN_AFTER_A_LATIN_LETTER = listOf(
            "$ARABIC_DIGITS US\$",
            "\u200F$ARABIC_DIGITS\u00A0US\$",
            "$ARABIC_DIGITS CA\$",
            "$ARABIC_DIGITS A\$",
            "US\$3.99",
        )

        /**
         * Prices without a sign after a Latin letter: no letters, a letter last, or an Arabic currency name (Saudi
         * riyal, with its trailing right-to-left mark).
         */
        val OTHER_PRICES = listOf(
            "\$3.99",
            "3,99 \$US",
            "3,99 €",
            "$ARABIC_DIGITS €",
            "₺129,99",
            "3.99 USD",
            "\u200F$ARABIC_DIGITS\u00A0\u0631.\u0633.\u200F",
            "",
        )

        /** [text] with every character outside printable ASCII written as `\uXXXX`, to name a case readably. */
        fun visible(text: String): String = text.map { char ->
            if (char in ' '..'~') "$char" else "\\u" + char.code.toString(16).uppercase().padStart(4, '0')
        }.joinToString("")
    }
}
