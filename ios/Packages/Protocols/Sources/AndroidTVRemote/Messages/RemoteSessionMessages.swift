import Foundation

// Session, key, power, volume and app-link messages of `remotemessage.proto` (§7.1-§7.7).

/// `RemoteConfigure`: feature bits (`code1`) and, from the TV, its device information.
struct RemoteConfigure: WireMessage, Hashable {
    var code1: Int32 = 0
    var deviceInfo: RemoteDeviceInfo?

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: code1 = try field.int32()
            case 2: deviceInfo = try field.merged(into: deviceInfo)
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeInt32IfSet(1, code1)
        if let deviceInfo { writer.writeMessage(2, deviceInfo) }
    }
}

/// `RemoteDeviceInfo`.
struct RemoteDeviceInfo: WireMessage, Hashable {
    var model = ""
    var vendor = ""
    var unknown1: Int32 = 0
    var unknown2 = ""
    var packageName = ""
    var appVersion = ""

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: model = try field.string()
            case 2: vendor = try field.string()
            case 3: unknown1 = try field.int32()
            case 4: unknown2 = try field.string()
            case 5: packageName = try field.string()
            case 6: appVersion = try field.string()
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeStringIfSet(1, model)
        writer.writeStringIfSet(2, vendor)
        writer.writeInt32IfSet(3, unknown1)
        writer.writeStringIfSet(4, unknown2)
        writer.writeStringIfSet(5, packageName)
        writer.writeStringIfSet(6, appVersion)
    }
}

/// `RemoteSetActive`: the negotiated feature bits, from the client.
struct RemoteSetActive: WireMessage, Hashable {
    var active: Int32 = 0

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            if field.number == 1 {
                active = try field.int32()
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeInt32IfSet(1, active)
    }
}

/// `RemotePingRequest`: sent by the TV about every 5 s (§7.3).
struct RemotePingRequest: WireMessage, Hashable {
    var val1: Int32 = 0
    var val2: Int32 = 0

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: val1 = try field.int32()
            case 2: val2 = try field.int32()
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeInt32IfSet(1, val1)
        writer.writeInt32IfSet(2, val2)
    }
}

/// `RemotePingResponse`: echoes the ping's `val1`.
struct RemotePingResponse: WireMessage, Hashable {
    var val1: Int32 = 0

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            if field.number == 1 {
                val1 = try field.int32()
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeInt32IfSet(1, val1)
    }
}

/// `RemoteDirection`.
enum RemoteDirection: Int32, Sendable {
    case unknown = 0
    case startLong = 1
    case endLong = 2
    case short = 3
}

/// `RemoteKeyInject`: one key event (§7.4).
struct RemoteKeyInject: WireMessage, Hashable {
    /// A `RemoteKeyCode` (Android `KEYCODE_*`) number.
    var keyCode: Int32 = 0
    /// A `RemoteDirection` number.
    var direction: Int32 = 0

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: keyCode = try field.int32()
            case 2: direction = try field.int32()
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeInt32IfSet(1, keyCode)
        writer.writeInt32IfSet(2, direction)
    }
}

/// `RemoteStart`: the power state; the first one marks the session as ready (§7.1, §7.7).
struct RemoteStart: WireMessage, Hashable {
    var started = false

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            if field.number == 1 {
                started = try field.bool()
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeBoolIfSet(1, started)
    }
}

/// `RemoteSetVolumeLevel`: the TV's volume report (§7.7). `volumeMax` 0 means no level.
struct RemoteSetVolumeLevel: WireMessage, Hashable {
    var unknown1: UInt32 = 0
    var unknown2: UInt32 = 0
    var playerModel = ""
    var unknown4: UInt32 = 0
    var unknown5: UInt32 = 0
    var volumeMax: UInt32 = 0
    var volumeLevel: UInt32 = 0
    var volumeMuted = false

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: unknown1 = try field.uint32()
            case 2: unknown2 = try field.uint32()
            case 3: playerModel = try field.string()
            case 4: unknown4 = try field.uint32()
            case 5: unknown5 = try field.uint32()
            case 6: volumeMax = try field.uint32()
            case 7: volumeLevel = try field.uint32()
            case 8: volumeMuted = try field.bool()
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeUInt32IfSet(1, unknown1)
        writer.writeUInt32IfSet(2, unknown2)
        writer.writeStringIfSet(3, playerModel)
        writer.writeUInt32IfSet(4, unknown4)
        writer.writeUInt32IfSet(5, unknown5)
        writer.writeUInt32IfSet(6, volumeMax)
        writer.writeUInt32IfSet(7, volumeLevel)
        writer.writeBoolIfSet(8, volumeMuted)
    }
}

/// `RemoteAppLinkLaunchRequest`: opens a deep link (§7.6).
struct RemoteAppLinkLaunchRequest: WireMessage, Hashable {
    var appLink = ""

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            if field.number == 1 {
                appLink = try field.string()
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        writer.writeStringIfSet(1, appLink)
    }
}
