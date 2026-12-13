import Foundation
import Testing

@testable import SettingsFeature

/// A deterministic generator (SplitMix64), so a failing fuzz case repeats exactly.
private struct SeededGenerator: RandomNumberGenerator {
    private var state: UInt64

    init(seed: UInt64) {
        state = seed
    }

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var value = state
        value = (value ^ (value >> 30)) &* 0xBF58_476D_1CE4_E5B9
        value = (value ^ (value >> 27)) &* 0x94D0_49BB_1331_11EB
        return value ^ (value >> 31)
    }
}

@Suite("Third-party notices")
struct ThirdPartyNoticesTests {
    /// The copy the app bundles: `ios/App` is a synchronized group, so every file in it ships, and
    /// CI keeps this copy identical to the repository's `THIRD_PARTY_NOTICES.md`.
    static let bundledCopy: URL = {
        var url = URL(fileURLWithPath: #filePath)
        for _ in 0..<6 {
            url.deleteLastPathComponent()
        }
        return url.appendingPathComponent("ios/App/Resources/THIRD_PARTY_NOTICES.md")
    }()

    @Test func theBundledFileShowsEverySection() throws {
        let markdown = try String(contentsOf: Self.bundledCopy, encoding: .utf8)
        let notices = try #require(ThirdPartyNotices.load(from: Self.bundledCopy))

        let headings = Self.sectionHeadings(in: markdown)
        #expect(!headings.isEmpty)
        #expect(notices.title != nil)
        #expect(notices.sections.map(\.title) == headings)
        for section in notices.sections {
            #expect(!section.blocks.isEmpty, "\(section.title) shows nothing")
        }
        let licenseTexts = notices.sections.flatMap(\.blocks).compactMap { block -> String? in
            if case .preformatted(let text) = block {
                return text
            }
            return nil
        }
        #expect(licenseTexts == Self.fencedTexts(in: markdown))
        for text in licenseTexts {
            #expect(Self.shownWords(of: text) == Self.words(of: text))
            for case .verbatim(let layout) in ThirdPartyNotices.paragraphs(in: text) {
                #expect(text.contains(layout))
            }
        }
    }

    @Test func splitsHeadingsListsAndLicenseTexts() {
        let markdown = """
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
            """
        let componentA = NoticeSection(
            title: "Component A",
            blocks: [
                .bullet("Used for: one continued", level: 0),
                .bullet("Sources:", level: 0),
                .bullet("first source with a second line", level: 1),
                .heading("Details"),
                .paragraph("Plain `code` text."),
                .preformatted("  Indented license line\nSecond line"),
            ]
        )
        let componentB = NoticeSection(title: "Component B", blocks: [.preformatted("## not a heading")])

        let notices = ThirdPartyNotices(markdown: markdown)

        #expect(notices.title == "Notices")
        #expect(notices.introduction == [.paragraph("Intro line one continues here.")])
        #expect(notices.sections == [componentA, componentB])
    }

    @Test func readsWindowsLineEndingsAndAByteOrderMark() {
        let expected = NoticeSection(title: "A", blocks: [.bullet("one two", level: 0), .preformatted("x")])

        let notices = ThirdPartyNotices(markdown: "\u{FEFF}# T\r\n\r\n## A\r\n- one\r\n  two\r\n```\r\nx\r\n```\r\n")

        #expect(notices.title == "T")
        #expect(notices.sections == [expected])
    }

    @Test func anUnclosedFenceKeepsItsText() {
        let notices = ThirdPartyNotices(markdown: "## A\n```text\nline one\n\nline three")

        #expect(notices.sections == [NoticeSection(title: "A", blocks: [.preformatted("line one\n\nline three")])])
    }

    @Test func handWrappedLinesJoinAndLayoutsKeepTheirSpacing() {
        let text = """
                                Example License
                          Version 1.0, January 2030
                       https://example.com/licenses/example-license-1.0

                ==========================================
                ==  A box keeps its spacing           ==
                ==========================================

            Copyright (c) 2030 Example Authors
            All rights reserved.

            Permission is hereby granted, free of charge, to any person obtaining a copy
            of this software and associated documentation files (the "Software"), to
            deal in the Software without restriction.

               1. Definitions. A first line long enough that the author wrapped it, with
                  the rest indented under it, as in the Apache License; then a
               2. second item that starts at the first line's indentation.
            """
        let title = "Example License\nVersion 1.0, January 2030\nhttps://example.com/licenses/example-license-1.0"
        let box = """
                ==========================================
                ==  A box keeps its spacing           ==
                ==========================================
            """
        let permission = """
            Permission is hereby granted, free of charge, to any person obtaining a copy of this software and \
            associated documentation files (the "Software"), to deal in the Software without restriction.
            """
        let items = """
            1. Definitions. A first line long enough that the author wrapped it, with the rest indented under \
            it, as in the Apache License; then a
            2. second item that starts at the first line's indentation.
            """

        let paragraphs = ThirdPartyNotices.paragraphs(in: text)

        #expect(
            paragraphs == [
                .prose(title),
                .verbatim(box),
                .prose("Copyright (c) 2030 Example Authors\nAll rights reserved."),
                .prose(permission),
                .prose(items),
            ]
        )
        #expect(ThirdPartyNotices.paragraphs(in: "").isEmpty)
        #expect(ThirdPartyNotices.paragraphs(in: " \n\t\n").isEmpty)
    }

