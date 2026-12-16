package app.telemote.features.settings

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * The third-party notices (`android/legal/THIRD_PARTY_NOTICES.md`, an asset of the app), split into
 * blocks for the open-source licenses screen. A port of the iOS `ThirdPartyNotices`.
 *
 * The file is Markdown: an `#` title, an introduction, then one `##` section per component with `-`
 * list items (nested by two spaces, continued on indented lines), paragraphs and fenced license
 * texts. Anything else is kept as text, so an unexpected line never fails the screen.
 *
 * Lines break where Swift's `Character.isNewline` breaks them (CR LF counts once), and lengths
 * count code points where iOS counts characters: the same for the ASCII notices file.
 *
 * @property title the `#` heading, if there is one.
 * @property introduction blocks before the first section.
 * @property sections one section per `##` heading, in file order.
 */
data class ThirdPartyNotices(
    val title: String? = null,
    val introduction: List<NoticeBlock> = emptyList(),
    val sections: List<NoticeSection> = emptyList(),
) {
    companion object {
        /** The notices' file name in the app's assets (`:app` serves `android/legal` as an asset folder). */
        const val ASSET_NAME = "THIRD_PARTY_NOTICES.md"

        /** Larger files are not read: the notices are about 20 KB. */
        private const val MAXIMUM_BYTES = 4 * 1024 * 1024

        /** Splits Markdown text into the title, introduction and sections. Byte order marks at the start are ignored. */
        fun parse(markdown: String): ThirdPartyNotices {
            val parser = NoticesParser()
            val start = markdown.indexOfFirst { it != BYTE_ORDER_MARK }.let { if (it < 0) markdown.length else it }
            for (line in markdown.substring(start).splitLines()) {
                parser.consume(line)
            }
            return parser.finish()
        }

        /**
         * Reads the notices from the stream [open] returns. Null when it cannot be opened or read, is
         * not UTF-8, is larger than 4 MiB, or has no sections: the screen then shows an error instead
         * of an empty page.
         */
        fun load(open: () -> InputStream): ThirdPartyNotices? {
            val bytes = try {
                open().use { it.readAtMost(MAXIMUM_BYTES) }
            } catch (_: IOException) {
                null
            } ?: return null
            val text = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            } catch (_: CharacterCodingException) {
                return null
            }
            return parse(text).takeIf { it.sections.isNotEmpty() }
        }

        /**
         * A license text split at its blank lines into paragraphs to show ([LicenseParagraph]). Only
         * whitespace changes: every word stays, in order.
         */
        fun paragraphs(text: String): List<LicenseParagraph> = licenseParagraphs(text)

        private const val BYTE_ORDER_MARK = '\uFEFF'
    }
}

/** One component of the notices: its `##` heading and what follows it. */
data class NoticeSection(val title: String, val blocks: List<NoticeBlock> = emptyList())

/** A block of the notices, as the licenses screen shows it. */
sealed interface NoticeBlock {
    /** A heading inside a section (`###` and deeper). */
    data class Heading(val text: String) : NoticeBlock

    /**
     * Running text, joined from its lines. Inline Markdown (code spans, emphasis) is left for the
     * screen to render.
     */
    data class Paragraph(val text: String) : NoticeBlock

    /** A list item, joined from its lines; [level] 0 is the outermost list. */
    data class Bullet(val text: String, val level: Int) : NoticeBlock

    /** A fenced block (a license text), exactly as written, lines joined with newlines. */
    data class Preformatted(val text: String) : NoticeBlock
}

/**
 * Reads the notices line by line. The lines of the open block are collected in one list, so reading
 * stays linear in the file size.
 */
private class NoticesParser {
    /** The kind of block that is still collecting lines. */
    private sealed interface OpenKind {
        data object Paragraph : OpenKind

        data class Bullet(val level: Int) : OpenKind

        data object Fence : OpenKind
    }

    private class Line(val text: String, val level: Int)

    private var title: String? = null
    private val introduction = mutableListOf<NoticeBlock>()
    private val sections = mutableListOf<NoticeSection>()
    private var sectionTitle: String? = null
    private val sectionBlocks = mutableListOf<NoticeBlock>()
    private var openKind: OpenKind? = null
    private val openLines = mutableListOf<String>()

    fun consume(line: String) {
        if (openKind == OpenKind.Fence) {
            if (isFence(line)) closeOpenBlock() else openLines += line
            return
        }
        val text = line.trimSpaces()
        when {
            text.isEmpty() -> closeOpenBlock()
            isFence(line) -> {
                closeOpenBlock()
                openKind = OpenKind.Fence
            }
            else -> consumeText(line, text)
        }
    }

