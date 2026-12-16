package app.telemote.protocols.androidtv

import app.telemote.core.Bytes

// Pairing messages on port 6467: `shared/proto/androidtv/polo.proto` (proto2). Nullable properties
// stand for proto2 field presence. The enums are closed: an unknown value is skipped like an unknown
// field, so a `required` enum with an unknown value counts as missing (fixture
// `outer_unknown_status_value`).

/** `OuterMessage.Status`. */
internal enum class PoloStatus(val raw: Int) {
    Ok(200),
    Error(400),
    BadConfiguration(401),
    BadSecret(402),
    ;

    companion object {
        fun of(raw: Int): PoloStatus? = entries.firstOrNull { it.raw == raw }
    }
}

/** `Options.Encoding.EncodingType`. */
internal enum class PoloEncodingType(val raw: Int) {
    Unknown(0),
    Alphanumeric(1),
    Numeric(2),
    Hexadecimal(3),
    QrCode(4),
    ;

    companion object {
        fun of(raw: Int): PoloEncodingType? = entries.firstOrNull { it.raw == raw }
    }
}

/** `Options.RoleType`. */
internal enum class PoloRoleType(val raw: Int) {
    Unknown(0),
    Input(1),
    Output(2),
    ;

    companion object {
        fun of(raw: Int): PoloRoleType? = entries.firstOrNull { it.raw == raw }
    }
}

/** `OuterMessage`: one pairing message with the protocol version and a status. */
internal data class PoloOuterMessage(
    var protocolVersion: UInt? = null,
    var status: PoloStatus? = null,
    var pairingRequest: PoloPairingRequest? = null,
    var pairingRequestAck: PoloPairingRequestAck? = null,
    var options: PoloOptions? = null,
    var configuration: PoloConfiguration? = null,
    var configurationAck: PoloConfigurationAck? = null,
    var secret: PoloSecret? = null,
    var secretAck: PoloSecretAck? = null,
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> protocolVersion = field.uint32()
                2 -> status = PoloStatus.of(field.int32()) ?: status
                10 -> pairingRequest = field.mergeInto(pairingRequest, ::PoloPairingRequest)
                11 -> pairingRequestAck = field.mergeInto(pairingRequestAck, ::PoloPairingRequestAck)
                20 -> options = field.mergeInto(options, ::PoloOptions)
                30 -> configuration = field.mergeInto(configuration, ::PoloConfiguration)
                31 -> configurationAck = field.mergeInto(configurationAck, ::PoloConfigurationAck)
                40 -> secret = field.mergeInto(secret, ::PoloSecret)
                41 -> secretAck = field.mergeInto(secretAck, ::PoloSecretAck)
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        protocolVersion?.let { writer.writeUInt32(1, it) }
        status?.let { writer.writeInt32(2, it.raw) }
        writer.writeMessageIfPresent(10, pairingRequest)
        writer.writeMessageIfPresent(11, pairingRequestAck)
        writer.writeMessageIfPresent(20, options)
        writer.writeMessageIfPresent(30, configuration)
        writer.writeMessageIfPresent(31, configurationAck)
        writer.writeMessageIfPresent(40, secret)
        writer.writeMessageIfPresent(41, secretAck)
    }

    override fun validateRequiredFields() {
        requireFields(protocolVersion != null && status != null)
    }

    companion object {
        /** Protocol version 2, as in every v2 client (§6.1). */
        val PROTOCOL_VERSION_2: UInt = 2u

        fun decode(bytes: ByteArray): PoloOuterMessage = decodeMessage(bytes, ::PoloOuterMessage)

        /** Six hexadecimal symbols entered on the phone: the only format v2 TVs use. */
        fun hexadecimalCode(): PoloEncoding = PoloEncoding(PoloEncodingType.Hexadecimal, 6u)

        // The messages Telemote sends: protocol version 2 and STATUS_OK (§6.1).

        fun pairingRequest(serviceName: String, clientName: String): PoloOuterMessage =
            clientMessage().apply { pairingRequest = PoloPairingRequest(serviceName, clientName) }

        fun options(): PoloOuterMessage = clientMessage().apply {
            options = PoloOptions(inputEncodings = mutableListOf(hexadecimalCode()), preferredRole = PoloRoleType.Input)
        }

        fun configuration(): PoloOuterMessage = clientMessage().apply {
            configuration = PoloConfiguration(hexadecimalCode(), PoloRoleType.Input)
        }

        fun secret(alpha: Bytes): PoloOuterMessage = clientMessage().apply { secret = PoloSecret(alpha) }

        private fun clientMessage(): PoloOuterMessage = PoloOuterMessage(PROTOCOL_VERSION_2, PoloStatus.Ok)
    }
}