    @Test func loadingFailsWithoutAFileWithSections() throws {
        let directory = FileManager.default.temporaryDirectory
        let missing = directory.appendingPathComponent("missing-\(UUID().uuidString).md")
        let titleOnly = directory.appendingPathComponent("notices-\(UUID().uuidString).md")
        try Data("# Notices\n\nNo sections here.\n".utf8).write(to: titleOnly)
        defer { try? FileManager.default.removeItem(at: titleOnly) }

        #expect(ThirdPartyNotices.load(from: nil) == nil)
        #expect(ThirdPartyNotices.load(from: missing) == nil)
        #expect(ThirdPartyNotices.load(from: titleOnly) == nil)
    }

    @Test func anyTextParsesWithEverySectionKept() {
        let fragments = [
            "# ", "## ", "### ", "- ", "  - ", "* ", "```", "```text", "    ", "\t", "\r", "text", "#", "-", "Title",
        ]
        var generator = SeededGenerator(seed: 0x5EED)
        for _ in 0..<500 {
            var lines: [String] = []
            for _ in 0..<Int.random(in: 0...30, using: &generator) {
                var line = ""
                for _ in 0..<Int.random(in: 0...3, using: &generator) {
                    line += fragments.randomElement(using: &generator) ?? ""
                }
                lines.append(line)
            }
            let markdown = lines.joined(separator: "\n")

            let notices = ThirdPartyNotices(markdown: markdown)

            #expect(notices.sections.map(\.title) == Self.sectionHeadings(in: markdown), "\(markdown.debugDescription)")
            for block in notices.introduction + notices.sections.flatMap(\.blocks) {
                switch block {
                case .heading(let text), .paragraph(let text):
                    #expect(!text.isEmpty && !text.contains("\n"), "\(markdown.debugDescription)")
                case .bullet(let text, let level):
                    #expect(!text.isEmpty && (0...4).contains(level), "\(markdown.debugDescription)")
                case .preformatted(let text):
                    let keepsEveryWord = Self.shownWords(of: text) == Self.words(of: text)
                    #expect(!text.isEmpty && keepsEveryWord, "\(markdown.debugDescription)")
                    for case .prose(let prose) in ThirdPartyNotices.paragraphs(in: text) {
                        let lines = prose.split(separator: "\n", omittingEmptySubsequences: false)
                        let isTrimmed = lines.allSatisfy { $0 == $0.trimmingCharacters(in: .whitespaces) }
                        #expect(isTrimmed && !lines.contains(where: \.isEmpty), "\(markdown.debugDescription)")
                    }
                }
            }
        }
    }

    // MARK: - The file as a reader sees it

    /// Whether a line opens or closes a fenced block.
    private static func isFence(_ line: Substring) -> Bool {
        line.trimmingCharacters(in: .whitespaces).hasPrefix("```")
    }

    /// The text of every `##` heading outside fenced blocks.
    private static func sectionHeadings(in markdown: String) -> [String] {
        var isInFence = false
        var headings: [String] = []
        for line in markdown.split(omittingEmptySubsequences: false, whereSeparator: \.isNewline) {
            if isFence(line) {
                isInFence.toggle()
            } else if !isInFence, line.hasPrefix("## ") {
                let title = line.dropFirst(3).trimmingCharacters(in: .whitespaces)
                if !title.isEmpty {
                    headings.append(title)
                }
            }
        }
        return headings
    }

    /// The words of a text, whatever the spacing.
    private static func words(of text: String) -> [Substring] {
        text.split(whereSeparator: \.isWhitespace)
    }

    /// The words the screen shows for a license text, paragraph by paragraph.
    private static func shownWords(of text: String) -> [Substring] {
        ThirdPartyNotices.paragraphs(in: text).flatMap { paragraph -> [Substring] in
            switch paragraph {
            case .prose(let shown), .verbatim(let shown):
                return words(of: shown)
            }
        }
    }

    /// The text of every fenced block, as written.
    private static func fencedTexts(in markdown: String) -> [String] {
        var texts: [String] = []
        var fence: [String]?
        for line in markdown.split(omittingEmptySubsequences: false, whereSeparator: \.isNewline) {
            if isFence(line) {
                if let lines = fence {
                    texts.append(lines.joined(separator: "\n"))
                    fence = nil
                } else {
                    fence = []
                }
            } else if fence != nil {
                fence?.append(String(line))
            }
        }
        return texts
    }
}
