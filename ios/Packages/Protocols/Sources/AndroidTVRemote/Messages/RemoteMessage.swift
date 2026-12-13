import Foundation

// Control messages on port 6466: `shared/proto/androidtv/remotemessage.proto` (proto3). Scalars
// have implicit presence (default values are not written); enums are open, so key codes and
// directions stay `Int32` and unknown numbers survive (fixture `remote_unknown_enum_key_code`).

/// `RemoteMessage`: every control message. A TV message normally sets one field.
struct RemoteMessage: WireMessage, Hashable {
    var configure: RemoteConfigure?
    var setActive: RemoteSetActive?
    var error: RemoteErrorReport?
    var pingRequest: RemotePingRequest?
    var pingResponse: RemotePingResponse?
    var keyInject: RemoteKeyInject?
    var imeKeyInject: RemoteImeKeyInject?
    var imeBatchEdit: RemoteImeBatchEdit?
    var imeShowRequest: RemoteImeShowRequest?
    var voiceBegin: RemoteVoiceBegin?
    var voicePayload: RemoteVoicePayload?
    var voiceEnd: RemoteVoiceEnd?
    var start: RemoteStart?
    var setVolumeLevel: RemoteSetVolumeLevel?
    var adjustVolumeLevel: RemoteEmptyMessage?
    var setPreferredAudioDevice: RemoteEmptyMessage?
    var resetPreferredAudioDevice: RemoteEmptyMessage?
    var appLinkLaunchRequest: RemoteAppLinkLaunchRequest?

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: try field.merge(into: &configure)
            case 2: try field.merge(into: &setActive)
            case 3: try field.merge(into: &error)
            case 8: try field.merge(into: &pingRequest)
            case 9: try field.merge(into: &pingResponse)
            case 10: try field.merge(into: &keyInject)
            case 20: try field.merge(into: &imeKeyInject)
            case 21: try field.merge(into: &imeBatchEdit)
            case 22: try field.merge(into: &imeShowRequest)
            case 30: try field.merge(into: &voiceBegin)
            case 31: try field.merge(into: &voicePayload)
            case 32: try field.merge(into: &voiceEnd)
            case 40: try field.merge(into: &start)
            case 50: try field.merge(into: &setVolumeLevel)
            case 51: try field.merge(into: &adjustVolumeLevel)
            case 60: try field.merge(into: &setPreferredAudioDevice)
            case 61: try field.merge(into: &resetPreferredAudioDevice)
            case 90: try field.merge(into: &appLinkLaunchRequest)
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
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
}

/// `RemoteError`: the TV reports a message it could not handle (§7.8).
struct RemoteErrorReport: WireMessage, Hashable {
    var value = false
    var message: RemoteMessageBox?

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: value = try field.bool()
            case 2:
                // Release the box first, so the merge below owns the message and grows it in place.
                var inner = message?.value
                message = nil
                try field.merge(into: &inner)
                message = inner.map { RemoteMessageBox($0) }
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeBoolIfSet(1, value)
        if let message { writer.writeMessage(2, message.value) }
    }
}

/// `RemoteError.message` refers back to `RemoteMessage`: the class gives the recursive type the
/// indirection a struct cannot have. It is immutable, so it keeps value semantics. The decoder's
/// depth limit bounds the nesting (fixture `remote_error_nesting_bomb`).
final class RemoteMessageBox: Hashable, Sendable {
    let value: RemoteMessage

    init(_ value: RemoteMessage) {
        self.value = value
    }

    static func == (lhs: RemoteMessageBox, rhs: RemoteMessageBox) -> Bool {
        lhs.value == rhs.value
    }

    func hash(into hasher: inout Hasher) {
        hasher.combine(value)
    }
}

/// The empty messages (`RemoteAdjustVolumeLevel`, `RemoteSetPreferredAudioDevice`,
/// `RemoteResetPreferredAudioDevice`): only their presence counts.
struct RemoteEmptyMessage: WireMessage, Hashable {
    mutating func merge(from reader: inout ProtobufReader) throws {
        while try reader.nextField() != nil {}
    }

    func encode(to writer: inout ProtobufWriter) {}
}