    /** A line with text outside a fence; [text] is [line] without spaces at either end. */
    private fun consumeText(line: String, text: String) {
        heading(line)?.let { heading ->
            closeOpenBlock()
            addHeading(heading.text, heading.level)
            return
        }
        bulletItem(line)?.let { item ->
            closeOpenBlock()
            openKind = OpenKind.Bullet(item.level)
            openLines += item.text
            return
        }
        // Running text, or the next line of an open paragraph or list item.
        if (openKind == null) openKind = OpenKind.Paragraph
        openLines += text
    }

    /** Closes what is still open (a fence without its closing line keeps its text). */
    fun finish(): ThirdPartyNotices {
        closeOpenBlock()
        finishSection()
        return ThirdPartyNotices(title, introduction.toList(), sections.toList())
    }

    // Blocks

    private fun closeOpenBlock() {
        val kind = openKind ?: return
        val lines = openLines.toList()
        openKind = null
        openLines.clear()
        when (kind) {
            OpenKind.Paragraph -> append(NoticeBlock.Paragraph(lines.joinToString(" ")))
            is OpenKind.Bullet -> append(NoticeBlock.Bullet(lines.joinToString(" "), kind.level))
            OpenKind.Fence ->
                if (lines.any { it.trimSpaces().isNotEmpty() }) {
                    append(NoticeBlock.Preformatted(lines.joinToString("\n")))
                }
        }
    }

    private fun addHeading(text: String, level: Int) {
        when {
            level == 1 && title == null -> title = text
            level == 2 -> {
                finishSection()
                sectionTitle = text
            }
            else -> append(NoticeBlock.Heading(text))
        }
    }

    private fun finishSection() {
        val finished = sectionTitle ?: return
        sections += NoticeSection(finished, sectionBlocks.toList())
        sectionTitle = null
        sectionBlocks.clear()
    }

    private fun append(block: NoticeBlock) {
        if (sectionTitle == null) introduction += block else sectionBlocks += block
    }

    // Line kinds

    /** An ATX heading (`#` to `######`, a space, then text). Headings without text are not headings. */
    private fun heading(line: String): Line? {
        val level = line.takeWhile { it == '#' }.length
        if (level !in 1..6 || line.getOrNull(level) != ' ') return null
        val text = line.substring(level).trimSpaces()
        return if (text.isEmpty()) null else Line(text, level)
    }

    /** A list item (`- ` or `* `); every two spaces of indentation are one level. */
    private fun bulletItem(line: String): Line? {
        val indent = line.takeWhile { it == ' ' }.length
        val rest = line.substring(indent)
        if (!rest.startsWith("- ") && !rest.startsWith("* ")) return null
        val text = rest.substring(2).trimSpaces()
        return if (text.isEmpty()) null else Line(text, minOf(indent / 2, MAXIMUM_BULLET_LEVEL))
    }

    private companion object {
        /** Deeper list items are shown at this level. */
        const val MAXIMUM_BULLET_LEVEL = 4
    }
}

/** A fence line: three backticks, optionally indented and followed by a language name. */
internal fun isFence(line: String): Boolean = line.trimSpaces().startsWith("```")

/**
 * The lines of this text, empty ones included, split where Swift's `Character.isNewline` splits
 * them: LF, CR, CR LF (one break), VT, FF, NEL, LS and PS.
 */
internal fun String.splitLines(): List<String> {
    val lines = mutableListOf<String>()
    var start = 0
    var index = 0
    while (index < length) {
        val character = this[index]
        if (isLineBreak(character)) {
            lines += substring(start, index)
            index += if (character == '\r' && getOrNull(index + 1) == '\n') 2 else 1
            start = index
        } else {
            index += 1
        }
    }
    lines += substring(start)
    return lines
}

/** This text without spaces or tabs at either end: Swift's `.whitespaces` (Unicode Zs and the tab). */
internal fun String.trimSpaces(): String = trim(::isSpace)

private fun isSpace(character: Char): Boolean =
    character == '\t' || character == ' ' || character == ' ' || character == ' ' ||
        character in ' '..' ' || character == ' ' || character == ' ' || character == '　'

private fun isLineBreak(character: Char): Boolean =
    character == '\n' || character == '\r' || character == '\u000B' || character == '\u000C' ||
        character == '\u0085' || character == ' ' || character == ' '

/** Everything left in this stream, or null when it holds more than [limit] bytes. */
private fun InputStream.readAtMost(limit: Int): ByteArray? {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (true) {
        val count = read(buffer)
        if (count < 0) return output.toByteArray()
        if (output.size() > limit - count) return null
        output.write(buffer, 0, count)
    }
}
