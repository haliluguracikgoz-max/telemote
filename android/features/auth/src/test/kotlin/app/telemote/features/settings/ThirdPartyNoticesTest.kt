package app.telemote.features.settings

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A deterministic generator (SplitMix64) that also picks numbers the way Swift's
 * `Int.random(in:using:)` and `randomElement(using:)` do, so the fuzz test reads the same 500
 * documents as the iOS one and a failing case repeats exactly on both platforms.
 */
private class SeededGenerator(private var state: ULong) {
    fun next(): ULong {
        state += 0x9E3779B97F4A7C15uL
        var value = state
        value = (value xor (value shr 30)) * 0xBF58476D1CE4E5B9uL
        value = (value xor (value shr 27)) * 0x94D049BB133111EBuL
        return value xor (value shr 31)
    }

    /** Swift's `next(upperBound:)`: Lemire's nearly divisionless method. */
    fun next(upperBound: ULong): ULong {
        var random = next()
        var low = random * upperBound
        if (low < upperBound) {
            val threshold = (0uL - upperBound) % upperBound
            while (low < threshold) {
                random = next()
                low = random * upperBound
            }
        }
        return multiplyHigh(random, upperBound)
    }

    /** Swift's `Int.random(in: range, using:)` for a closed range. */
    fun int(range: IntRange): Int = range.first + next((range.last - range.first + 1).toULong()).toInt()

    /** Swift's `randomElement(using:)`. */
    fun <T> element(list: List<T>): T = list[next(list.size.toULong()).toInt()]

    private fun multiplyHigh(a: ULong, b: ULong): ULong {
        val mask = 0xFFFFFFFFuL
        val aLow = a and mask
        val aHigh = a shr 32
        val bLow = b and mask
        val bHigh = b shr 32
        val lowLow = aLow * bLow
        val highLow = aHigh * bLow
        val cross = (lowLow shr 32) + (highLow and mask) + aLow * bHigh
        return aHigh * bHigh + (highLow shr 32) + (cross shr 32)
    }
}

class ThirdPartyNoticesTest {
    @Test
    fun theAppsFileShowsEverySection() {
        val markdown = noticesFile.readText()
        val notices = ThirdPartyNotices.load { noticesFile.inputStream() }
        assertNotNull(notices)
        checkNotNull(notices)

        val headings = sectionHeadings(markdown)
        assertTrue(headings.isNotEmpty())
        assertNotNull(notices.title)
        assertEquals(headings, notices.sections.map { it.title })
        for (section in notices.sections) {
            assertTrue("${section.title} shows nothing", section.blocks.isNotEmpty())
        }
        val licenseTexts = notices.sections.flatMap { it.blocks }.filterIsInstance<NoticeBlock.Preformatted>().map { it.text }
        assertEquals(fencedTexts(markdown), licenseTexts)
        for (text in licenseTexts) {
            assertEquals(words(text), shownWords(text))
            for (layout in ThirdPartyNotices.paragraphs(text).filterIsInstance<LicenseParagraph.Verbatim>()) {
                assertTrue(layout.text, text.contains(layout.text))
            }
        }
    }

    @Test
    fun splitsHeadingsListsAndLicenseTexts() {
        val markdown = """
            # Notices

            Intro line one
            continues here.

            ## Component A

            - Used for: one
              continued
            - Sources:
              - first source
                with a second line
            ### Details
            Plain `code` text.

            ```text
              Indented license line
            Second line
            ```

            ## Component B
            ```
            ## not a heading
            ```
        """.trimIndent()
        val componentA = NoticeSection(
            title = "Component A",
            blocks = listOf(
                NoticeBlock.Bullet("Used for: one continued", level = 0),
                NoticeBlock.Bullet("Sources:", level = 0),
                NoticeBlock.Bullet("first source with a second line", level = 1),
                NoticeBlock.Heading("Details"),
                NoticeBlock.Paragraph("Plain `code` text."),
                NoticeBlock.Preformatted("  Indented license line\nSecond line"),
            ),
        )
        val componentB = NoticeSection(title = "Component B", blocks = listOf(NoticeBlock.Preformatted("## not a heading")))

        val notices = ThirdPartyNotices.parse(markdown)

        assertEquals("Notices", notices.title)
        assertEquals(listOf(NoticeBlock.Paragraph("Intro line one continues here.")), notices.introduction)
        assertEquals(listOf(componentA, componentB), notices.sections)
    }

