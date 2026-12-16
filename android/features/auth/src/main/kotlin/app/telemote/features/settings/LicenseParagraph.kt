package app.telemote.features.settings

import app.telemote.features.auth.isWhitespace

/** A paragraph of a license text, as the licenses screen shows it. */
sealed interface LicenseParagraph {
    /**
     * Running text, to wrap to the screen width. Lines the author wrapped by hand are joined with a
     * space; a line meant to stand on its own, such as a title or a copyright line, keeps its own
     * line. Indentation is left out.
     */
    data class Prose(val text: String) : LicenseParagraph

    /**
     * A layout that needs its spacing, such as an ASCII box or aligned columns: the lines exactly as
     * written, to scroll sideways rather than wrap.
     */
    data class Verbatim(val text: String) : LicenseParagraph
}

/**
 * A license text split at its blank lines into paragraphs to show. License files are wrapped by hand
 * at about 80 columns; a phone would wrap those lines again and leave short orphan lines, so running
 * text is joined for the screen to wrap. Only whitespace changes: every word stays, in order. A port
 * of the iOS `ThirdPartyNotices.paragraphs(in:)`.
 */
internal fun licenseParagraphs(text: String): List<LicenseParagraph> {
    val lines = text.splitLines()
    val width = lines.maxOfOrNull { it.characterCount() } ?: 0
    val paragraphs = mutableListOf<LicenseParagraph>()
    val paragraphLines = mutableListOf<String>()
    for (line in lines) {
        if (line.trimSpaces().isEmpty()) {
            makeParagraph(paragraphLines, width)?.let(paragraphs::add)
            paragraphLines.clear()
        } else {
            paragraphLines += line
        }
    }
    makeParagraph(paragraphLines, width)?.let(paragraphs::add)
    return paragraphs
}

/**
 * One paragraph from its [lines] (none blank); null when there are no lines. [width] is the longest
 * line of the whole text, the width the author wrapped at.
 */
private fun makeParagraph(lines: List<String>, width: Int): LicenseParagraph? {
    val firstLine = lines.firstOrNull() ?: return null
    if (lines.any(::isLaidOut)) return LicenseParagraph.Verbatim(lines.joinToString("\n"))
    // Text wrapped by hand has a ragged right edge, so a line counts as ended on purpose only when
    // the next word would have fit on it with room to spare (a sixth of the width).
    val fullWidth = width - width / 6
    val text = StringBuilder(firstLine.trimSpaces())
    for (index in 1 until lines.size) {
        val line = lines[index]
        // From the third line on, a change of indentation starts a new line (a list item, a
        // centered title).
        val isContinuation = index == 1 || indentation(line) == indentation(lines[1])
        val nextWordFits = lines[index - 1].characterCount() + 1 + firstWordLength(line) <= fullWidth
        text.append(if (isContinuation && !nextWordFits) " " else "\n").append(line.trimSpaces())
    }
    return LicenseParagraph.Prose(text.toString())
}

/**
 * Whether a line only works with its spacing: it has no letters or digits (a rule such as `=====`),
 * or a tab or three spaces in a row inside it (a box border, aligned columns).
 */
private fun isLaidOut(line: String): Boolean {
    val content = line.trimSpaces()
    val hasWords = content.codePoints().anyMatch { Character.isAlphabetic(it) || isNumber(it) }
    return !hasWords || content.contains("   ") || content.contains('\t')
}

/** Swift's `Character.isNumber`: a digit, a letter number (Roman numerals) or another number (fractions). */
private fun isNumber(codePoint: Int): Boolean =
    when (Character.getType(codePoint)) {
        Character.DECIMAL_DIGIT_NUMBER.toInt(), Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt() -> true
        else -> false
    }

private fun indentation(line: String): Int = line.takeWhile { it == ' ' || it == '\t' }.length

private fun firstWordLength(line: String): Int {
    var index = 0
    while (index < line.length && isWhitespace(line.codePointAt(index))) index += Character.charCount(line.codePointAt(index))
    var count = 0
    while (index < line.length && !isWhitespace(line.codePointAt(index))) {
        index += Character.charCount(line.codePointAt(index))
        count += 1
    }
    return count
}

private fun String.characterCount(): Int = codePointCount(0, length)
