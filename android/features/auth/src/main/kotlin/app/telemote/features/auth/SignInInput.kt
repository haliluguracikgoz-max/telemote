package app.telemote.features.auth

/** The emailed sign-in code: a fixed number of digits. */
object SignInCode {
    /** Digits in a code unless the server says otherwise. */
    const val DEFAULT_LENGTH = 6

    /**
     * The code in canonical form (ASCII digits), or null when it does not have exactly [length]
     * digits. Same rules as the iOS app: decimal digits from any script count (Arabic-Indic ٤٥٦,
     * Persian ۴۵۶, full-width ４５６), spaces and hyphens are ignored, and anything else fails. The
     * mapping never depends on the locale.
     */
    fun normalized(input: String, length: Int = DEFAULT_LENGTH): String? {
        val result = StringBuilder()
        for (codePoint in input.codePoints().toArray()) {
            if (isWhitespace(codePoint) || codePoint == '-'.code) continue
            result.append(asciiDigit(codePoint) ?: return null)
        }
        return result.toString().takeIf { it.length == length }
    }

    /**
     * What the code field keeps when its text changes from [previous] to [input]: ASCII digits only,
     * at most [length].
     * - Text holding exactly one run of [length] digits ("Your code: 482913. It expires in 10
     *   minutes.") keeps that run.
     * - A whole code pasted or autofilled after the digits the field held keeps the new code.
     * - Otherwise the first [length] digits stay (typing into a full field changes nothing).
     */
    fun sanitized(input: String, length: Int = DEFAULT_LENGTH, previous: String = ""): String {
        val count = length.coerceAtLeast(0)
        normalized(input, count)?.let { return it }
        val runs = digitRuns(input)
        val exact = runs.filter { it.length == count }
        if (exact.size == 1) return exact.single()
        val digits = runs.joinToString("")
        if (previous.isNotEmpty() && digits.startsWith(previous) && digits.length - previous.length >= count) {
            return digits.takeLast(count)
        }
        return digits.take(count)
    }

    /** The ASCII digit for a decimal digit from any script, else null. */
    internal fun asciiDigit(codePoint: Int): Char? {
        val value = Character.digit(codePoint, 10)
        return if (value in 0..9) '0' + value else null
    }

    private fun digitRuns(input: String): List<String> {
        val runs = mutableListOf<String>()
        val current = StringBuilder()
        for (codePoint in input.codePoints().toArray()) {
            val digit = asciiDigit(codePoint)
            if (digit != null) {
                current.append(digit)
            } else if (current.isNotEmpty()) {
                runs += current.toString()
                current.clear()
            }
        }
        if (current.isNotEmpty()) runs += current.toString()
        return runs
    }
}

/** Client-side email checks, to catch typos before a round trip. The server has the final word (`invalid_email`). */
object EmailAddress {
    /** The trimmed address when it is plausible, else null. */
    fun validated(input: String): String? {
        val address = input.trimWhitespace()
        if (address.codePointLength() !in 3..254 || address.codePoints().anyMatch(::isWhitespace)) return null
        val parts = address.split('@')
        if (parts.size != 2) return null
        val (local, domain) = parts
        val labels = domain.split('.')
        val localLength = local.codePointLength()
        if (localLength !in 1..64 || local.startsWith('.') || local.endsWith('.')) return null
        if (labels.size < 2 || labels.last().codePointLength() < 2) return null
        for (label in labels) {
            if (label.codePointLength() !in 1..63 || label.startsWith('-') || label.endsWith('-')) return null
        }
        return address
    }
}

/**
 * Unicode's White_Space property, line breaks included: what Swift's `Character.isWhitespace` and
 * `.whitespacesAndNewlines` mean. Java's `Character.isWhitespace` differs (it leaves out no-break
 * spaces and counts U+001C to U+001F).
 */
internal fun isWhitespace(codePoint: Int): Boolean =
    when (codePoint) {
        in 0x09..0x0D, 0x20, 0x85, 0xA0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
        else -> false
    }

/** This text without white space or line breaks at either end. */
internal fun String.trimWhitespace(): String {
    var start = 0
    var end = length
    while (start < end && isWhitespace(codePointAt(start))) start += Character.charCount(codePointAt(start))
    while (end > start && isWhitespace(codePointBefore(end))) end -= Character.charCount(codePointBefore(end))
    return substring(start, end)
}

/** The number of characters as a reader counts them (code points, not UTF-16 units). */
internal fun String.codePointLength(): Int = codePointCount(0, length)