    @Test
    fun readsWindowsLineEndingsAndAByteOrderMark() {
        val expected = NoticeSection(title = "A", blocks = listOf(NoticeBlock.Bullet("one two", level = 0), NoticeBlock.Preformatted("x")))

        val notices = ThirdPartyNotices.parse("\uFEFF# T\r\n\r\n## A\r\n- one\r\n  two\r\n```\r\nx\r\n```\r\n")

        assertEquals("T", notices.title)
        assertEquals(listOf(expected), notices.sections)
    }

    @Test
    fun anUnclosedFenceKeepsItsText() {
        val notices = ThirdPartyNotices.parse("## A\n```text\nline one\n\nline three")

        assertEquals(listOf(NoticeSection(title = "A", blocks = listOf(NoticeBlock.Preformatted("line one\n\nline three")))), notices.sections)
    }

    @Test
    fun handWrappedLinesJoinAndLayoutsKeepTheirSpacing() {
        val text = listOf(
            "                    Example License",
            "              Version 1.0, January 2030",
            "           https://example.com/licenses/example-license-1.0",
            "",
            "    ==========================================",
            "    ==  A box keeps its spacing           ==",
            "    ==========================================",
            "",
            "Copyright (c) 2030 Example Authors",
            "All rights reserved.",
            "",
            "Permission is hereby granted, free of charge, to any person obtaining a copy",
            "of this software and associated documentation files (the \"Software\"), to",
            "deal in the Software without restriction.",
            "",
            "   1. Definitions. A first line long enough that the author wrapped it, with",
            "      the rest indented under it, as in the Apache License; then a",
            "   2. second item that starts at the first line's indentation.",
        ).joinToString("\n")
        val title = "Example License\nVersion 1.0, January 2030\nhttps://example.com/licenses/example-license-1.0"
        val box = listOf(
            "    ==========================================",
            "    ==  A box keeps its spacing           ==",
            "    ==========================================",
        ).joinToString("\n")
        val permission = "Permission is hereby granted, free of charge, to any person obtaining a copy of this software and " +
            "associated documentation files (the \"Software\"), to deal in the Software without restriction."
        val items = "1. Definitions. A first line long enough that the author wrapped it, with the rest indented under " +
            "it, as in the Apache License; then a\n2. second item that starts at the first line's indentation."

        val paragraphs = ThirdPartyNotices.paragraphs(text)

        assertEquals(
            listOf(
                LicenseParagraph.Prose(title),
                LicenseParagraph.Verbatim(box),
                LicenseParagraph.Prose("Copyright (c) 2030 Example Authors\nAll rights reserved."),
                LicenseParagraph.Prose(permission),
                LicenseParagraph.Prose(items),
            ),
            paragraphs,
        )
        assertTrue(ThirdPartyNotices.paragraphs("").isEmpty())
        assertTrue(ThirdPartyNotices.paragraphs(" \n\t\n").isEmpty())
    }

    @Test
    fun loadingFailsWithoutAFileWithSections() {
        assertNull(ThirdPartyNotices.load { throw FileNotFoundException("missing") })
        assertNull(ThirdPartyNotices.load { "# Notices\n\nNo sections here.\n".byteInputStream() })
        assertNull(ThirdPartyNotices.load { byteArrayOf(0x23, 0x23, 0x20, 0x41, 0x0A, 0xC3.toByte(), 0x28).inputStream() })
        assertNull(ThirdPartyNotices.load { throw IOException("unreadable") })
        assertNull(ThirdPartyNotices.load { ByteArray(4 * 1024 * 1024 + 1) { 0x41 }.inputStream() })
        assertEquals(listOf(NoticeSection("A")), ThirdPartyNotices.load { "## A\n".byteInputStream() }?.sections)
    }