/** `PairingRequest`: the first message; the TV shows [clientName]. */
internal data class PoloPairingRequest(
    var serviceName: String? = null,
    var clientName: String? = null,
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> serviceName = field.string()
                2 -> clientName = field.string()
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        serviceName?.let { writer.writeString(1, it) }
        clientName?.let { writer.writeString(2, it) }
    }

    override fun validateRequiredFields() {
        requireFields(serviceName != null)
    }
}

/** `PairingRequestAck`. */
internal data class PoloPairingRequestAck(var serverName: String? = null) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            if (field.number == 1) serverName = field.string()
        }
    }

    override fun encode(writer: ProtobufWriter) {
        serverName?.let { writer.writeString(1, it) }
    }
}

/** `Options.Encoding`: a code alphabet and its length. */
internal data class PoloEncoding(
    var type: PoloEncodingType? = null,
    var symbolLength: UInt? = null,
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> type = PoloEncodingType.of(field.int32()) ?: type
                2 -> symbolLength = field.uint32()
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        type?.let { writer.writeInt32(1, it.raw) }
        symbolLength?.let { writer.writeUInt32(2, it) }
    }

    override fun validateRequiredFields() {
        requireFields(type != null && symbolLength != null)
    }
}

/** `Options`: the code formats each side can show (output) or enter (input). */
internal data class PoloOptions(
    val inputEncodings: MutableList<PoloEncoding> = mutableListOf(),
    val outputEncodings: MutableList<PoloEncoding> = mutableListOf(),
    var preferredRole: PoloRoleType? = null,
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> inputEncodings.add(field.decoded(::PoloEncoding))
                2 -> outputEncodings.add(field.decoded(::PoloEncoding))
                3 -> preferredRole = PoloRoleType.of(field.int32()) ?: preferredRole
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        for (encoding in inputEncodings) writer.writeMessage(1, encoding)
        for (encoding in outputEncodings) writer.writeMessage(2, encoding)
        preferredRole?.let { writer.writeInt32(3, it.raw) }
    }
}

/** `Configuration`: the code format and role the client picked. */
internal data class PoloConfiguration(
    var encoding: PoloEncoding? = null,
    var clientRole: PoloRoleType? = null,
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> encoding = field.mergeInto(encoding, ::PoloEncoding)
                2 -> clientRole = PoloRoleType.of(field.int32()) ?: clientRole
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeMessageIfPresent(1, encoding)
        clientRole?.let { writer.writeInt32(2, it.raw) }
    }

    override fun validateRequiredFields() {
        requireFields(encoding != null && clientRole != null)
    }
}

/** `ConfigurationAck`: the TV now shows the code. Only its presence counts. */
internal class PoloConfigurationAck : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (reader.nextField() != null) {
            // Every field is unknown.
        }
    }

    override fun encode(writer: ProtobufWriter) {}

    override fun equals(other: Any?): Boolean = other is PoloConfigurationAck

    override fun hashCode(): Int = PoloConfigurationAck::class.hashCode()

    override fun toString(): String = "PoloConfigurationAck()"
}

/** `Secret`: the 32-byte alpha computed from the code (§6.3). [Bytes.toString] shows only the size. */
internal data class PoloSecret(var secret: Bytes? = null) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            if (field.number == 1) secret = field.bytes()
        }
    }

    override fun encode(writer: ProtobufWriter) {
        secret?.let { writer.writeBytes(1, it) }
    }

    override fun validateRequiredFields() {
        requireFields(secret != null)
    }
}

/**
 * `SecretAck`: pairing succeeded. The TV echoes alpha; like AOSP, Telemote does not require it to
 * match (`VERIFY_SECRET_ACK = false`).
 */
internal data class PoloSecretAck(var secret: Bytes? = null) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            if (field.number == 1) secret = field.bytes()
        }
    }

    override fun encode(writer: ProtobufWriter) {
        secret?.let { writer.writeBytes(1, it) }
    }

    override fun validateRequiredFields() {
        requireFields(secret != null)
    }
}
