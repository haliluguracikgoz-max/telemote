import Foundation

/// A minimal DER (ITU-T X.690) encoder: what Telemote needs to build X.509 client certificates.
/// Foundation only, so it is unit tested on Linux. `DERReader` is the matching reader.
public enum DER {
    /// The ASN.1 tags used here (universal class unless noted).
    public enum Tag {
        public static let boolean: UInt8 = 0x01
        public static let integer: UInt8 = 0x02
        public static let bitString: UInt8 = 0x03
        public static let octetString: UInt8 = 0x04
        public static let null: UInt8 = 0x05
        public static let objectIdentifier: UInt8 = 0x06
        public static let utf8String: UInt8 = 0x0C
        public static let printableString: UInt8 = 0x13
        public static let utcTime: UInt8 = 0x17
        public static let generalizedTime: UInt8 = 0x18
        public static let sequence: UInt8 = 0x30
        public static let set: UInt8 = 0x31

        /// The context-specific, constructed tag `[number]` (EXPLICIT tagging), for numbers 0...30.
        public static func contextSpecific(_ number: UInt8) -> UInt8 {
            0xA0 | (number & 0x1F)
        }
    }

    /// The encoded NULL value.
    public static let null = Data([Tag.null, 0x00])

    /// A tag-length-value element with a definite length.
    public static func element(tag: UInt8, content: Data) -> Data {
        var encoded = Data([tag])
        encoded.append(length(of: content.count))
        encoded.append(content)
        return encoded
    }

    /// A SEQUENCE of already encoded elements.
    public static func sequence(_ elements: [Data]) -> Data {
        element(tag: Tag.sequence, content: concatenated(elements))
    }

    /// A SET OF already encoded elements, in the ascending order DER requires.
    public static func set(_ elements: [Data]) -> Data {
        element(tag: Tag.set, content: concatenated(elements.sorted { $0.lexicographicallyPrecedes($1) }))
    }

    /// EXPLICIT tagging: the context-specific tag `[number]` around one encoded element.
    public static func explicit(_ number: UInt8, wrapping inner: Data) -> Data {
        element(tag: Tag.contextSpecific(number), content: inner)
    }

    /// An INTEGER from a Swift integer (two's complement, minimal length).
    public static func integer(_ value: Int) -> Data {
        var octets: [UInt8] = []
        var remaining = value
        repeat {
            octets.insert(UInt8(truncatingIfNeeded: remaining), at: 0)
            remaining >>= 8
        } while !isComplete(remaining: remaining, leadingOctet: octets[0])
        return element(tag: Tag.integer, content: Data(octets))
    }

    /// An INTEGER from the big-endian magnitude of a non-negative number: leading zero octets are
    /// dropped, and one zero octet is added when the high bit is set (so the value stays positive).
    public static func unsignedInteger(_ magnitude: Data) -> Data {
        var octets = Array(magnitude.drop(while: { $0 == 0 }))
        if octets.isEmpty {
            octets = [0]
        } else if octets[0] & 0x80 != 0 {
            octets.insert(0, at: 0)
        }
        return element(tag: Tag.integer, content: Data(octets))
    }

    public static func boolean(_ value: Bool) -> Data {
        element(tag: Tag.boolean, content: Data([value ? 0xFF : 0x00]))
    }

    public static func octetString(_ bytes: Data) -> Data {
        element(tag: Tag.octetString, content: bytes)
    }

    /// A BIT STRING whose last octet has `unusedBits` padding bits (0 for keys and signatures).
    public static func bitString(_ bytes: Data, unusedBits: UInt8 = 0) -> Data {
        var content = Data([unusedBits])
        content.append(bytes)
        return element(tag: Tag.bitString, content: content)
    }

    public static func utf8String(_ text: String) -> Data {
        element(tag: Tag.utf8String, content: Data(text.utf8))
    }

    /// The definite length octets for `count` content octets: short form below 128, long form above.
    static func length(of count: Int) -> Data {
        guard count >= 0x80 else { return Data([UInt8(max(count, 0))]) }
        var octets: [UInt8] = []
        var remaining = count
        while remaining > 0 {
            octets.insert(UInt8(truncatingIfNeeded: remaining), at: 0)
            remaining >>= 8
        }
        return Data([0x80 | UInt8(octets.count)] + octets)
    }

    /// True once the octets written so far encode the whole value: the rest is only sign extension.
    private static func isComplete(remaining: Int, leadingOctet: UInt8) -> Bool {
        (remaining == 0 && leadingOctet & 0x80 == 0) || (remaining == -1 && leadingOctet & 0x80 != 0)
    }

    private static func concatenated(_ elements: [Data]) -> Data {
        var result = Data()
        for part in elements {
            result.append(part)
        }
        return result
    }
}

/// An ASN.1 OBJECT IDENTIFIER.
public struct ASN1ObjectIdentifier: Hashable, Sendable, CustomStringConvertible {
    /// The arcs, for example [1, 2, 840, 113549, 1, 1, 11].
    public let arcs: [UInt64]

    /// Parses dotted text such as "1.2.840.113549.1.1.11"; nil when it is not a valid identifier.
    public init?(_ dotted: String) {
        var arcs: [UInt64] = []
        for part in dotted.split(separator: ".", omittingEmptySubsequences: false) {
            guard !part.isEmpty, part.allSatisfy({ $0.isASCII && $0.isNumber }), let arc = UInt64(part) else {
                return nil
            }
            arcs.append(arc)
        }
        self.init(arcs: arcs)
    }

