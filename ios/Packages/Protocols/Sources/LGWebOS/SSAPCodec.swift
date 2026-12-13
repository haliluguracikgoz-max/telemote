import Foundation
import ProtocolSupport
import RemoteCore

/// A failed SSAP request: the TV's `error` string split at its first space
/// (`"401 insufficient permissions"`), with the details a service puts in the payload
/// (docs/protocols/lg.md section 4).
struct SSAPError: Hashable, Sendable {
    /// Error strings are short; longer ones are cut to this many characters.
    static let maximumMessageLength = 256

    /// The leading status number (400, 401, 403, 404, 500), when there is one.
    var code: Int?
    /// The text after the number, such as `cancelled`.
    var message: String
    /// The frame's payload: a `500 Application error` carries `errorCode` and `errorText` here.
    var payload: [String: JSONValue]

    init(code: Int?, message: String, payload: [String: JSONValue] = [:]) {
        self.code = code
        self.message = String(message.prefix(Self.maximumMessageLength))
        self.payload = payload
    }

    /// Splits `"<code> <text>"`; a string without a leading status number is all message.
    init(errorString: String, payload: [String: JSONValue] = [:]) {
        let parts = errorString.split(separator: " ", maxSplits: 1, omittingEmptySubsequences: false)
        if let first = parts.first, let number = Int(first), (100...599).contains(number) {
            self.init(code: number, message: parts.count > 1 ? String(parts[1]) : "", payload: payload)
        } else {
            self.init(code: nil, message: errorString, payload: payload)
        }
    }

    /// The service's own error code (`-102`, `POWER_ERROR_0005`): a string from some services, a
    /// number from others.
    var serviceErrorCode: String? {
        switch payload["errorCode"] {
        case .string(let text)?:
            text
        case .number(let number)?:
            Int(exactly: number).map { String($0) }
        default:
            nil
        }
    }

    /// `401 insufficient permissions (not registered)`: the TV no longer knows our client key.
    var isNotRegistered: Bool {
        code == 401 && message.contains("not registered")
    }

    /// The error a failed command or query reports: a missing permission or service means the TV
    /// does not offer it to us. `not registered` ends the session (`failure(_:)`), but it is no
    /// refusal of the key, which the TV accepted when registering.
    var requestFailure: TVError {
        if isNotRegistered {
            return .unreachable
        }
        switch code {
        case 401?, 403?, 404?:
            return .unsupported
        default:
            return .protocolViolation("SSAP request failed")
        }
    }
}

/// One text frame from the TV on the main socket, after validation.
enum SSAPInbound: Hashable, Sendable {
    /// The reply to `hello` (the TV sends it without an id).
    case hello([String: JSONValue])
    /// The reply to a request, or an update of a subscription (it keeps the subscribe id).
    case response(id: String, payload: [String: JSONValue])
    /// The end of registration, with the client key.
    case registered(id: String?, payload: [String: JSONValue])
    case error(id: String?, SSAPError)
    /// A reply to `id` that cannot be used: the request fails with a protocol violation.
    case invalid(id: String, reason: String)
    /// A frame type this client does not know, or a response without an id: ignored.
    case ignored
}

/// What a request got back.
enum SSAPOutcome: Hashable, Sendable {
    case success([String: JSONValue])
    case failure(SSAPError)
}

extension SSAPInbound {
    /// Success for a reply without `returnValue: false`; failure for an error frame, a reply with
    /// `returnValue: false` (lgtv2 and Connect SDK treat it as a failure) and an unusable reply.
    var outcome: SSAPOutcome {
        switch self {
        case .hello(let payload):
            return .success(payload)
        case .response(_, let payload), .registered(_, let payload):
            guard payload["returnValue"]?.boolValue != false else {
                return .failure(SSAPError(code: nil, message: "returnValue false", payload: payload))
            }
            return .success(payload)
        case .error(_, let error):
            return .failure(error)
        case .invalid(_, let reason):
            return .failure(SSAPError(code: nil, message: reason))
        case .ignored:
            return .failure(SSAPError(code: nil, message: "Ignored frame"))
        }
    }
}

