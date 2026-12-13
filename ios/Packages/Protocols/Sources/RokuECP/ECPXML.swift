import Foundation
import RemoteCore

/// One element of an ECP XML answer.
struct ECPXMLElement: Hashable, Sendable {
    var name: String
    var attributes: [String: String] = [:]
    var children: [ECPXMLElement] = []
    /// Every piece of character data directly inside the element (CDATA included, entities
    /// decoded), untrimmed.
    var text = ""

    /// The first child element called `name`: the first occurrence of a repeated element wins.
    func child(_ name: String) -> ECPXMLElement? {
        children.first { $0.name == name }
    }

    /// The trimmed text of the first child called `name`; nil when there is no such child.
    func childText(_ name: String) -> String? {
        child(name).map { ECPText.trimmed($0.text) }
    }

    /// The trimmed value of an attribute; nil when the element does not have it.
    func attribute(_ name: String) -> String? {
        attributes[name].map { ECPText.trimmed($0) }
    }
}

/// A small non-validating XML parser for ECP answers, with the rules of the reference client in
/// `tools/mock-tvs/roku/lib/reference.mjs` (docs/protocols/roku.md section 9.3): UTF-8 only (one
/// leading byte order mark is skipped), no DOCTYPE or other `<!` declarations (so no entity
/// expansion and no external entities), no control characters, at most 64 levels of nesting and
/// 1 MiB, exactly one root element. Every failure is `TVError.protocolViolation` with a static
/// reason. The parser is iterative, so hostile nesting cannot exhaust the stack.
///
/// FoundationXML's `XMLParser` exists on Linux too, but it sits on libxml2 there and on Apple's
/// parser elsewhere, so its handling of DOCTYPE, entities and broken input differs between the
/// platforms. This parser gives the same answer everywhere, and the same as the reference.
enum ECPXML {
    static let maximumBytes = 1_048_576
    static let maximumDepth = 64

    static func parse(_ data: Data) throws -> ECPXMLElement {
        guard data.count <= maximumBytes else {
            throw TVError.protocolViolation("XML body too large")
        }
        guard let text = String(validating: data, as: UTF8.self) else {
            throw TVError.protocolViolation("XML body is not UTF-8")
        }
        var scalars = Array(text.unicodeScalars)
        if scalars.first == "\u{FEFF}" {
            scalars.removeFirst()
        }
        guard !scalars.contains(where: isForbidden) else {
            throw TVError.protocolViolation("Control character in XML body")
        }
        var parser = ECPXMLParser(scalars: scalars)
        return try parser.parse()
    }

    /// Control characters XML 1.0 does not allow, and the noncharacters U+FFFE and U+FFFF.
    static func isForbidden(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x00...0x08, 0x0B, 0x0C, 0x0E...0x1F, 0xFFFE, 0xFFFF:
            return true
        default:
            return false
        }
    }
}

/// The parsing state over the Unicode scalars of one document.
private struct ECPXMLParser {
    static let malformed = TVError.protocolViolation("Malformed XML")

    let scalars: [Unicode.Scalar]
    var index = 0
    /// Open elements, innermost last. Finished elements are attached to their parent on close.
    var stack: [ECPXMLElement] = []
    var root: ECPXMLElement?

    mutating func parse() throws -> ECPXMLElement {
        while index < scalars.count {
            try step()
        }
        guard stack.isEmpty, let root else {
            throw Self.malformed
        }
        return root
    }

    private mutating func step() throws {
        guard scalars[index] == "<" else {
            try readText()
            return
        }
        if starts(with: "<?") {
            index = try position(after: "?>", from: index + 2)
        } else if starts(with: "<!--") {
            index = try position(after: "-->", from: index + 4)
        } else if starts(with: "<![CDATA[") {
            try readCDATA()
        } else if starts(with: "<!") {
            throw TVError.protocolViolation("XML declarations are refused")
        } else if starts(with: "</") {
            try readEndTag()
        } else {
            try readStartTag()
        }
    }

    private mutating func readText() throws {
        let end = scalars[index...].firstIndex(of: "<") ?? scalars.count
        let chunk = scalars[index..<end]
        index = end
        guard !stack.isEmpty else {
            guard chunk.allSatisfy(ECPText.isWhitespace) else {
                throw TVError.protocolViolation("Text outside the root element")
            }
            return
        }
        let decoded = try ECPXMLEntities.decode(chunk)
        stack[stack.count - 1].text += decoded
    }

