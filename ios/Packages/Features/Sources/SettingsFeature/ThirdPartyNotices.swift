import Foundation

/// The third-party notices (`THIRD_PARTY_NOTICES.md`, bundled with the app), split into blocks for
/// the open-source licenses screen.
///
/// The file is Markdown: an `#` title, an introduction, then one `##` section per component with
/// `-` list items (nested by two spaces, continued on indented lines), paragraphs and fenced
/// license texts. Anything else is kept as text, so an unexpected line never fails the screen.
public struct ThirdPartyNotices: Hashable, Sendable {
    /// The `#` heading, if there is one.
    public var title: String?
    /// Blocks before the first section.
    public var introduction: [NoticeBlock]
    /// One section per `##` heading, in file order.
    public var sections: [NoticeSection]

    public init(title: String? = nil, introduction: [NoticeBlock] = [], sections: [NoticeSection] = []) {
        self.title = title
        self.introduction = introduction
        self.sections = sections
    }

    /// Splits Markdown text into the title, introduction and sections. A byte order mark at the
    /// start is ignored.
    public init(markdown: String) {
        var parser = NoticesParser()
        let text = markdown.drop(while: { $0 == "\u{FEFF}" })
        for line in text.split(omittingEmptySubsequences: false, whereSeparator: \.isNewline) {
            parser.consume(line)
        }
        self = parser.finish()
    }

    /// A license text split at its blank lines, so the screen can show it, and VoiceOver read it,
    /// one paragraph at a time. Lines keep their indentation; blank lines are left out.
    public static func paragraphs(in text: String) -> [String] {
        var paragraphs: [String] = []
        var lines: [Substring] = []
        for line in text.split(omittingEmptySubsequences: false, whereSeparator: \.isNewline) {
            if line.trimmingCharacters(in: .whitespaces).isEmpty {
                if !lines.isEmpty {
                    paragraphs.append(lines.joined(separator: "\n"))
                    lines = []
                }
            } else {
                lines.append(line)
            }
        }
        if !lines.isEmpty {
            paragraphs.append(lines.joined(separator: "\n"))
        }
        return paragraphs
    }

    /// Reads the notices file. Nil when there is no URL, the file can't be read or isn't UTF-8, or
    /// it has no sections: the screen then shows an error instead of an empty page.
    public static func load(from url: URL?) -> ThirdPartyNotices? {
        guard let url,
            let data = try? Data(contentsOf: url),
            let text = String(data: data, encoding: .utf8)
        else {
            return nil
        }
        let notices = ThirdPartyNotices(markdown: text)
        return notices.sections.isEmpty ? nil : notices
    }
}

/// One component of the notices: its `##` heading and what follows it.
public struct NoticeSection: Hashable, Sendable {
    public var title: String
    public var blocks: [NoticeBlock]

    public init(title: String, blocks: [NoticeBlock] = []) {
        self.title = title
        self.blocks = blocks
    }
}

/// A block of the notices, as the licenses screen shows it.
public enum NoticeBlock: Hashable, Sendable {
    /// A heading inside a section (`###` and deeper).
    case heading(String)
    /// Running text, joined from its lines. Inline Markdown (code spans, emphasis) is left for the
    /// screen to render.
    case paragraph(String)
    /// A list item, joined from its lines; level 0 is the outermost list.
    case bullet(String, level: Int)
    /// A fenced block (a license text), exactly as written, lines joined with newlines.
    case preformatted(String)
}

/// Reads the notices line by line. The lines of the open block are collected in one array, so
/// reading stays linear in the file size.
private struct NoticesParser {
    /// The kind of block that is still collecting lines.
    private enum OpenKind {
        case paragraph
        case bullet(level: Int)
        case fence
    }

    /// Deeper list items are shown at this level.
    private static let maximumBulletLevel = 4

    private var title: String?
    private var introduction: [NoticeBlock] = []
    private var sections: [NoticeSection] = []
    private var currentSection: NoticeSection?
    private var openKind: OpenKind?
    private var openLines: [String] = []

    mutating func consume(_ line: Substring) {
        if case .fence = openKind {
            if Self.isFence(line) {
                closeOpenBlock()
            } else {
                openLines.append(String(line))
            }
            return
        }
        let text = line.trimmingCharacters(in: .whitespaces)
        if text.isEmpty {
            closeOpenBlock()
        } else if Self.isFence(line) {
            closeOpenBlock()
            openKind = .fence
        } else if let heading = Self.heading(in: line) {
            closeOpenBlock()
            addHeading(heading.text, level: heading.level)
        } else if let item = Self.bulletItem(in: line) {
            closeOpenBlock()
            openKind = .bullet(level: item.level)
            openLines = [item.text]
        } else {
            // Running text, or the next line of an open paragraph or list item.
            if openKind == nil {
                openKind = .paragraph
            }
            openLines.append(text)
        }
    }

    /// Closes what is still open (a fence without its closing line keeps its text).
    mutating func finish() -> ThirdPartyNotices {
        closeOpenBlock()
        if let currentSection {
            sections.append(currentSection)
        }
        return ThirdPartyNotices(title: title, introduction: introduction, sections: sections)
    }

    // MARK: - Blocks

    private mutating func closeOpenBlock() {
        guard let kind = openKind else { return }
        let lines = openLines
        openKind = nil
        openLines = []
        switch kind {
        case .paragraph:
            append(.paragraph(lines.joined(separator: " ")))
        case .bullet(let level):
            append(.bullet(lines.joined(separator: " "), level: level))
        case .fence:
            if lines.contains(where: { !$0.trimmingCharacters(in: .whitespaces).isEmpty }) {
                append(.preformatted(lines.joined(separator: "\n")))
            }
        }
    }

    private mutating func addHeading(_ text: String, level: Int) {
        switch level {
        case 1 where title == nil:
            title = text
        case 2:
            if let currentSection {
                sections.append(currentSection)
            }
            currentSection = NoticeSection(title: text)
        default:
            append(.heading(text))
        }
    }

    private mutating func append(_ block: NoticeBlock) {
        if currentSection == nil {
            introduction.append(block)
        } else {
            currentSection?.blocks.append(block)
        }
    }

    // MARK: - Line kinds

    /// A fence line: three backticks, optionally indented and followed by a language name.
    private static func isFence(_ line: Substring) -> Bool {
        line.trimmingCharacters(in: .whitespaces).hasPrefix("```")
    }

    /// An ATX heading (`#` to `######`, a space, then text). Headings without text are not
    /// headings.
    private static func heading(in line: Substring) -> (text: String, level: Int)? {
        let level = line.prefix { $0 == "#" }.count
        let rest = line.dropFirst(level)
        guard (1...6).contains(level), rest.first == " " else { return nil }
        let text = rest.trimmingCharacters(in: .whitespaces)
        guard !text.isEmpty else { return nil }
        return (text, level)
    }

    /// A list item (`- ` or `* `); every two spaces of indentation are one level.
    private static func bulletItem(in line: Substring) -> (text: String, level: Int)? {
        let indent = line.prefix { $0 == " " }.count
        let rest = line.dropFirst(indent)
        guard rest.hasPrefix("- ") || rest.hasPrefix("* ") else { return nil }
        let text = rest.dropFirst(2).trimmingCharacters(in: .whitespaces)
        guard !text.isEmpty else { return nil }
        return (text, min(indent / 2, maximumBulletLevel))
    }
}
