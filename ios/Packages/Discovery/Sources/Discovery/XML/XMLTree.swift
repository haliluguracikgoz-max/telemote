import Foundation

/// One element of a parsed XML document: enough for UPnP device descriptions and Roku ECP answers.
struct XMLNode: Hashable, Sendable {
    /// The name as written, including any namespace prefix.
    var name: String
    var attributes: [String: String]
    var children: [XMLNode]
    /// Character data directly inside the element (entities decoded, CDATA included), untrimmed.
    var text: String

    /// The name without its namespace prefix.
    var localName: String {
        guard let colon = name.lastIndex(of: ":") else { return name }
        return String(name[name.index(after: colon)...])
    }

    /// The text without surrounding whitespace; nil when nothing is left.
    var trimmedText: String? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }

    /// The first child called `localName`: for a repeated element, the first one wins.
    func child(_ localName: String) -> XMLNode? {
        children.first { $0.localName == localName }
    }

    func children(named localName: String) -> [XMLNode] {
        children.filter { $0.localName == localName }
    }

    /// The trimmed text of the first child called `localName`; nil when it is missing or empty.
    func value(_ localName: String) -> String? {
        child(localName)?.trimmedText
    }
}

enum XMLParseError: Error, Hashable, Sendable {
    case tooLarge
    case invalidEncoding
    case forbiddenCharacter
    /// A DOCTYPE or other `<!` declaration: refused, so no entity expansion or external entities.
    case declarationNotAllowed
    case malformed
    case tooDeep
    case tooManyElements
    case invalidEntity
}

struct XMLParserLimits: Hashable, Sendable {
    var maximumBytes = 1_048_576
    var maximumDepth = 64
    var maximumElements = 20_000
    var maximumAttributes = 64
    var maximumNameLength = 256
}

/// A small, strict, iterative XML parser for answers from devices on the local network. It accepts
/// UTF-8 only (a byte order mark is skipped), refuses DTDs, control characters, undefined
/// entities and anything that is not well-formed, and stops at the limits.
enum XMLTree {
    static func parse(_ data: Data, limits: XMLParserLimits = XMLParserLimits()) throws -> XMLNode {
        guard data.count <= limits.maximumBytes else { throw XMLParseError.tooLarge }
        var bytes = [UInt8](data)
        if bytes.starts(with: [0xEF, 0xBB, 0xBF]) {
            bytes.removeFirst(3)
        }
        guard String(validating: bytes, as: UTF8.self) != nil else { throw XMLParseError.invalidEncoding }
        guard bytes.allSatisfy(ASCIIByte.isTextByte) else { throw XMLParseError.forbiddenCharacter }
        var parser = XMLByteParser(bytes: bytes, limits: limits)
        return try parser.parseDocument()
    }
}

private struct XMLByteParser {
    private struct OpenElement {
        var name: String
        var attributes: [String: String]
        var children: [XMLNode] = []
        var text: [UInt8] = []
    }

    private static let instructionStart = Array("<?".utf8)
    private static let instructionEnd = Array("?>".utf8)
    private static let commentStart = Array("<!--".utf8)
    private static let commentEnd = Array("-->".utf8)
    private static let cdataStart = Array("<![CDATA[".utf8)
    private static let cdataEnd = Array("]]>".utf8)
    private static let declarationStart = Array("<!".utf8)
    private static let endTagStart = Array("</".utf8)
    private static let emptyTagEnd = Array("/>".utf8)
    private static let lessThan = UInt8(ascii: "<")
    private static let greaterThan = UInt8(ascii: ">")
    private static let ampersand = UInt8(ascii: "&")
    private static let semicolon = UInt8(ascii: ";")
    private static let equals = UInt8(ascii: "=")
    private static let doubleQuote = UInt8(ascii: "\"")
    private static let singleQuote = UInt8(ascii: "'")

    private let bytes: [UInt8]
    private let limits: XMLParserLimits
    private var index = 0
    private var stack: [OpenElement] = []
    private var root: XMLNode?
    private var elementCount = 0

    init(bytes: [UInt8], limits: XMLParserLimits) {
        self.bytes = bytes
        self.limits = limits
    }

    mutating func parseDocument() throws -> XMLNode {
        while index < bytes.count {
            if bytes[index] == Self.lessThan {
                try parseMarkup()
            } else {
                try parseCharacterData()
            }
        }
        guard stack.isEmpty, let root else { throw XMLParseError.malformed }
        return root
    }

