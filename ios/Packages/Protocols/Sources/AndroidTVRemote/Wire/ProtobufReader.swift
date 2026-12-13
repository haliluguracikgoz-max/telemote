import Foundation

/// Protobuf wire types. Groups (3 and 4) are not used by the Android TV messages and are rejected.
enum WireType: UInt8, Sendable {
    case varint = 0
    case fixed64 = 1
    case lengthDelimited = 2
    case fixed32 = 5
}

/// Reads the fields of one protobuf message (docs/protocols/androidtv.md §12). Defensive: every
/// length is checked against the bytes that are left, varints are at most 10 bytes, tags must fit in
/// 32 bits, and messages nest at most `maximumDepth` deep. Errors are `WireError`s; nothing traps.
struct ProtobufReader {
    /// Nesting limit. The outer message is depth 1 (`max_message_depth` in the fuzz fixtures).
    static let maximumDepth = 32

    private let buffer: [UInt8]
    private var position: Int
    private let end: Int
    private let depth: Int

    /// A reader for a whole top-level message.
    init(_ bytes: [UInt8]) {
        buffer = bytes
        position = 0
        end = bytes.count
        depth = 1
    }

    /// A reader for a nested message: `range` of `buffer`, at nesting `depth`.
    init(buffer: [UInt8], range: Range<Int>, depth: Int) throws {
        guard depth <= Self.maximumDepth else { throw WireError.maxDepth }
        self.buffer = buffer
        position = range.lowerBound
        end = range.upperBound
        self.depth = depth
    }

    /// The next field, or nil at the end of the message.
    mutating func nextField() throws -> ProtobufField? {
        guard position < end else { return nil }
        let tag = try readVarint()
        guard tag <= 0xFFFF_FFFF else { throw WireError.invalidTag }
        let number = Int(tag >> 3)
        let rawWireType = UInt8(truncatingIfNeeded: tag & 7)
        guard number != 0 else { throw WireError.invalidFieldNumber }
        guard rawWireType != 3, rawWireType != 4 else { throw WireError.groupNotSupported }
        guard let wireType = WireType(rawValue: rawWireType) else { throw WireError.invalidWireType }
        let value = try readValue(wireType)
        return ProtobufField(number: number, value: value, buffer: buffer, depth: depth)
    }

    private mutating func readValue(_ wireType: WireType) throws -> ProtobufField.Value {
        switch wireType {
        case .varint:
            return try .varint(readVarint())
        case .fixed64:
            return try .fixed64(readLittleEndian(byteCount: 8))
        case .fixed32:
            return try .fixed32(UInt32(truncatingIfNeeded: readLittleEndian(byteCount: 4)))
        case .lengthDelimited:
            let length = try readVarint()
            guard length <= UInt64(end - position) else { throw WireError.truncated }
            let start = position
            position += Int(length)
            return .lengthDelimited(start..<position)
        }
    }

    private mutating func readLittleEndian(byteCount: Int) throws -> UInt64 {
        guard end - position >= byteCount else { throw WireError.truncated }
        var value: UInt64 = 0
        for offset in 0..<byteCount {
            value |= UInt64(buffer[position + offset]) << (8 * offset)
        }
        position += byteCount
        return value
    }

    /// At most 10 bytes; bits above 64 are dropped, as every protobuf runtime does.
    private mutating func readVarint() throws -> UInt64 {
        var value: UInt64 = 0
        for index in 0..<10 {
            guard position < end else { throw WireError.truncated }
            let byte = buffer[position]
            position += 1
            value |= UInt64(byte & 0x7F) << (7 * index)
            if byte & 0x80 == 0 {
                return value
            }
        }
        throw WireError.varintTooLong
    }
}

/// One field read from a message: its number and its raw value, with typed accessors that check
/// the wire type (`WireError.wireTypeMismatch` otherwise).
struct ProtobufField {
    enum Value: Hashable, Sendable {
        case varint(UInt64)
        case fixed64(UInt64)
        case lengthDelimited(Range<Int>)
        case fixed32(UInt32)
    }

    let number: Int
    let value: Value
    /// The buffer that `lengthDelimited` ranges point into (shared, not copied).
    private let buffer: [UInt8]
    /// Nesting depth of the message this field belongs to.
    private let depth: Int

    init(number: Int, value: Value, buffer: [UInt8], depth: Int) {
        self.number = number
        self.value = value
        self.buffer = buffer
        self.depth = depth
    }

    /// An `int32` or enum value: the low 32 bits of the varint, as protobuf runtimes read them.
    func int32() throws -> Int32 {
        try Int32(truncatingIfNeeded: varint())
    }

    func uint32() throws -> UInt32 {
        try UInt32(truncatingIfNeeded: varint())
    }

    func bool() throws -> Bool {
        try varint() != 0
    }

    func bytes() throws -> [UInt8] {
        try Array(buffer[range()])
    }

    /// A `string` field: valid UTF-8 or `WireError.invalidUTF8`.
    func string() throws -> String {
        let utf8 = try buffer[range()]
        guard let text = String(validating: utf8, as: UTF8.self) else { throw WireError.invalidUTF8 }
        return text
    }

    /// A reader for an embedded message, one level deeper.
    func message() throws -> ProtobufReader {
        try ProtobufReader(buffer: buffer, range: range(), depth: depth + 1)
    }

    private func varint() throws -> UInt64 {
        guard case .varint(let raw) = value else { throw WireError.wireTypeMismatch }
        return raw
    }

    private func range() throws -> Range<Int> {
        guard case .lengthDelimited(let range) = value else { throw WireError.wireTypeMismatch }
        return range
    }
}
