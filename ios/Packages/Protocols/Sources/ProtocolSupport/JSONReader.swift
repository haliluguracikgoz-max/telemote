import Foundation

/// Reads UTF-8 JSON into a `JSONValue` in one pass over the bytes, without a `Decoder`, so a large
/// app or channel list costs no thrown error per value.
///
/// It accepts what `JSONDecoder` accepts: RFC 8259 plus one trailing comma before a closing `]` or
/// `}`. Comments, leading zeros, raw control characters in strings and a number too large for a
/// `Double` fail. It is lenient where `JSONDecoder` would fail a whole list over one odd value:
/// invalid UTF-8 and unpaired surrogate escapes in a string become U+FFFD, and a number too small
/// for a `Double` rounds to zero. A leading UTF-8 byte order mark is skipped. Nesting deeper than
/// `maximumDepth` fails (callers check it first with `BoundedJSON.validate`).
///
/// `JSONValue` is `ExpressibleByNilLiteral`, so a `nil` that has to mean "no value" is written as a
/// separate `return nil`, never in `condition ? value : nil` (there it becomes `JSONValue.null`).
struct JSONReader {
    private let bytes: [UInt8]
    private let maximumDepth: Int
    private var index = 0
    private var depth = 0

    private static let byteOrderMark: [UInt8] = [0xEF, 0xBB, 0xBF]
    private static let trueWord = Array("true".utf8)
    private static let falseWord = Array("false".utf8)
    private static let nullWord = Array("null".utf8)
    private static let replacement: Unicode.Scalar = "\u{FFFD}"

    /// The JSON value `bytes` hold, or nil when they are not exactly one JSON value.
    static func read(_ bytes: [UInt8], maximumDepth: Int) -> JSONValue? {
        var reader = JSONReader(bytes: bytes, maximumDepth: maximumDepth)
        return reader.document()
    }

    private init(bytes: [UInt8], maximumDepth: Int) {
        self.bytes = bytes
        self.maximumDepth = maximumDepth
    }

    private mutating func document() -> JSONValue? {
        if bytes.starts(with: Self.byteOrderMark) {
            index = Self.byteOrderMark.count
        }
        guard let root = value() else { return nil }
        skipWhitespace()
        guard index == bytes.count else { return nil }
        return root
    }

    private mutating func value() -> JSONValue? {
        skipWhitespace()
        guard index < bytes.count else { return nil }
        switch bytes[index] {
        case Byte.openBrace:
            return object()
        case Byte.openBracket:
            return array()
        case Byte.quote:
            return string().map(JSONValue.string)
        case Byte.letterT:
            return literal(Self.trueWord, .bool(true))
        case Byte.letterF:
            return literal(Self.falseWord, .bool(false))
        case Byte.letterN:
            return literal(Self.nullWord, .null)
        default:
            return number()
        }
    }

    // MARK: - Containers

    private mutating func object() -> JSONValue? {
        guard enter() else { return nil }
        var members: [String: JSONValue] = [:]
        skipWhitespace()
        var closed = consume(Byte.closeBrace)
        while !closed {
            guard peek() == Byte.quote, let key = string() else { return nil }
            skipWhitespace()
            guard consume(Byte.colon), let member = value(), let end = separator(closing: Byte.closeBrace) else {
                return nil
            }
            // A repeated key keeps the last value, like a dictionary literal.
            members[key] = member
            closed = end
        }
        return leave(.object(members))
    }

    private mutating func array() -> JSONValue? {
        guard enter() else { return nil }
        var elements: [JSONValue] = []
        skipWhitespace()
        var closed = consume(Byte.closeBracket)
        while !closed {
            guard let element = value(), let end = separator(closing: Byte.closeBracket) else { return nil }
            elements.append(element)
            closed = end
        }
        return leave(.array(elements))
    }