    // MARK: - Markup

    private mutating func parseMarkup() throws {
        if matches(Self.instructionStart) {
            index = try position(after: Self.instructionEnd, from: index + 2)
        } else if matches(Self.commentStart) {
            index = try position(after: Self.commentEnd, from: index + 4)
        } else if matches(Self.cdataStart) {
            guard !stack.isEmpty else { throw XMLParseError.malformed }
            let start = index + Self.cdataStart.count
            let end = try position(after: Self.cdataEnd, from: start)
            stack[stack.count - 1].text.append(contentsOf: bytes[start..<(end - Self.cdataEnd.count)])
            index = end
        } else if matches(Self.declarationStart) {
            throw XMLParseError.declarationNotAllowed
        } else if matches(Self.endTagStart) {
            try parseEndTag()
        } else {
            try parseStartTag()
        }
    }

    private mutating func parseStartTag() throws {
        guard root == nil else { throw XMLParseError.malformed }
        guard stack.count < limits.maximumDepth else { throw XMLParseError.tooDeep }
        elementCount += 1
        guard elementCount <= limits.maximumElements else { throw XMLParseError.tooManyElements }
        index += 1
        let name = try parseName()
        let (attributes, isEmptyElement) = try parseAttributes()
        if isEmptyElement {
            close(XMLNode(name: name, attributes: attributes, children: [], text: ""))
        } else {
            stack.append(OpenElement(name: name, attributes: attributes))
        }
    }

    /// Reads attributes up to the end of a start tag. Returns them and whether the tag was empty (`/>`).
    private mutating func parseAttributes() throws -> ([String: String], Bool) {
        var attributes: [String: String] = [:]
        while true {
            let hadSpace = skipWhitespace()
            guard index < bytes.count else { throw XMLParseError.malformed }
            if bytes[index] == Self.greaterThan {
                index += 1
                return (attributes, false)
            }
            if matches(Self.emptyTagEnd) {
                index += 2
                return (attributes, true)
            }
            guard hadSpace, attributes.count < limits.maximumAttributes else { throw XMLParseError.malformed }
            let (name, value) = try parseAttribute()
            guard attributes[name] == nil else { throw XMLParseError.malformed }
            attributes[name] = value
        }
    }

    private mutating func parseAttribute() throws -> (String, String) {
        let name = try parseName()
        skipWhitespace()
        guard index < bytes.count, bytes[index] == Self.equals else { throw XMLParseError.malformed }
        index += 1
        skipWhitespace()
        guard index < bytes.count, bytes[index] == Self.doubleQuote || bytes[index] == Self.singleQuote else {
            throw XMLParseError.malformed
        }
        let quote = bytes[index]
        index += 1
        var value: [UInt8] = []
        while index < bytes.count, bytes[index] != quote {
            if bytes[index] == Self.lessThan {
                throw XMLParseError.malformed
            }
            if bytes[index] == Self.ampersand {
                let decoded = try parseEntity()
                value.append(contentsOf: decoded)
            } else {
                value.append(bytes[index])
                index += 1
            }
        }
        guard index < bytes.count else { throw XMLParseError.malformed }
        index += 1
        let text = try string(value)
        return (name, text)
    }

    private mutating func parseEndTag() throws {
        index += Self.endTagStart.count
        let name = try parseName()
        skipWhitespace()
        guard index < bytes.count, bytes[index] == Self.greaterThan, let open = stack.popLast(), open.name == name
        else { throw XMLParseError.malformed }
        index += 1
        let text = try string(open.text)
        close(XMLNode(name: open.name, attributes: open.attributes, children: open.children, text: text))
    }

    private mutating func close(_ node: XMLNode) {
        if stack.isEmpty {
            root = node
        } else {
            stack[stack.count - 1].children.append(node)
        }
    }

    // MARK: - Character data

    private mutating func parseCharacterData() throws {
        guard !stack.isEmpty else {
            // Outside the root element only whitespace may appear.
            while index < bytes.count, bytes[index] != Self.lessThan {
                guard Self.isWhitespace(bytes[index]) else { throw XMLParseError.malformed }
                index += 1
            }
            return
        }
        while index < bytes.count, bytes[index] != Self.lessThan {
            if bytes[index] == Self.ampersand {
                let decoded = try parseEntity()
                stack[stack.count - 1].text.append(contentsOf: decoded)
            } else {
                stack[stack.count - 1].text.append(bytes[index])
                index += 1
            }
        }
    }