    /// nil unless there are at least two arcs, the first is 0, 1 or 2 and the second fits under it.
    public init?(arcs: [UInt64]) {
        guard arcs.count >= 2, arcs[0] <= 2, arcs[0] == 2 || arcs[1] < 40, arcs[1] <= UInt64.max - 80 else {
            return nil
        }
        self.arcs = arcs
    }

    private init(known arcs: [UInt64]) {
        self.arcs = arcs
    }

    /// The complete DER encoding (tag, length and content).
    public var der: Data {
        var content = Self.base128(arcs[0] * 40 + arcs[1])
        for arc in arcs.dropFirst(2) {
            content.append(Self.base128(arc))
        }
        return DER.element(tag: DER.Tag.objectIdentifier, content: content)
    }

    public var description: String {
        arcs.map { String($0) }.joined(separator: ".")
    }

    /// rsaEncryption (PKCS #1).
    public static let rsaEncryption = ASN1ObjectIdentifier(known: [1, 2, 840, 113_549, 1, 1, 1])
    /// sha256WithRSAEncryption (PKCS #1).
    public static let sha256WithRSAEncryption = ASN1ObjectIdentifier(known: [1, 2, 840, 113_549, 1, 1, 11])
    /// id-at-commonName (X.520).
    public static let commonName = ASN1ObjectIdentifier(known: [2, 5, 4, 3])

    private static func base128(_ value: UInt64) -> Data {
        var octets: [UInt8] = [UInt8(value & 0x7F)]
        var remaining = value >> 7
        while remaining > 0 {
            octets.insert(0x80 | UInt8(remaining & 0x7F), at: 0)
            remaining >>= 7
        }
        return Data(octets)
    }
}

/// Why DER input was rejected.
public enum DERError: Error, Hashable, Sendable {
    /// The input ends inside an element.
    case truncated
    /// An indefinite length (BER, never DER).
    case indefiniteLength
    /// A length of more than four octets, or a tag number above 30 (high-tag-number form).
    case unsupported
    /// The structure needs another element here.
    case unexpectedTag(expected: UInt8, found: UInt8)
    /// The content is malformed for its type, or an algorithm other than the expected one.
    case invalidContent
    /// Bytes follow the element that should end the input.
    case trailingData
}

/// Reads DER elements one after another. It never reads past its input, rejects indefinite lengths
/// and high tag numbers, and copies only the elements it returns, so it is safe for untrusted input
/// such as the certificates TVs present.
public struct DERReader: Sendable {
    /// One element: its tag, its content octets and its complete encoding.
    public struct Element: Hashable, Sendable {
        public let tag: UInt8
        public let content: Data
        public let encoded: Data
    }

    private let bytes: [UInt8]
    private var offset = 0

    public init(_ data: Data) {
        bytes = Array(data)
    }

    public var isAtEnd: Bool { offset >= bytes.count }

    /// The tag of the next element, without reading it.
    public var nextTag: UInt8? { isAtEnd ? nil : bytes[offset] }

    /// Reads the next element. On error the reader does not move.
    public mutating func next() throws -> Element {
        var cursor = offset
        guard bytes.count - cursor >= 2 else { throw DERError.truncated }
        let tag = bytes[cursor]
        guard tag & 0x1F != 0x1F else { throw DERError.unsupported }
        let first = bytes[cursor + 1]
        cursor += 2
        var length = Int(first)
        if first & 0x80 != 0 {
            let count = Int(first & 0x7F)
            guard count != 0 else { throw DERError.indefiniteLength }
            guard count <= 4 else { throw DERError.unsupported }
            guard bytes.count - cursor >= count else { throw DERError.truncated }
            var value: UInt64 = 0
            for octet in bytes[cursor..<(cursor + count)] {
                value = value << 8 | UInt64(octet)
            }
            cursor += count
            guard value <= UInt64(bytes.count - cursor) else { throw DERError.truncated }
            length = Int(value)
        }
        guard bytes.count - cursor >= length else { throw DERError.truncated }
        let end = cursor + length
        let element = Element(tag: tag, content: Data(bytes[cursor..<end]), encoded: Data(bytes[offset..<end]))
        offset = end
        return element
    }

    /// Reads the next element, which must have `tag`.
    public mutating func read(_ tag: UInt8) throws -> Element {
        let element = try next()
        guard element.tag == tag else { throw DERError.unexpectedTag(expected: tag, found: element.tag) }
        return element
    }

    /// A reader over the content of the next element, which must be the constructed `tag`.
    public mutating func readConstructed(_ tag: UInt8 = DER.Tag.sequence) throws -> DERReader {
        let element = try read(tag)
        return DERReader(element.content)
    }

    /// The next element when it has `tag`, else nil (OPTIONAL and DEFAULT fields).
    public mutating func readIfPresent(_ tag: UInt8) throws -> Element? {
        guard nextTag == tag else { return nil }
        return try next()
    }

    /// Throws `trailingData` unless every byte was read.
    public func finish() throws {
        guard isAtEnd else { throw DERError.trailingData }
    }
}

extension DERReader.Element {
    /// The big-endian magnitude of a non-negative INTEGER without leading zero octets (zero is one
    /// zero octet); nil for other tags and for negative or empty integers.
    public var unsignedIntegerMagnitude: Data? {
        guard tag == DER.Tag.integer, let first = content.first, first & 0x80 == 0 else { return nil }
        let magnitude = content.drop(while: { $0 == 0 })
        return magnitude.isEmpty ? Data([0]) : Data(magnitude)
    }
}
