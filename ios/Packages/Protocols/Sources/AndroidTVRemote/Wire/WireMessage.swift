import Foundation

/// A protobuf message that reads itself from fields and writes itself back. The message types of
/// `shared/proto/androidtv/` conform to it.
protocol WireMessage: Sendable {
    init()

    /// Applies the fields of one serialized occurrence: scalars override, embedded messages merge
    /// (protobuf semantics), unknown fields are skipped.
    mutating func merge(from reader: inout ProtobufReader) throws

    /// Writes the fields in field-number order, skipping proto3 default values.
    func encode(to writer: inout ProtobufWriter)

    /// Throws `WireError.missingRequired` when a proto2 `required` field is absent.
    func validateRequiredFields() throws
}

extension WireMessage {
    func validateRequiredFields() throws {}

    /// Decodes a top-level message (the payload of one frame).
    init(serialized bytes: [UInt8]) throws {
        self.init()
        var reader = ProtobufReader(bytes)
        try merge(from: &reader)
        try validateRequiredFields()
    }

    /// The serialized message (the payload of one frame).
    var serialized: [UInt8] {
        var writer = ProtobufWriter()
        encode(to: &writer)
        return writer.bytes
    }
}

extension ProtobufField {
    /// Decodes this embedded-message field and merges it into `existing`, or into a new message:
    /// protobuf semantics for a singular message field that occurs more than once. `existing` is
    /// moved out first, so a repeated field inside grows in place instead of being copied: a TV
    /// that repeats the field n times costs O(n), not O(n²). After an error `existing` is nil; the
    /// whole message is rejected then anyway.
    func merge<Message: WireMessage>(into existing: inout Message?) throws {
        var message = existing ?? Message()
        existing = nil
        var reader = try self.message()
        try message.merge(from: &reader)
        try message.validateRequiredFields()
        existing = message
    }

    /// Decodes this embedded-message field as a new message: one element of a repeated field.
    func decoded<Message: WireMessage>() throws -> Message {
        var message = Message()
        var reader = try self.message()
        try message.merge(from: &reader)
        try message.validateRequiredFields()
        return message
    }
}
