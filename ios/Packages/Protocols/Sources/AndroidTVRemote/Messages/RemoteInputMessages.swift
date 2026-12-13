import Foundation

// Text input (IME, §7.5) and voice (§8) messages of `remotemessage.proto`. IME values can be
// passwords and voice samples are speech: never log them.

/// `RemoteAppInfo`: the app with the focused field; `counter` is the IME counter.
struct RemoteAppInfo: WireMessage, Hashable {
    var counter: Int32 = 0
    var int2: Int32 = 0
    var int3: Int32 = 0
    var int4 = ""
    var int7: Int32 = 0
    var int8: Int32 = 0
    var label = ""
    var appPackage = ""
    var int13: Int32 = 0

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: counter = try field.int32()
            case 2: int2 = try field.int32()
            case 3: int3 = try field.int32()
            case 4: int4 = try field.string()
            case 7: int7 = try field.int32()
            case 8: int8 = try field.int32()
            case 10: label = try field.string()
            case 12: appPackage = try field.string()
            case 13: int13 = try field.int32()
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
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

/// `RemoteTextFieldStatus`: the focused field; `counterField` is the field counter.
struct RemoteTextFieldStatus: WireMessage, Hashable {
    var counterField: Int32 = 0
    var value = ""
    var start: Int32 = 0
    var end: Int32 = 0
    var int5: Int32 = 0
    var label = ""

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: counterField = try field.int32()
            case 2: value = try field.string()
            case 3: start = try field.int32()
            case 4: end = try field.int32()
            case 5: int5 = try field.int32()
            case 6: label = try field.string()
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeInt32IfSet(1, counterField)
        writer.writeStringIfSet(2, value)
        writer.writeInt32IfSet(3, start)
        writer.writeInt32IfSet(4, end)
        writer.writeInt32IfSet(5, int5)
        writer.writeStringIfSet(6, label)
    }
}

/// `RemoteImeKeyInject`: sent by the TV for the current app and when a text field gets focus.
struct RemoteImeKeyInject: WireMessage, Hashable {
    var appInfo: RemoteAppInfo?
    var textFieldStatus: RemoteTextFieldStatus?

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: appInfo = try field.merged(into: appInfo)
            case 2: textFieldStatus = try field.merged(into: textFieldStatus)
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        if let appInfo { writer.writeMessage(1, appInfo) }
        if let textFieldStatus { writer.writeMessage(2, textFieldStatus) }
    }
}

/// `RemoteImeObject`: the text and cursor of one edit.
struct RemoteImeObject: WireMessage, Hashable {
    var start: Int32 = 0
    var end: Int32 = 0
    var value = ""

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: start = try field.int32()
            case 2: end = try field.int32()
            case 3: value = try field.string()
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeInt32IfSet(1, start)
        writer.writeInt32IfSet(2, end)
        writer.writeStringIfSet(3, value)
    }
}

/// `RemoteEditInfo`.
struct RemoteEditInfo: WireMessage, Hashable {
    var insert: Int32 = 0
    var textFieldStatus: RemoteImeObject?

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: insert = try field.int32()
            case 2: textFieldStatus = try field.merged(into: textFieldStatus)
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeInt32IfSet(1, insert)
        if let textFieldStatus { writer.writeMessage(2, textFieldStatus) }
    }
}

/// `RemoteImeBatchEdit`: text from the client; from the TV, a decoy with other counters (§7.5).
struct RemoteImeBatchEdit: WireMessage, Hashable {
    var imeCounter: Int32 = 0
    var fieldCounter: Int32 = 0
    var editInfo: [RemoteEditInfo] = []

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: imeCounter = try field.int32()
            case 2: fieldCounter = try field.int32()
            case 3: try editInfo.append(field.merged(into: nil))
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeInt32IfSet(1, imeCounter)
        writer.writeInt32IfSet(2, fieldCounter)
        for edit in editInfo {
            writer.writeMessage(3, edit)
        }
    }
}

/// `RemoteImeShowRequest`: the TV confirms an edit with the field's new state.
struct RemoteImeShowRequest: WireMessage, Hashable {
    var textFieldStatus: RemoteTextFieldStatus?

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            if field.number == 2 {
                textFieldStatus = try field.merged(into: textFieldStatus)
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        if let textFieldStatus { writer.writeMessage(2, textFieldStatus) }
    }
}

/// `RemoteVoiceBegin`.
struct RemoteVoiceBegin: WireMessage, Hashable {
    var sessionID: Int32 = 0
    var packageName = ""

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: sessionID = try field.int32()
            case 2: packageName = try field.string()
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeInt32IfSet(1, sessionID)
        writer.writeStringIfSet(2, packageName)
    }
}

/// `RemoteVoicePayload`: 16-bit mono PCM at 8 kHz; empty from the TV at the end of speech.
struct RemoteVoicePayload: WireMessage, Hashable {
    var sessionID: Int32 = 0
    var samples: [UInt8] = []

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: sessionID = try field.int32()
            case 2: samples = try field.bytes()
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeInt32IfSet(1, sessionID)
        writer.writeBytesIfSet(2, samples)
    }
}

/// `RemoteVoiceEnd`.
struct RemoteVoiceEnd: WireMessage, Hashable {
    var sessionID: Int32 = 0

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            if field.number == 1 {
                sessionID = try field.int32()
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeInt32IfSet(1, sessionID)
    }
}
