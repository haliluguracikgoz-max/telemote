import Foundation

/// A paragraph of a license text, as the licenses screen shows it.
public enum LicenseParagraph: Hashable, Sendable {
    /// Running text, to wrap to the screen width. Lines the author wrapped by hand are joined with a
    /// space; a line meant to stand on its own, such as a title or a copyright line, keeps its own
    /// line. Indentation is left out.
    case prose(String)
    /// A layout that needs its spacing, such as an ASCII box or aligned columns: the lines exactly as
    /// written, to scroll sideways rather than wrap.
    case verbatim(String)
}

extension ThirdPartyNotices {
    /// A license text split at its blank lines into paragraphs to show. License files are wrapped
    /// by hand at about 80 columns; a phone would wrap those lines again and leave short orphan
    /// lines, so running text is joined for the screen to wrap. Only whitespace changes: every
    /// word stays, in order.
    public static func paragraphs(in text: String) -> [LicenseParagraph] {
        let lines = text.split(omittingEmptySubsequences: false, whereSeparator: \.isNewline)
        let width = lines.map(\.count).max() ?? 0
        var paragraphs: [LicenseParagraph] = []
        var paragraphLines: [Substring] = []
        for line in lines {
            if isBlank(line) {
                if let paragraph = makeParagraph(paragraphLines, width: width) {
                    paragraphs.append(paragraph)
                }
                paragraphLines = []
            } else {
                paragraphLines.append(line)
            }
        }
        if let paragraph = makeParagraph(paragraphLines, width: width) {
            paragraphs.append(paragraph)
        }
        return paragraphs
    }

    /// One paragraph from its lines (none blank); nil when there are no lines. `width` is the
    /// longest line of the whole text, the width the author wrapped at.
    private static func makeParagraph(_ lines: [Substring], width: Int) -> LicenseParagraph? {
        guard let firstLine = lines.first else { return nil }
        if lines.contains(where: isLaidOut) {
            return .verbatim(lines.joined(separator: "\n"))
        }
        // Text wrapped by hand has a ragged right edge, so a line counts as ended on purpose only
        // when the next word would have fit on it with room to spare (a sixth of the width).
        let fullWidth = width - width / 6
        var text = firstLine.trimmingCharacters(in: .whitespaces)
        for index in lines.indices.dropFirst() {
            let line = lines[index]
            // From the third line on, a change of indentation starts a new line (a list item, a
            // centered title).
            let isContinuation = index == 1 || indentation(of: line) == indentation(of: lines[1])
            let nextWordFits = lines[index - 1].count + 1 + firstWordLength(of: line) <= fullWidth
            let separator = isContinuation && !nextWordFits ? " " : "\n"
            text += separator + line.trimmingCharacters(in: .whitespaces)
        }
        return .prose(text)
    }

    /// Whether a line only works with its spacing: it has no letters or digits (a rule such as
    /// `=====`), or a tab or three spaces in a row inside it (a box border, aligned columns).
    private static func isLaidOut(_ line: Substring) -> Bool {
        let content = line.trimmingCharacters(in: .whitespaces)
        let hasWords = content.contains { $0.isLetter || $0.isNumber }
        return !hasWords || content.contains("   ") || content.contains("\t")
    }

    private static func isBlank(_ line: Substring) -> Bool {
        line.trimmingCharacters(in: .whitespaces).isEmpty
    }

    private static func indentation(of line: Substring) -> Int {
        line.prefix(while: { $0 == " " || $0 == "\t" }).count
    }

    private static func firstWordLength(of line: Substring) -> Int {
        line.drop(while: \.isWhitespace).prefix(while: { !$0.isWhitespace }).count
    }
}
