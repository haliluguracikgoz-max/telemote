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
    /// Decodes this embedded-message field and merges it into `existing`, or into a new message.
    func merged<Message: WireMessage>(into existing: Message?) throws -> Message {
        var message = existing ?? Message()
        var reader = try self.message()
        try message.merge(from: &reader)
        try message.validateRequiredFields()
        return message
    }
}
