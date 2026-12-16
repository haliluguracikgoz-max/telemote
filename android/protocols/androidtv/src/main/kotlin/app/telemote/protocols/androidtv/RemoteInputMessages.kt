package app.telemote.protocols.androidtv

import app.telemote.core.Bytes

// Text input (IME, §7.5) and voice (§8) messages of `remotemessage.proto`. IME values can be
// passwords and voice samples are speech: never log them (`toString` leaves them out).

/** `RemoteAppInfo`: the app with the focused field; [counter] is the IME counter. */
internal data class RemoteAppInfo(
    var counter: Int = 0,
    var int2: Int = 0,
    var int3: Int = 0,
    var int4: String = "",
    var int7: Int = 0,
    var int8: Int = 0,
    var label: String = "",
    var appPackage: String = "",
    var int13: Int = 0,
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> counter = field.int32()
                2 -> int2 = field.int32()
                3 -> int3 = field.int32()
                4 -> int4 = field.string()
                7 -> int7 = field.int32()
                8 -> int8 = field.int32()
                10 -> label = field.string()
                12 -> appPackage = field.string()
                13 -> int13 = field.int32()
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeInt32IfSet(1, counter)
        writer.writeInt32IfSet(2, int2)
        writer.writeInt32IfSet(3, int3)
        writer.writeStringIfSet(4, int4)
        writer.writeInt32IfSet(7, int7)
        writer.writeInt32IfSet(8, int8)
        writer.writeStringIfSet(10, label)
        writer.writeStringIfSet(12, appPackage)
        writer.writeInt32IfSet(13, int13)
    }
}

/** `RemoteTextFieldStatus`: the focused field; [counterField] is the field counter. */
internal data class RemoteTextFieldStatus(
    var counterField: Int = 0,
    var value: String = "",
    var start: Int = 0,
    var end: Int = 0,
    var int5: Int = 0,
    var label: String = "",
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> counterField = field.int32()
                2 -> value = field.string()
                3 -> start = field.int32()
                4 -> end = field.int32()
                5 -> int5 = field.int32()
                6 -> label = field.string()
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeInt32IfSet(1, counterField)
        writer.writeStringIfSet(2, value)
        writer.writeInt32IfSet(3, start)
        writer.writeInt32IfSet(4, end)
        writer.writeInt32IfSet(5, int5)
        writer.writeStringIfSet(6, label)
    }

    override fun toString(): String =
        "RemoteTextFieldStatus(counterField=$counterField, value=<${value.length} chars>, start=$start, end=$end)"
}

/** `RemoteImeKeyInject`: sent by the TV for the current app and when a text field gets focus. */
internal data class RemoteImeKeyInject(
    var appInfo: RemoteAppInfo? = null,
    var textFieldStatus: RemoteTextFieldStatus? = null,
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> appInfo = field.mergeInto(appInfo, ::RemoteAppInfo)
                2 -> textFieldStatus = field.mergeInto(textFieldStatus, ::RemoteTextFieldStatus)
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeMessageIfPresent(1, appInfo)
        writer.writeMessageIfPresent(2, textFieldStatus)
    }
}

/** `RemoteImeObject`: the text and cursor of one edit. */
internal data class RemoteImeObject(
    var start: Int = 0,
    var end: Int = 0,
    var value: String = "",
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> start = field.int32()
                2 -> end = field.int32()
                3 -> value = field.string()
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeInt32IfSet(1, start)
        writer.writeInt32IfSet(2, end)
        writer.writeStringIfSet(3, value)
    }

    override fun toString(): String = "RemoteImeObject(start=$start, end=$end, value=<${value.length} chars>)"
}

/** `RemoteEditInfo`. */
internal data class RemoteEditInfo(
    var insert: Int = 0,
    var textFieldStatus: RemoteImeObject? = null,
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> insert = field.int32()
                2 -> textFieldStatus = field.mergeInto(textFieldStatus, ::RemoteImeObject)
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeInt32IfSet(1, insert)
        writer.writeMessageIfPresent(2, textFieldStatus)
    }
}

/** `RemoteImeBatchEdit`: text from the client; from the TV, a decoy with other counters (§7.5). */
internal data class RemoteImeBatchEdit(
    var imeCounter: Int = 0,
    var fieldCounter: Int = 0,
    val editInfo: MutableList<RemoteEditInfo> = mutableListOf(),
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> imeCounter = field.int32()
                2 -> fieldCounter = field.int32()
                3 -> editInfo.add(field.decoded(::RemoteEditInfo))
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeInt32IfSet(1, imeCounter)
        writer.writeInt32IfSet(2, fieldCounter)
        for (edit in editInfo) writer.writeMessage(3, edit)
    }
}

/** `RemoteImeShowRequest`: the TV confirms an edit with the field's new state. */
internal data class RemoteImeShowRequest(var textFieldStatus: RemoteTextFieldStatus? = null) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            if (field.number == 2) textFieldStatus = field.mergeInto(textFieldStatus, ::RemoteTextFieldStatus)
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeMessageIfPresent(2, textFieldStatus)
    }
}

/** `RemoteVoiceBegin`. */
internal data class RemoteVoiceBegin(
    var sessionId: Int = 0,
    var packageName: String = "",
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> sessionId = field.int32()
                2 -> packageName = field.string()
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeInt32IfSet(1, sessionId)
        writer.writeStringIfSet(2, packageName)
    }
}

/** `RemoteVoicePayload`: 16-bit mono PCM at 8 kHz; empty from the TV at the end of speech. */
internal data class RemoteVoicePayload(
    var sessionId: Int = 0,
    var samples: Bytes = Bytes.EMPTY,
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> sessionId = field.int32()
                2 -> samples = field.bytes()
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeInt32IfSet(1, sessionId)
        writer.writeBytesIfSet(2, samples)
    }
}

/** `RemoteVoiceEnd`. */
internal data class RemoteVoiceEnd(var sessionId: Int = 0) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            if (field.number == 1) sessionId = field.int32()
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeInt32IfSet(1, sessionId)
    }
}
