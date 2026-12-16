package app.telemote.protocols.androidtv

// Control messages on port 6466: `shared/proto/androidtv/remotemessage.proto` (proto3). Scalars have
// implicit presence (default values are not written); enums are open, so key codes and directions
// stay `Int` and unknown numbers survive (fixture `remote_unknown_enum_key_code`).

/** `RemoteMessage`: every control message. A TV message normally sets one field. */
internal data class RemoteMessage(
    var configure: RemoteConfigure? = null,
    var setActive: RemoteSetActive? = null,
    var error: RemoteErrorReport? = null,
    var pingRequest: RemotePingRequest? = null,
    var pingResponse: RemotePingResponse? = null,
    var keyInject: RemoteKeyInject? = null,
    var imeKeyInject: RemoteImeKeyInject? = null,
    var imeBatchEdit: RemoteImeBatchEdit? = null,
    var imeShowRequest: RemoteImeShowRequest? = null,
    var voiceBegin: RemoteVoiceBegin? = null,
    var voicePayload: RemoteVoicePayload? = null,
    var voiceEnd: RemoteVoiceEnd? = null,
    var start: RemoteStart? = null,
    var setVolumeLevel: RemoteSetVolumeLevel? = null,
    var adjustVolumeLevel: RemoteEmptyMessage? = null,
    var setPreferredAudioDevice: RemoteEmptyMessage? = null,
    var resetPreferredAudioDevice: RemoteEmptyMessage? = null,
    var appLinkLaunchRequest: RemoteAppLinkLaunchRequest? = null,
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> configure = field.mergeInto(configure, ::RemoteConfigure)
                2 -> setActive = field.mergeInto(setActive, ::RemoteSetActive)
                3 -> error = field.mergeInto(error, ::RemoteErrorReport)
                8 -> pingRequest = field.mergeInto(pingRequest, ::RemotePingRequest)
                9 -> pingResponse = field.mergeInto(pingResponse, ::RemotePingResponse)
                10 -> keyInject = field.mergeInto(keyInject, ::RemoteKeyInject)
                20 -> imeKeyInject = field.mergeInto(imeKeyInject, ::RemoteImeKeyInject)
                21 -> imeBatchEdit = field.mergeInto(imeBatchEdit, ::RemoteImeBatchEdit)
                22 -> imeShowRequest = field.mergeInto(imeShowRequest, ::RemoteImeShowRequest)
                30 -> voiceBegin = field.mergeInto(voiceBegin, ::RemoteVoiceBegin)
                31 -> voicePayload = field.mergeInto(voicePayload, ::RemoteVoicePayload)
                32 -> voiceEnd = field.mergeInto(voiceEnd, ::RemoteVoiceEnd)
                40 -> start = field.mergeInto(start, ::RemoteStart)
                50 -> setVolumeLevel = field.mergeInto(setVolumeLevel, ::RemoteSetVolumeLevel)
                51 -> adjustVolumeLevel = field.mergeInto(adjustVolumeLevel, ::RemoteEmptyMessage)
                60 -> setPreferredAudioDevice = field.mergeInto(setPreferredAudioDevice, ::RemoteEmptyMessage)
                61 -> resetPreferredAudioDevice = field.mergeInto(resetPreferredAudioDevice, ::RemoteEmptyMessage)
                90 -> appLinkLaunchRequest = field.mergeInto(appLinkLaunchRequest, ::RemoteAppLinkLaunchRequest)
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeMessageIfPresent(1, configure)
        writer.writeMessageIfPresent(2, setActive)
        writer.writeMessageIfPresent(3, error)
        writer.writeMessageIfPresent(8, pingRequest)
        writer.writeMessageIfPresent(9, pingResponse)
        writer.writeMessageIfPresent(10, keyInject)
        writer.writeMessageIfPresent(20, imeKeyInject)
        writer.writeMessageIfPresent(21, imeBatchEdit)
        writer.writeMessageIfPresent(22, imeShowRequest)
        writer.writeMessageIfPresent(30, voiceBegin)
        writer.writeMessageIfPresent(31, voicePayload)
        writer.writeMessageIfPresent(32, voiceEnd)
        writer.writeMessageIfPresent(40, start)
        writer.writeMessageIfPresent(50, setVolumeLevel)
        writer.writeMessageIfPresent(51, adjustVolumeLevel)
        writer.writeMessageIfPresent(60, setPreferredAudioDevice)
        writer.writeMessageIfPresent(61, resetPreferredAudioDevice)
        writer.writeMessageIfPresent(90, appLinkLaunchRequest)
    }

    companion object {
        fun decode(bytes: ByteArray): RemoteMessage = decodeMessage(bytes, ::RemoteMessage)
    }
}

/**
 * `RemoteError`: the TV reports a message it could not handle (§7.8). [message] refers back to
 * [RemoteMessage]; the decoder's depth limit bounds the nesting (fixture `remote_error_nesting_bomb`).
 */
internal data class RemoteErrorReport(
    var value: Boolean = false,
    var message: RemoteMessage? = null,
) : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (true) {
            val field = reader.nextField() ?: return
            when (field.number) {
                1 -> value = field.bool()
                2 -> message = field.mergeInto(message, ::RemoteMessage)
            }
        }
    }

    override fun encode(writer: ProtobufWriter) {
        writer.writeBoolIfSet(1, value)
        writer.writeMessageIfPresent(2, message)
    }
}

/**
 * The empty messages (`RemoteAdjustVolumeLevel`, `RemoteSetPreferredAudioDevice`,
 * `RemoteResetPreferredAudioDevice`): only their presence counts.
 */
internal class RemoteEmptyMessage : WireMessage {
    override fun merge(reader: ProtobufReader) {
        while (reader.nextField() != null) {
            // Every field is unknown.
        }
    }

    override fun encode(writer: ProtobufWriter) {}

    override fun equals(other: Any?): Boolean = other is RemoteEmptyMessage

    override fun hashCode(): Int = RemoteEmptyMessage::class.hashCode()

    override fun toString(): String = "RemoteEmptyMessage()"
}
