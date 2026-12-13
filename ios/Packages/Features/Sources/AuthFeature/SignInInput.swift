import Foundation

/// The emailed sign-in code: a fixed number of digits.
public enum SignInCode {
    /// Digits in a code unless the server says otherwise.
    public static let defaultLength = 6

    /// The code in canonical form (ASCII digits), or nil when it does not have exactly `length`
    /// digits. Same rules as RemoteCore's `CodeFormat.normalized`: digits from any script count
    /// (Arabic-Indic ٤٥٦, Persian ۴۵۶, full-width ４５６), spaces and hyphens are ignored, and
    /// anything else fails. The mapping never depends on the locale.
    public static func normalized(_ input: String, length: Int = defaultLength) -> String? {
        var result = ""
        for character in input where !character.isWhitespace && character != "-" {
            guard let digit = asciiDigit(character) else { return nil }
            result.append(digit)
        }
        return result.count == length ? result : nil
    }

    /// What the code field keeps when its text changes from `previous` to `input`: ASCII digits
    /// only, at most `length`.
    /// - Text holding exactly one run of `length` digits ("Your code: 482913. It expires in 10
    ///   minutes.") keeps that run.
    /// - A whole code pasted or autofilled after the digits the field held keeps the new code.
    /// - Otherwise the first `length` digits stay (typing into a full field changes nothing).
    public static func sanitized(_ input: String, length: Int = defaultLength, previous: String = "") -> String {
        if let whole = normalized(input, length: length) {
            return whole
        }
        let runs = digitRuns(in: input)
        let exact = runs.filter { $0.count == length }
        if exact.count == 1, let code = exact.first {
            return code
        }
        let digits = runs.joined()
        if !previous.isEmpty, digits.hasPrefix(previous), digits.count - previous.count >= length {
            return String(digits.suffix(length))
        }
        return String(digits.prefix(length))
    }

    /// The ASCII digit for a decimal digit from any script, else nil.
    static func asciiDigit(_ character: Character) -> Character? {
        guard let value = character.wholeNumberValue, (0...9).contains(value) else { return nil }
        return Character(String(value))
    }

    private static func digitRuns(in input: String) -> [String] {
        var runs: [String] = []
        var current = ""
        for character in input {
            if let digit = asciiDigit(character) {
                current.append(digit)
            } else if !current.isEmpty {
                runs.append(current)
                current = ""
            }
        }
        if !current.isEmpty {
            runs.append(current)
        }
        return runs
    }
}

/// Client-side email checks, to catch typos before a round trip. The server has the final word
/// (`invalid_email`).
public enum EmailAddress {
    /// The trimmed address when it is plausible, else nil.
    public static func validated(_ input: String) -> String? {
        let address = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (3...254).contains(address.count), !address.contains(where: \.isWhitespace) else { return nil }
        let parts = address.split(separator: "@", omittingEmptySubsequences: false)
        guard parts.count == 2 else { return nil }
        let local = parts[0]
        let labels = parts[1].split(separator: ".", omittingEmptySubsequences: false)
        guard (1...64).contains(local.count), local.first != ".", local.last != ".",
            labels.count >= 2, let topLevel = labels.last, topLevel.count >= 2
        else { return nil }
        for label in labels {
            guard (1...63).contains(label.count), label.first != "-", label.last != "-" else { return nil }
        }
        return address
    }
}
