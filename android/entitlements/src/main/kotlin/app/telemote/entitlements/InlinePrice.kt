package app.telemote.entitlements

/**
 * [SubscriptionOffer.localizedPrice], ready to go inside a sentence (a `{price}` placeholder) in every
 * language.
 *
 * Arabic storefronts that price in US dollars format the price as "٣٫٩٩ US$": a weak "$" right after the
 * Latin "US". Inside an Arabic sentence the bidi algorithm gives that "$" the sentence's right-to-left
 * direction and draws it before "US" ("$US ٣٫٩٩"). A LEFT-TO-RIGHT MARK after the price keeps the sign
 * with "US", and the number keeps its Arabic place.
 *
 * The mark is added only when the price's last letter is a left-to-right one with something after it. A
 * price without letters ("$3.99") stays as it is, so the mark never becomes a sentence's first strong
 * character, which would turn the whole line left-to-right.
 */
val SubscriptionOffer.inlinePrice: String get() = inlinePrice(localizedPrice)

/** [SubscriptionOffer.inlinePrice] for a formatted price. */
fun inlinePrice(localizedPrice: String): String {
    val codePoints = localizedPrice.codePoints().toArray()
    val last = codePoints.indexOfLast { BidiStrength.of(it) != null }
    if (last < 0) return localizedPrice
    if (BidiStrength.of(codePoints[last]) != BidiStrength.LeftToRight) return localizedPrice
    val hasTrailingText = (last + 1 until codePoints.size).any { !isWhiteSpace(codePoints[it]) }
    return if (hasTrailingText) localizedPrice + LEFT_TO_RIGHT_MARK else localizedPrice
}

private const val LEFT_TO_RIGHT_MARK = "\u200E"

/**
 * Unicode's White_Space property, as Swift's `Character.isWhitespace` checks it. Java's checks differ: they
 * count the information separators U+001C to U+001F and miss NEXT LINE (U+0085).
 */
private fun isWhiteSpace(codePoint: Int): Boolean = when (codePoint) {
    in 0x0009..0x000D, 0x0020, 0x0085, 0x00A0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000 ->
        true
    else -> false
}

/**
 * The direction a character sets in the Unicode bidi algorithm, as far as a price needs it: letters and the
 * directional marks. Digits, currency signs, punctuation and spaces set none.
 */
internal enum class BidiStrength {
    LeftToRight,
    RightToLeft,
    ;

    companion object {
        fun of(codePoint: Int): BidiStrength? = when (codePoint) {
            // LEFT-TO-RIGHT MARK
            0x200E -> LeftToRight
            // RIGHT-TO-LEFT MARK, ARABIC LETTER MARK
            0x200F, 0x061C -> RightToLeft
            else -> when {
                !Character.isAlphabetic(codePoint) -> null
                isRightToLeftScript(codePoint) -> RightToLeft
                else -> LeftToRight
            }
        }

        /** Hebrew, Arabic, Syriac, Thaana, NKo, Samaritan and Mandaic, with their presentation forms. */
        private fun isRightToLeftScript(codePoint: Int): Boolean =
            codePoint in 0x0590..0x08FF || codePoint in 0xFB1D..0xFDFF || codePoint in 0xFE70..0xFEFF
    }
}
