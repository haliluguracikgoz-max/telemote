import Foundation

// Pairing messages on port 6467: `shared/proto/androidtv/polo.proto` (proto2). Optional properties
// stand for proto2 field presence. The enums are closed: an unknown value is skipped like an unknown
// field, so a `required` enum with an unknown value counts as missing (fixture
// `outer_unknown_status_value`).

/// `OuterMessage.Status`.
enum PoloStatus: Int32, Sendable {
    case ok = 200
    case error = 400
    case badConfiguration = 401
    case badSecret = 402
}

/// `Options.Encoding.EncodingType`.
enum PoloEncodingType: Int32, Sendable {
    case unknown = 0
    case alphanumeric = 1
    case numeric = 2
    case hexadecimal = 3
    case qrCode = 4
}

/// `Options.RoleType`.
enum PoloRoleType: Int32, Sendable {
    case unknown = 0
    case input = 1
    case output = 2
}

/// `OuterMessage`: one pairing message with the protocol version and a status.
struct PoloOuterMessage: WireMessage, Hashable {
    var protocolVersion: UInt32?
    var status: PoloStatus?
    var pairingRequest: PoloPairingRequest?
    var pairingRequestAck: PoloPairingRequestAck?
    var options: PoloOptions?
    var configuration: PoloConfiguration?
    var configurationAck: PoloConfigurationAck?
    var secret: PoloSecret?
    var secretAck: PoloSecretAck?

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: protocolVersion = try field.uint32()
            case 2: status = try PoloStatus(rawValue: field.int32()) ?? status
            case 10: pairingRequest = try field.merged(into: pairingRequest)
            case 11: pairingRequestAck = try field.merged(into: pairingRequestAck)
            case 20: options = try field.merged(into: options)
            case 30: configuration = try field.merged(into: configuration)
            case 31: configurationAck = try field.merged(into: configurationAck)
            case 40: secret = try field.merged(into: secret)
            case 41: secretAck = try field.merged(into: secretAck)
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        if let protocolVersion { writer.writeUInt32(1, protocolVersion) }
        if let status { writer.writeInt32(2, status.rawValue) }
        if let pairingRequest { writer.writeMessage(10, pairingRequest) }
        if let pairingRequestAck { writer.writeMessage(11, pairingRequestAck) }
        if let options { writer.writeMessage(20, options) }
        if let configuration { writer.writeMessage(30, configuration) }
        if let configurationAck { writer.writeMessage(31, configurationAck) }
        if let secret { writer.writeMessage(40, secret) }
        if let secretAck { writer.writeMessage(41, secretAck) }
    }

    func validateRequiredFields() throws {
        guard protocolVersion != nil, status != nil else { throw WireError.missingRequired }
    }
}

/// `PairingRequest`: the first message; the TV shows `clientName`.
struct PoloPairingRequest: WireMessage, Hashable {
    var serviceName: String?
    var clientName: String?

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: serviceName = try field.string()
            case 2: clientName = try field.string()
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        if let serviceName { writer.writeString(1, serviceName) }
        if let clientName { writer.writeString(2, clientName) }
    }

    func validateRequiredFields() throws {
        guard serviceName != nil else { throw WireError.missingRequired }
    }
}

/// `PairingRequestAck`.
struct PoloPairingRequestAck: WireMessage, Hashable {
    var serverName: String?

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            if field.number == 1 {
                serverName = try field.string()
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        if let serverName { writer.writeString(1, serverName) }
    }
}

/// `Options.Encoding`: a code alphabet and its length.
struct PoloEncoding: WireMessage, Hashable {
    var type: PoloEncodingType?
    var symbolLength: UInt32?

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: type = try PoloEncodingType(rawValue: field.int32()) ?? type
            case 2: symbolLength = try field.uint32()
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        if let type { writer.writeInt32(1, type.rawValue) }
        if let symbolLength { writer.writeUInt32(2, symbolLength) }
    }

    func validateRequiredFields() throws {
        guard type != nil, symbolLength != nil else { throw WireError.missingRequired }
    }
}

