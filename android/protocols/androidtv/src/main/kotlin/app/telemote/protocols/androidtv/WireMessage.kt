package app.telemote.protocols.androidtv

/**
 * A protobuf message that reads itself from fields and writes itself back. The message types of
 * `shared/proto/androidtv/` implement it. Messages are mutable only while they are decoded: a field
 * that occurs again merges into the same instance, so a TV that repeats a field n times costs O(n),
 * not O(n²).
 */
internal interface WireMessage {
    /**
     * Applies the fields of one serialized occurrence: scalars override, embedded messages merge
     * (protobuf semantics), unknown fields are skipped.
     */
    fun merge(reader: ProtobufReader)

    /** Writes the fields in field-number order, skipping proto3 default values. */
    fun encode(writer: ProtobufWriter)

    /** Throws [WireError.MissingRequired] when a proto2 `required` field is absent. */
    fun validateRequiredFields() {}
}

/** The serialized message (the payload of one frame). */
internal fun WireMessage.serialized(): ByteArray {
    val writer = ProtobufWriter()
    encode(writer)
    return writer.toByteArray()
}

/** Decodes a top-level message (the payload of one frame). Throws only [WireException]. */
internal inline fun <M : WireMessage> decodeMessage(bytes: ByteArray, make: () -> M): M {
    val message = make()
    message.merge(ProtobufReader(bytes))
    message.validateRequiredFields()
    return message
}

/**
 * Decodes this embedded-message field and merges it into [existing], or into a new message:
 * protobuf semantics for a singular message field that occurs more than once.
 */
internal inline fun <M : WireMessage> ProtobufField.mergeInto(existing: M?, make: () -> M): M {
    val message = existing ?: make()
    message.merge(message())
    message.validateRequiredFields()
    return message
}

/** Decodes this embedded-message field as a new message: one element of a repeated field. */
internal inline fun <M : WireMessage> ProtobufField.decoded(make: () -> M): M {
    val message = make()
    message.merge(message())
    message.validateRequiredFields()
    return message
}

/** Throws [WireError.MissingRequired] unless [present]. */
internal fun requireFields(present: Boolean) {
    if (!present) throw WireException(WireError.MissingRequired)
}
