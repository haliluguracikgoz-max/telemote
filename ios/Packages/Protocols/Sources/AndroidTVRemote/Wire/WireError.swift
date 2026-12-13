import Foundation
import RemoteCore

/// Why bytes from the TV were rejected. The raw values match the `error_code` values in
/// `shared/protocol-fixtures/androidtv/fuzz/malformed.json`, so tests compare them directly.
enum WireError: String, Error, Hashable, Sendable {
    case truncated
    case varintTooLong = "varint_too_long"
    case invalidTag = "invalid_tag"
    case invalidFieldNumber = "invalid_field_number"
    case invalidWireType = "invalid_wire_type"
    case groupNotSupported = "group_not_supported"
    case wireTypeMismatch = "wire_type_mismatch"
    case invalidUTF8 = "invalid_utf8"
    case maxDepth = "max_depth"
    case missingRequired = "missing_required"
    case frameTooLarge = "frame_too_large"
    case lengthPrefixTooLong = "length_prefix_too_long"

    /// The error the app sees. The text is static: never a payload.
    var tvError: TVError { .protocolViolation(rawValue) }
}