    @Test
    fun anyTextParsesWithEverySectionKept() {
        val fragments = listOf("# ", "## ", "### ", "- ", "  - ", "* ", "```", "```text", "    ", "\t", "\r", "text", "#", "-", "Title")
        val generator = SeededGenerator(0x5EEDuL)
        repeat(500) {
            val lines = mutableListOf<String>()
            repeat(generator.int(0..30)) {
                val line = StringBuilder()
                repeat(generator.int(0..3)) { line.append(generator.element(fragments)) }
                lines += line.toString()
            }
            val markdown = lines.joinToString("\n")
            val case = debug(markdown)

            val notices = ThirdPartyNotices.parse(markdown)

            assertEquals(case, sectionHeadings(markdown), notices.sections.map { it.title })
            for (block in notices.introduction + notices.sections.flatMap { it.blocks }) {
                when (block) {
                    is NoticeBlock.Heading -> assertTrue(case, block.text.isNotEmpty() && !block.text.contains("\n"))
                    is NoticeBlock.Paragraph -> assertTrue(case, block.text.isNotEmpty() && !block.text.contains("\n"))
                    is NoticeBlock.Bullet -> assertTrue(case, block.text.isNotEmpty() && block.level in 0..4)
                    is NoticeBlock.Preformatted -> {
                        assertTrue(case, block.text.isNotEmpty() && shownWords(block.text) == words(block.text))
                        for (prose in ThirdPartyNotices.paragraphs(block.text).filterIsInstance<LicenseParagraph.Prose>()) {
                            val proseLines = prose.text.split("\n")
                            assertTrue(case, proseLines.all { it == it.trimSpaces() } && proseLines.none { it.isEmpty() })
                        }
                    }
                }
            }
        }
    }

    @Test
    fun theGeneratorIsSplitMix64() {
        // The first outputs of SplitMix64 for seed 0 (the reference implementation's test vector).
        val generator = SeededGenerator(0uL)
        assertEquals(0xE220A8397B1DCDAFuL, generator.next())
        assertEquals(0x6E789E6AA1B965F4uL, generator.next())
    }

    // The file as a reader sees it

    private companion object {
        /** `android/legal/THIRD_PARTY_NOTICES.md`, found from the module folder (the tests' working folder). */
        val noticesFile: File = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "legal/${ThirdPartyNotices.ASSET_NAME}") }
            .first { it.isFile }

        /** The text of every `##` heading outside fenced blocks. */
        fun sectionHeadings(markdown: String): List<String> {
            var isInFence = false
            val headings = mutableListOf<String>()
            for (line in markdown.splitLines()) {
                if (isFence(line)) {
                    isInFence = !isInFence
                } else if (!isInFence && line.startsWith("## ")) {
                    val title = line.substring(3).trimSpaces()
                    if (title.isNotEmpty()) headings += title
                }
            }
            return headings
        }

        /** The words of a text, whatever the spacing. */
        fun words(text: String): List<String> =
            text.split(Regex("[\\u0009-\\u000D\\u0020\\u0085\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]+"))
                .filter { it.isNotEmpty() }

        /** The words the screen shows for a license text, paragraph by paragraph. */
        fun shownWords(text: String): List<String> =
            ThirdPartyNotices.paragraphs(text).flatMap { paragraph ->
                when (paragraph) {
                    is LicenseParagraph.Prose -> words(paragraph.text)
                    is LicenseParagraph.Verbatim -> words(paragraph.text)
                }
            }

        /** The text of every fenced block, as written. */
        fun fencedTexts(markdown: String): List<String> {
            val texts = mutableListOf<String>()
            var fence: MutableList<String>? = null
            for (line in markdown.splitLines()) {
                val open = fence
                if (isFence(line)) {
                    if (open != null) {
                        texts += open.joinToString("\n")
                        fence = null
                    } else {
                        fence = mutableListOf()
                    }
                } else {
                    open?.add(line)
                }
            }
            return texts
        }

        fun debug(markdown: String): String =
            markdown.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")
    }
}