    private mutating func readCDATA() throws {
        guard !stack.isEmpty else {
            throw TVError.protocolViolation("CDATA outside the root element")
        }
        let start = index + 9
        let end = try position(after: "]]>", from: start)
        stack[stack.count - 1].text += ECPText.string(scalars[start..<(end - 3)])
        index = end
    }

    private mutating func readEndTag() throws {
        index += 2
        let name = try readName()
        skipWhitespace()
        guard index < scalars.count, scalars[index] == ">" else {
            throw Self.malformed
        }
        index += 1
        guard let element = stack.popLast(), element.name == name else {
            throw Self.malformed
        }
        attach(element)
    }

    private mutating func readStartTag() throws {
        index += 1
        guard root == nil else {
            throw TVError.protocolViolation("Content after the root element")
        }
        let name = try readName()
        var element = ECPXMLElement(name: name)
        while true {
            let before = index
            skipWhitespace()
            if starts(with: "/>") {
                index += 2
                attach(element)
                return
            }
            if index < scalars.count, scalars[index] == ">" {
                index += 1
                stack.append(element)
                guard stack.count <= ECPXML.maximumDepth else {
                    throw TVError.protocolViolation("XML nested too deeply")
                }
                return
            }
            guard index != before else {
                throw Self.malformed
            }
            try readAttribute(into: &element)
        }
    }

    private mutating func readAttribute(into element: inout ECPXMLElement) throws {
        let name = try readName()
        skipWhitespace()
        guard index < scalars.count, scalars[index] == "=" else {
            throw Self.malformed
        }
        index += 1
        skipWhitespace()
        guard index < scalars.count, scalars[index] == "\"" || scalars[index] == "'" else {
            throw Self.malformed
        }
        let quote = scalars[index]
        guard let end = scalars[(index + 1)...].firstIndex(of: quote) else {
            throw Self.malformed
        }
        let raw = scalars[(index + 1)..<end]
        guard !raw.contains("<"), element.attributes[name] == nil else {
            throw Self.malformed
        }
        element.attributes[name] = try ECPXMLEntities.decode(raw)
        index = end + 1
    }

    /// Adds a finished element to its parent, or makes it the root.
    private mutating func attach(_ element: ECPXMLElement) {
        if stack.isEmpty {
            root = element
        } else {
            stack[stack.count - 1].children.append(element)
        }
    }

    private mutating func readName() throws -> String {
        let start = index
        guard index < scalars.count, Self.isNameStart(scalars[index]) else {
            throw Self.malformed
        }
        index += 1
        while index < scalars.count, Self.isNameCharacter(scalars[index]) {
            index += 1
        }
        return ECPText.string(scalars[start..<index])
    }

    private mutating func skipWhitespace() {
        while index < scalars.count, ECPText.isWhitespace(scalars[index]) {
            index += 1
        }
    }

    private func starts(with literal: String) -> Bool {
        var position = index
        for scalar in literal.unicodeScalars {
            guard position < scalars.count, scalars[position] == scalar else {
                return false
            }
            position += 1
        }
        return true
    }

    /// The index just past the first `literal` at or after `start`.
    private func position(after literal: String, from start: Int) throws -> Int {
        let pattern = Array(literal.unicodeScalars)
        var candidate = start
        while candidate + pattern.count <= scalars.count {
            if scalars[candidate..<(candidate + pattern.count)].elementsEqual(pattern) {
                return candidate + pattern.count
            }
            candidate += 1
        }
        throw Self.malformed
    }

    /// ASCII letters, `_`, `:` and every scalar from U+00C0 up (as in the reference).
    private static func isNameStart(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x41...0x5A, 0x61...0x7A, 0x5F, 0x3A:
            return true
        default:
            return scalar.value >= 0xC0
        }
    }

    /// Name start characters, ASCII digits, `-`, `.` and U+00B7.
    private static func isNameCharacter(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x30...0x39, 0x2D, 0x2E, 0xB7:
            return true
        default:
            return isNameStart(scalar)
        }
    }
}