/// `Options`: the code formats each side can show (output) or enter (input).
struct PoloOptions: WireMessage, Hashable {
    var inputEncodings: [PoloEncoding] = []
    var outputEncodings: [PoloEncoding] = []
    var preferredRole: PoloRoleType?

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: try inputEncodings.append(field.merged(into: nil))
            case 2: try outputEncodings.append(field.merged(into: nil))
            case 3: preferredRole = try PoloRoleType(rawValue: field.int32()) ?? preferredRole
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        for encoding in inputEncodings {
            writer.writeMessage(1, encoding)
        }
        for encoding in outputEncodings {
            writer.writeMessage(2, encoding)
        }
        if let preferredRole { writer.writeInt32(3, preferredRole.rawValue) }
    }
}

/// `Configuration`: the code format and role the client picked.
struct PoloConfiguration: WireMessage, Hashable {
    var encoding: PoloEncoding?
    var clientRole: PoloRoleType?

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            switch field.number {
            case 1: encoding = try field.merged(into: encoding)
            case 2: clientRole = try PoloRoleType(rawValue: field.int32()) ?? clientRole
            default: break
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        if let encoding { writer.writeMessage(1, encoding) }
        if let clientRole { writer.writeInt32(2, clientRole.rawValue) }
    }

    func validateRequiredFields() throws {
        guard encoding != nil, clientRole != nil else { throw WireError.missingRequired }
    }
}

/// `ConfigurationAck`: the TV now shows the code.
struct PoloConfigurationAck: WireMessage, Hashable {
    mutating func merge(from reader: inout ProtobufReader) throws {
        while try reader.nextField() != nil {}
    }

    func encode(to writer: inout ProtobufWriter) {}
}

/// `Secret`: the 32-byte alpha computed from the code (§6.3).
struct PoloSecret: WireMessage, Hashable {
    var secret: [UInt8]?

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            if field.number == 1 {
                secret = try field.bytes()
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        if let secret { writer.writeBytes(1, secret) }
    }

    func validateRequiredFields() throws {
        guard secret != nil else { throw WireError.missingRequired }
    }
}

/// `SecretAck`: pairing succeeded. The TV echoes alpha; like AOSP, Telemote does not require it to
/// match (`VERIFY_SECRET_ACK = false`).
struct PoloSecretAck: WireMessage, Hashable {
    var secret: [UInt8]?

    mutating func merge(from reader: inout ProtobufReader) throws {
        while let field = try reader.nextField() {
            if field.number == 1 {
                secret = try field.bytes()
            }
        }
    }

    func encode(to writer: inout ProtobufWriter) {
        if let secret { writer.writeBytes(1, secret) }
    }

    func validateRequiredFields() throws {
        guard secret != nil else { throw WireError.missingRequired }
    }
}

// The messages Telemote sends: protocol version 2 and STATUS_OK, as in every v2 client (§6.1).
extension PoloOuterMessage {
    static let protocolVersion2: UInt32 = 2

    /// Six hexadecimal symbols entered on the phone: the only format v2 TVs use.
    static let hexadecimalCode = PoloEncoding(type: .hexadecimal, symbolLength: 6)

    static func pairingRequest(serviceName: String, clientName: String) -> PoloOuterMessage {
        var message = clientMessage()
        message.pairingRequest = PoloPairingRequest(serviceName: serviceName, clientName: clientName)
        return message
    }

    static func options() -> PoloOuterMessage {
        var message = clientMessage()
        message.options = PoloOptions(inputEncodings: [hexadecimalCode], preferredRole: .input)
        return message
    }

    static func configuration() -> PoloOuterMessage {
        var message = clientMessage()
        message.configuration = PoloConfiguration(encoding: hexadecimalCode, clientRole: .input)
        return message
    }

    static func secret(_ alpha: [UInt8]) -> PoloOuterMessage {
        var message = clientMessage()
        message.secret = PoloSecret(secret: alpha)
        return message
    }

    private static func clientMessage() -> PoloOuterMessage {
        PoloOuterMessage(protocolVersion: protocolVersion2, status: .ok)
    }
}
