import Foundation

/// Writes protobuf fields in the order they are added. Messages write their fields in field-number
/// order and skip proto3 default values, so the output matches other runtimes byte for byte
/// (`roundtrip: true` fixtures).
struct ProtobufWriter {
    private(set) var bytes: [UInt8] = []

    mutating func writeVarint(_ value: UInt64) {
        var remaining = value
        while remaining >= 0x80 {
            bytes.append(UInt8(truncatingIfNeeded: remaining) | 0x80)
            remaining >>= 7
        }
        bytes.append(UInt8(truncatingIfNeeded: remaining))
    }

    mutating func writeTag(_ number: Int, _ wireType: WireType) {
        writeVarint(UInt64(number) << 3 | UInt64(wireType.rawValue))
    }

    /// An `int32` or enum value. Negative numbers take 10 bytes, as in every protobuf runtime.
    mutating func writeInt32(_ number: Int, _ value: Int32) {
        writeTag(number, .varint)
        writeVarint(UInt64(bitPattern: Int64(value)))
    }

    mutating func writeUInt32(_ number: Int, _ value: UInt32) {
        writeTag(number, .varint)
        writeVarint(UInt64(value))
    }

    mutating func writeBool(_ number: Int, _ value: Bool) {
        writeTag(number, .varint)
        writeVarint(value ? 1 : 0)
    }

    /// A `bytes` field, or the body of a `string` or embedded message.
    mutating func writeBytes(_ number: Int, _ value: [UInt8]) {
        writeTag(number, .lengthDelimited)
        writeVarint(UInt64(value.count))
        bytes.append(contentsOf: value)
    }

    /// A `string` field. Its length is counted in UTF-8 bytes, not characters.
    mutating func writeString(_ number: Int, _ value: String) {
        writeBytes(number, Array(value.utf8))
    }

    /// An embedded message, written even when it is empty (`12 00` sets an empty message).
    mutating func writeMessage(_ number: Int, _ message: some WireMessage) {
        var nested = ProtobufWriter()
        message.encode(to: &nested)
        writeBytes(number, nested.bytes)
    }

    /// An optional embedded message: embedded messages have explicit presence, so a message that
    /// is set is written even when it is empty, and a missing one is not written.
    mutating func writeMessageIfPresent<Message: WireMessage>(_ number: Int, _ message: Message?) {
        if let message {
            writeMessage(number, message)
        }
    }
}

// proto3 scalars have implicit presence: default values are not written.
extension ProtobufWriter {
    mutating func writeInt32IfSet(_ number: Int, _ value: Int32) {
        if value != 0 {
            writeInt32(number, value)
        }
    }

    mutating func writeUInt32IfSet(_ number: Int, _ value: UInt32) {
        if value != 0 {
            writeUInt32(number, value)
        }
    }

    mutating func writeBoolIfSet(_ number: Int, _ value: Bool) {
        if value {
            writeBool(number, value)
        }
    }

    mutating func writeStringIfSet(_ number: Int, _ value: String) {
        if !value.isEmpty {
            writeString(number, value)
        }
    }

    mutating func writeBytesIfSet(_ number: Int, _ value: [UInt8]) {
        if !value.isEmpty {
            writeBytes(number, value)
        }
    }
}