/// Entity references: the five predefined entities and numeric character references. Anything
/// else, a bare `&` included, is refused (there is no DTD that could define entities).
private enum ECPXMLEntities {
    static func decode(_ input: ArraySlice<Unicode.Scalar>) throws -> String {
        guard input.contains("&") else {
            return ECPText.string(input)
        }
        var output = String.UnicodeScalarView()
        var index = input.startIndex
        while index < input.endIndex {
            let scalar = input[index]
            index += 1
            guard scalar == "&" else {
                output.append(scalar)
                continue
            }
            let nameStart = index
            while index < input.endIndex, index - nameStart <= 10, isNameScalar(input[index]) {
                index += 1
            }
            let name = input[nameStart..<index]
            let isTerminated = index < input.endIndex && input[index] == ";"
            guard isTerminated, (1...10).contains(name.count), let resolved = resolve(name) else {
                throw TVError.protocolViolation("Bad entity reference in XML")
            }
            output.append(resolved)
            index += 1
        }
        return String(output)
    }

    private static func isNameScalar(_ scalar: Unicode.Scalar) -> Bool {
        !(scalar == ";" || scalar == "&" || scalar == "<" || ECPText.isWhitespace(scalar))
    }

    private static func resolve(_ name: ArraySlice<Unicode.Scalar>) -> Unicode.Scalar? {
        switch ECPText.string(name) {
        case "amp":
            return "&"
        case "lt":
            return "<"
        case "gt":
            return ">"
        case "quot":
            return "\""
        case "apos":
            return "'"
        default:
            return numericReference(name)
        }
    }

    /// `#123` (1 to 7 decimal digits) or `#x1F` (1 to 6 hexadecimal digits, lowercase `x`) for a
    /// character XML allows.
    private static func numericReference(_ name: ArraySlice<Unicode.Scalar>) -> Unicode.Scalar? {
        guard name.first == "#" else {
            return nil
        }
        var digits = name.dropFirst()
        var isHexadecimal = false
        if digits.first == "x" {
            digits = digits.dropFirst()
            isHexadecimal = true
        }
        let maximumLength = isHexadecimal ? 6 : 7
        let isDigit: (Unicode.Scalar) -> Bool = isHexadecimal ? ECPText.isASCIIHexDigit : ECPText.isASCIIDigit
        guard (1...maximumLength).contains(digits.count), digits.allSatisfy(isDigit) else {
            return nil
        }
        let radix = isHexadecimal ? 16 : 10
        guard let value = UInt32(ECPText.string(digits), radix: radix), isAllowedCharacter(value) else {
            return nil
        }
        return Unicode.Scalar(value)
    }

    private static func isAllowedCharacter(_ value: UInt32) -> Bool {
        switch value {
        case 0x9, 0xA, 0xD, 0x20...0xD7FF, 0xE000...0xFFFD, 0x1_0000...0x10_FFFF:
            return true
        default:
            return false
        }
    }
}

/// Text helpers with the semantics of the reference client (JavaScript `\s` and `trim()`).
enum ECPText {
    /// JavaScript whitespace: tab, line feed, vertical tab, form feed, carriage return, space,
    /// no-break space, the Unicode space separators, line and paragraph separators and U+FEFF.
    static func isWhitespace(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x09...0x0D, 0x20, 0xA0, 0x1680, 0x2000...0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF:
            return true
        default:
            return false
        }
    }

    static func isASCIIDigit(_ scalar: Unicode.Scalar) -> Bool {
        (0x30...0x39).contains(scalar.value)
    }

    static func isASCIIHexDigit(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x30...0x39, 0x41...0x46, 0x61...0x66:
            return true
        default:
            return false
        }
    }

    /// `text` without leading and trailing whitespace (`isWhitespace`).
    static func trimmed(_ text: String) -> String {
        let scalars = text.unicodeScalars
        guard let first = scalars.firstIndex(where: { !isWhitespace($0) }) else {
            return ""
        }
        let last = scalars.lastIndex(where: { !isWhitespace($0) }) ?? first
        return String(scalars[first...last])
    }

    /// Nil for nil and for the empty string.
    static func nonEmpty(_ text: String?) -> String? {
        guard let text, !text.isEmpty else {
            return nil
        }
        return text
    }

    static func string(_ scalars: ArraySlice<Unicode.Scalar>) -> String {
        var view = String.UnicodeScalarView()
        view.append(contentsOf: scalars)
        return String(view)
    }
}
