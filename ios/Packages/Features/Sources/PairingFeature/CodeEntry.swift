import RemoteCore

/// The pairing code as the user types or pastes it.
///
/// Digits from any script (Arabic-Indic, Devanagari, full-width...) and lower-case or full-width hex
/// letters become the canonical form the TV expects (ASCII digits, upper-case `A`-`F`), using the
/// same locale-independent rules as `CodeFormat.normalized(_:)`, so Turkish dotted and dotless `i`
/// never matter. Spaces and dashes are dropped; any other character is rejected and flagged so the
/// screen can show a hint. Input beyond the code's length is ignored.
public struct CodeEntry: Hashable, Sendable {
    public let format: CodeFormat
    /// Canonical characters typed so far, at most `format.length`.
    public private(set) var characters: String
    /// The last edit contained characters outside the code's alphabet.
    public private(set) var hasRejectedInput: Bool

    public init(format: CodeFormat, input: String = "") {
        self.format = format
        characters = ""
        hasRejectedInput = false
        update(input)
    }

    /// The complete code, ready to send, or nil while characters are missing.
    public var code: String? { format.normalized(characters) }

    public var isComplete: Bool { code != nil }

    /// How many characters are still missing.
    public var remainingCount: Int { max(0, format.length - characters.count) }

    /// Replaces the entry with `input`: the text field's new content or a pasted string.
    public mutating func update(_ input: String) {
        let single = CodeFormat(length: 1, alphabet: format.alphabet)
        var result = ""
        var rejected = false
        for character in input {
            if Self.isSeparator(character) {
                continue
            }
            guard let canonical = single.normalized(String(character)) else {
                rejected = true
                continue
            }
            if result.count < format.length {
                result += canonical
            }
        }
        characters = result
        hasRejectedInput = rejected
    }

    /// Spaces and dashes people type or paste between groups ("A1B 2C3", "A1B-2C3", "A1B–2C3").
    static func isSeparator(_ character: Character) -> Bool {
        if character.isWhitespace {
            return true
        }
        return character.unicodeScalars.allSatisfy { scalar in
            scalar.properties.generalCategory == .dashPunctuation || scalar == "\u{2212}"
        }
    }
}