/// SSAP frames on the main socket (docs/protocols/lg.md section 4): pure functions, defensive
/// decoding.
enum SSAPCodec {
    /// Frames up to 8 MiB: a channel list can take megabytes (aiowebostv uses the same limit).
    static let limits = JSONLimits(maximumBytes: 8 * 1_024 * 1_024, maximumDepth: 32)
    /// Our ids are short; a longer one cannot be ours.
    static let maximumIDLength = 64

    /// Decodes a text frame from the TV. A frame that is not an SSAP message at all (not JSON, not
    /// an object, no string `type`, an id that is neither a string nor a whole number) throws
    /// `TVError.protocolViolation`; the controller ignores it.
    static func decode(_ text: String) throws(TVError) -> SSAPInbound {
        guard case .object(let members) = try JSONValue.parse(text, limits: limits) else {
            throw .protocolViolation("SSAP frame is not an object")
        }
        guard case .string(let type)? = members["type"] else {
            throw .protocolViolation("SSAP frame has no type")
        }
        let id = try identifier(members["id"])
        let payload: [String: JSONValue]
        switch members["payload"] {
        case nil, .null?:
            payload = [:]
        case .object(let object)?:
            payload = object
        default:
            return try invalid(id, reason: "SSAP payload is not an object")
        }
        switch type {
        case "hello":
            return .hello(payload)
        case "response":
            guard let id else { return .ignored }
            return .response(id: id, payload: payload)
        case "registered":
            return .registered(id: id, payload: payload)
        case "error":
            guard case .string(let error)? = members["error"] else {
                return try invalid(id, reason: "SSAP error is not a string")
            }
            return .error(id: id, SSAPError(errorString: error, payload: payload))
        default:
            return .ignored
        }
    }

    /// `hello`, always with `payload`: webOS 25 ignores a hello without it.
    static func hello(id: String) throws(TVError) -> String {
        try frame(type: "hello", id: id, payload: [:])
    }

    /// `register` with the unsigned manifest, and `client-key` only when there is one.
    static func register(id: String, clientKey: String?) throws(TVError) -> String {
        var payload: [String: JSONValue] = [
            "forcePairing": false,
            "pairingType": "PROMPT",
            "manifest": LGManifest.json,
        ]
        if let clientKey {
            payload["client-key"] = .string(clientKey)
        }
        return try frame(type: "register", id: id, payload: payload)
    }

    static func request(id: String, uri: String, payload: [String: JSONValue] = [:]) throws(TVError) -> String {
        try frame(type: "request", id: id, uri: uri, payload: payload)
    }

    static func subscribe(id: String, uri: String, payload: [String: JSONValue] = [:]) throws(TVError) -> String {
        try frame(type: "subscribe", id: id, uri: uri, payload: payload)
    }

    /// `unsubscribe` names the subscribe id; the `uri` is harmless.
    static func unsubscribe(id: String, uri: String) throws(TVError) -> String {
        try frame(type: "unsubscribe", id: id, uri: uri, payload: nil)
    }

    private static func frame(
        type: String,
        id: String,
        uri: String? = nil,
        payload: [String: JSONValue]?
    ) throws(TVError) -> String {
        var members: [String: JSONValue] = ["type": .string(type), "id": .string(id)]
        if let uri {
            members["uri"] = .string(uri)
        }
        if let payload {
            members["payload"] = .object(payload)
        }
        return try JSONValue.object(members).jsonString()
    }

    private static func identifier(_ value: JSONValue?) throws(TVError) -> String? {
        switch value {
        case nil, .null?:
            return nil
        case .string(let text)?:
            guard text.utf8.count <= maximumIDLength else {
                throw .protocolViolation("SSAP id is too long")
            }
            return text
        case .number(let number)?:
            guard let whole = Int(exactly: number) else {
                throw .protocolViolation("SSAP id is not a whole number")
            }
            return String(whole)
        default:
            throw .protocolViolation("SSAP id is not a string or a number")
        }
    }

    private static func invalid(_ id: String?, reason: String) throws(TVError) -> SSAPInbound {
        guard let id else {
            throw .protocolViolation(reason)
        }
        return .invalid(id: id, reason: reason)
    }
}
