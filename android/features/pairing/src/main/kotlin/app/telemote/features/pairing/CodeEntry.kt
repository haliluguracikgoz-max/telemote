package app.telemote.features.pairing

import app.telemote.core.CodeFormat

/**
 * The pairing code as the user types or pastes it.
 *
 * Digits from any script (Arabic-Indic, Devanagari, full-width...) and lower-case or full-width hex
 * letters become the canonical form the TV expects (ASCII digits, upper-case `A`-`F`), using the
 * same locale-independent rules as [CodeFormat.normalized], so Turkish dotted and dotless `i` never
 * matter. Spaces and dashes are dropped; any other character is rejected and flagged so the screen
 * can show a hint. Input beyond the code's length is ignored.
 *
 * [toString] shows only counts: a code never reaches a log.
 */
class CodeEntry(val format: CodeFormat, input: String = "") {
    /** Canonical characters typed so far, at most `format.length`. */
    val characters: String

    /** The last edit contained characters outside the code's alphabet. */
    val hasRejectedInput: Boolean

    init {
        val single = CodeFormat(1, format.alphabet)
        val result = StringBuilder()
        var rejected = false
        var offset = 0
        while (offset < input.length) {
            val codePoint = input.codePointAt(offset)
            offset += Character.charCount(codePoint)
            if (isSeparator(codePoint)) {
                continue
            }
            val canonical = single.normalized(String(Character.toChars(codePoint)))
            if (canonical == null) {
                rejected = true
                continue
            }
            if (result.length < format.length) {
                result.append(canonical)
            }
        }
        characters = result.toString()
        hasRejectedInput = rejected
    }

    /** The complete code, ready to send, or null while characters are missing. */
    val code: String? get() = format.normalized(characters)

    val isComplete: Boolean get() = code != null

    /** How many characters are still missing. */
    val remainingCount: Int get() = maxOf(0, format.length - characters.length)

    /** The entry for [input]: the text field's new content or a pasted string. */
    fun updated(input: String): CodeEntry = CodeEntry(format, input)

    override fun equals(other: Any?): Boolean =
        other is CodeEntry &&
            other.format == format &&
            other.characters == characters &&
            other.hasRejectedInput == hasRejectedInput

    override fun hashCode(): Int = (format.hashCode() * 31 + characters.hashCode()) * 31 + hasRejectedInput.hashCode()

    override fun toString(): String =
        "CodeEntry(length: ${format.length}, typed: ${characters.length}, rejected: $hasRejectedInput)"

    internal companion object {
        private const val MINUS_SIGN = 0x2212
        private const val NEXT_LINE = 0x0085

        /** Spaces and dashes people type or paste between groups ("A1B 2C3", "A1B-2C3", "A1B–2C3"). */
        fun isSeparator(codePoint: Int): Boolean =
            Character.isWhitespace(codePoint) ||
                Character.isSpaceChar(codePoint) ||
                codePoint == NEXT_LINE ||
                Character.getType(codePoint) == Character.DASH_PUNCTUATION.toInt() ||
                codePoint == MINUS_SIGN
    }
}