    /// What follows a value in a container: a comma before the next value (false), or the closing
    /// byte, directly or after one trailing comma (true). Nil for anything else.
    private mutating func separator(closing: UInt8) -> Bool? {
        skipWhitespace()
        if consume(closing) {
            return true
        }
        guard consume(Byte.comma) else { return nil }
        skipWhitespace()
        return consume(closing)
    }

    /// Steps over an opening bracket into one level deeper; false past `maximumDepth`.
    private mutating func enter() -> Bool {
        index += 1
        depth += 1
        return depth <= maximumDepth
    }

    private mutating func leave(_ container: JSONValue) -> JSONValue {
        depth -= 1
        return container
    }

    // MARK: - Strings

    /// The string whose opening quote is at `index`.
    private mutating func string() -> String? {
        index += 1
        let start = index
        var hasEscapes = false
        while index < bytes.count {
            let byte = bytes[index]
            if byte == Byte.quote {
                let end = index
                index += 1
                guard hasEscapes else { return Self.text(fromUTF8: bytes[start..<end]) }
                return unescaped(from: start, to: end)
            }
            if byte == Byte.backslash {
                // The escaped byte is checked by `unescaped`; skipping it keeps `\"` inside.
                hasEscapes = true
                index += 2
            } else if byte < 0x20 {
                return nil
            } else {
                index += 1
            }
        }
        return nil
    }

    /// UTF-8 bytes as text; invalid UTF-8 becomes U+FFFD. The result is the same as with
    /// `String(decoding:as: UTF8.self)` (the standard library repairs both the same way), which
    /// SwiftLint's `optional_data_string_conversion` rejects.
    private static func text(fromUTF8 utf8: ArraySlice<UInt8>) -> String {
        String(unsafeUninitializedCapacity: utf8.count) { $0.initialize(fromContentsOf: utf8) }
    }

    // MARK: - Numbers and literals

    /// A number in JSON's grammar: `-`, an integer part without leading zeros, an optional
    /// fraction and an optional exponent. It must not overflow a `Double`.
    private mutating func number() -> JSONValue? {
        let start = index
        _ = consume(Byte.minus)
        guard integerPart(), fractionPart(), exponentPart() else { return nil }
        let text = Self.text(fromUTF8: bytes[start..<index])
        guard let parsed = Double(text), parsed.isFinite else { return nil }
        return .number(parsed)
    }

    private mutating func integerPart() -> Bool {
        consume(Byte.zero) || skipDigits() > 0
    }

    private mutating func fractionPart() -> Bool {
        !consume(Byte.dot) || skipDigits() > 0
    }

    private mutating func exponentPart() -> Bool {
        guard consume(Byte.letterE) || consume(Byte.capitalE) else { return true }
        if !consume(Byte.plus) {
            _ = consume(Byte.minus)
        }
        return skipDigits() > 0
    }

    private mutating func skipDigits() -> Int {
        let start = index
        while index < bytes.count, (Byte.zero...Byte.nine).contains(bytes[index]) {
            index += 1
        }
        return index - start
    }

    private mutating func literal(_ word: [UInt8], _ result: JSONValue) -> JSONValue? {
        guard bytes.count - index >= word.count, bytes[index..<index + word.count].elementsEqual(word) else {
            return nil
        }
        index += word.count
        return result
    }

    // MARK: - Bytes

    private mutating func skipWhitespace() {
        while index < bytes.count {
            switch bytes[index] {
            case 0x20, 0x09, 0x0A, 0x0D:
                index += 1
            default:
                return
            }
        }
    }

    private func peek() -> UInt8? {
        index < bytes.count ? bytes[index] : nil
    }

    private mutating func consume(_ byte: UInt8) -> Bool {
        guard index < bytes.count, bytes[index] == byte else { return false }
        index += 1
        return true
    }
}

// MARK: - Escapes