    /// Decodes the entity or character reference at `index` (which points at `&`) to UTF-8.
    private mutating func parseEntity() throws -> [UInt8] {
        let start = index + 1
        var end = start
        while end < bytes.count, bytes[end] != Self.semicolon, end - start <= 10 {
            end += 1
        }
        guard end < bytes.count, bytes[end] == Self.semicolon, end > start,
            let name = String(validating: bytes[start..<end], as: UTF8.self)
        else { throw XMLParseError.invalidEntity }
        index = end + 1
        switch name {
        case "lt":
            return [Self.lessThan]
        case "gt":
            return [Self.greaterThan]
        case "amp":
            return [Self.ampersand]
        case "quot":
            return [Self.doubleQuote]
        case "apos":
            return [Self.singleQuote]
        default:
            return try Self.characterReference(name)
        }
    }

    /// `#NNN` or `#xHHH`, limited to the characters XML allows (so `&#0;` is refused).
    private static func characterReference(_ name: String) throws -> [UInt8] {
        guard name.hasPrefix("#") else { throw XMLParseError.invalidEntity }
        var digits = name.dropFirst()
        var radix = 10
        if digits.hasPrefix("x") {
            digits = digits.dropFirst()
            radix = 16
        }
        let allDigits = digits.allSatisfy { $0.isASCII && (radix == 16 ? $0.isHexDigit : $0.isNumber) }
        guard !digits.isEmpty, allDigits, let value = UInt32(digits, radix: radix), isXMLCharacter(value),
            let scalar = Unicode.Scalar(value)
        else { throw XMLParseError.invalidEntity }
        return Array(String(Character(scalar)).utf8)
    }

    private static func isXMLCharacter(_ value: UInt32) -> Bool {
        switch value {
        case 0x9, 0xA, 0xD, 0x20...0xD7FF, 0xE000...0xFFFD, 0x10000...0x10FFFF:
            return true
        default:
            return false
        }
    }
}

// MARK: - Names and helpers

extension XMLByteParser {
    private mutating func parseName() throws -> String {
        let start = index
        while index < bytes.count, Self.isNameByte(bytes[index], isFirst: index == start) {
            index += 1
        }
        guard index > start, index - start <= limits.maximumNameLength else { throw XMLParseError.malformed }
        return try string(bytes[start..<index])
    }

    /// ASCII letters, `_` and `:` (digits, `-` and `.` after the first byte), and any non-ASCII byte.
    private static func isNameByte(_ byte: UInt8, isFirst: Bool) -> Bool {
        switch byte {
        case 0x41...0x5A, 0x61...0x7A, 0x5F, 0x3A, 0x80...0xFF:
            return true
        case 0x30...0x39, 0x2D, 0x2E:
            return !isFirst
        default:
            return false
        }
    }

    private static func isWhitespace(_ byte: UInt8) -> Bool {
        byte == ASCIIByte.space || byte == ASCIIByte.tab || byte == ASCIIByte.lineFeed
            || byte == ASCIIByte.carriageReturn
    }

    @discardableResult
    private mutating func skipWhitespace() -> Bool {
        let start = index
        while index < bytes.count, Self.isWhitespace(bytes[index]) {
            index += 1
        }
        return index > start
    }

    private func matches(_ pattern: [UInt8]) -> Bool {
        matches(pattern, at: index)
    }

    private func matches(_ pattern: [UInt8], at position: Int) -> Bool {
        guard position + pattern.count <= bytes.count else { return false }
        return bytes[position..<(position + pattern.count)].elementsEqual(pattern)
    }

    /// The index just past the first `pattern` at or after `start`.
    private func position(after pattern: [UInt8], from start: Int) throws -> Int {
        var position = start
        while position + pattern.count <= bytes.count {
            if matches(pattern, at: position) {
                return position + pattern.count
            }
            position += 1
        }
        throw XMLParseError.malformed
    }

    private func string(_ bytes: some Collection<UInt8>) throws -> String {
        guard let text = String(validating: bytes, as: UTF8.self) else { throw XMLParseError.invalidEncoding }
        return text
    }
}
