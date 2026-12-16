package app.telemote.protocols.androidtv

import app.telemote.core.TVError

/**
 * Why bytes from the TV were rejected. [code] matches the `error_code` values in
 * `shared/protocol-fixtures/androidtv/fuzz/malformed.json`, so tests compare them directly.
 */
internal enum class WireError(val code: String) {
    Truncated("truncated"),
    VarintTooLong("varint_too_long"),
    InvalidTag("invalid_tag"),
    InvalidFieldNumber("invalid_field_number"),
    InvalidWireType("invalid_wire_type"),
    GroupNotSupported("group_not_supported"),
    WireTypeMismatch("wire_type_mismatch"),
    InvalidUtf8("invalid_utf8"),
    MaxDepth("max_depth"),
    MissingRequired("missing_required"),
    FrameTooLarge("frame_too_large"),
    LengthPrefixTooLong("length_prefix_too_long"),
    ;

    /** The error the app sees. The text is static: never a payload. */
    val tvError: TVError get() = TVError.ProtocolViolation(code)
}

/** Thrown by the decoders: the only exception they throw. No stack trace (an expected outcome). */
internal class WireException(val error: WireError) : Exception(error.code) {
    override fun fillInStackTrace(): Throwable = this
}