extension JSONReader {
    /// The text between `start` and the closing quote at `end`, with its escapes resolved.
    private func unescaped(from start: Int, to end: Int) -> String? {
        var text: [UInt8] = []
        text.reserveCapacity(end - start)
        var position = start
        while position < end {
            let byte = bytes[position]
            guard byte == Byte.backslash else {
                text.append(byte)
                position += 1
                continue
            }
            guard position + 1 < end else { return nil }
            let code = bytes[position + 1]
            position += 2
            if code == Byte.letterU {
                guard let scalar = unicodeEscape(at: &position, end: end) else { return nil }
                UTF8.encode(scalar) { text.append($0) }
            } else if let simple = Self.simpleEscape(code) {
                text.append(simple)
            } else {
                return nil
            }
        }
        return Self.text(fromUTF8: text[...])
    }

    /// The scalar of a `\u` escape whose four hex digits start at `position`, joined with a
    /// following low surrogate escape; an unpaired surrogate is U+FFFD. Nil when a digit is not hex.
    private func unicodeEscape(at position: inout Int, end: Int) -> Unicode.Scalar? {
        guard let unit = hexUnit(at: position, end: end) else { return nil }
        position += 4
        switch unit {
        case 0xD800...0xDBFF:
            guard position + 6 <= end, bytes[position] == Byte.backslash, bytes[position + 1] == Byte.letterU,
                let low = hexUnit(at: position + 2, end: end), (0xDC00...0xDFFF).contains(low)
            else { return Self.replacement }
            position += 6
            let high = UInt32(unit - 0xD800) << 10
            return Unicode.Scalar(0x10000 + high + UInt32(low - 0xDC00)) ?? Self.replacement
        case 0xDC00...0xDFFF:
            return Self.replacement
        default:
            return Unicode.Scalar(unit) ?? Self.replacement
        }
    }

    private func hexUnit(at position: Int, end: Int) -> UInt16? {
        guard position + 4 <= end else { return nil }
        var unit: UInt16 = 0
        for byte in bytes[position..<position + 4] {
            guard let digit = Self.hexDigit(byte) else { return nil }
            unit = unit << 4 | UInt16(digit)
        }
        return unit
    }

    private static func hexDigit(_ byte: UInt8) -> UInt8? {
        switch byte {
        case UInt8(ascii: "0")...UInt8(ascii: "9"): byte - UInt8(ascii: "0")
        case UInt8(ascii: "a")...UInt8(ascii: "f"): byte - UInt8(ascii: "a") + 10
        case UInt8(ascii: "A")...UInt8(ascii: "F"): byte - UInt8(ascii: "A") + 10
        default: nil
        }
    }

    private static func simpleEscape(_ code: UInt8) -> UInt8? {
        switch code {
        case Byte.quote, Byte.backslash, Byte.slash: code
        case UInt8(ascii: "b"): 0x08
        case UInt8(ascii: "f"): 0x0C
        case UInt8(ascii: "n"): 0x0A
        case UInt8(ascii: "r"): 0x0D
        case UInt8(ascii: "t"): 0x09
        default: nil
        }
    }
}

extension JSONReader {
    /// The bytes JSON's grammar names. Nested, so it never meets Darwin's `Byte` type alias.
    private enum Byte {
        static let quote = UInt8(ascii: "\"")
        static let backslash = UInt8(ascii: "\\")
        static let slash = UInt8(ascii: "/")
        static let openBrace = UInt8(ascii: "{")
        static let closeBrace = UInt8(ascii: "}")
        static let openBracket = UInt8(ascii: "[")
        static let closeBracket = UInt8(ascii: "]")
        static let colon = UInt8(ascii: ":")
        static let comma = UInt8(ascii: ",")
        static let minus = UInt8(ascii: "-")
        static let plus = UInt8(ascii: "+")
        static let dot = UInt8(ascii: ".")
        static let zero = UInt8(ascii: "0")
        static let nine = UInt8(ascii: "9")
        static let letterE = UInt8(ascii: "e")
        static let capitalE = UInt8(ascii: "E")
        static let letterF = UInt8(ascii: "f")
        static let letterN = UInt8(ascii: "n")
        static let letterT = UInt8(ascii: "t")
        static let letterU = UInt8(ascii: "u")
    }
}
