import Foundation
import ProtocolSupport
import RemoteCore

/// How `ed.apps.launch` starts an app: web apps (`app_type` 2) with `DEEP_LINK`, native ones
/// (`app_type` 4) with `NATIVE_LAUNCH`.
enum SamsungLaunchType: String, Hashable, Sendable {
    case deepLink = "DEEP_LINK"
    case nativeLaunch = "NATIVE_LAUNCH"
}

/// The `Cmd` of a key message: a press-and-release, or the two ends of a hold.
enum SamsungKeyCommand: String, Hashable, Sendable {
    case click = "Click"
    case press = "Press"
    case release = "Release"
}

/// Encoders for app -> TV messages and the endpoint URLs (docs/protocols/samsung.md §3, §4.1,
/// §4.4). Pure functions, checked against `shared/protocol-fixtures/samsung`. Every message is
/// one text frame with sorted keys.
enum SamsungMessages {
    static let channelPath = "/api/v2/channels/samsung.remote.control"
    static let plainPort = 8_001
    static let securePort = 8_002

    // MARK: Messages

    static func key(_ code: String, _ command: SamsungKeyCommand) throws(TVError) -> String {
        try frame(
            "ms.remote.control",
            [
                "Cmd": .string(command.rawValue),
                "DataOfCmd": .string(code),
                "Option": "false",
                "TypeOfRemote": "SendRemoteKey",
            ]
        )
    }

    /// Sent once per keyboard session before the first text ("some TVs require this").
    static func textReceived() throws(TVError) -> String {
        try frame("ms.channel.emit", ["event": "custom.remote.textReceived", "to": "broadcast"])
    }

    /// Replaces the whole content of the TV's focused field with `text`.
    static func inputString(_ text: String) throws(TVError) -> String {
        try frame(
            "ms.remote.control",
            ["Cmd": .string(base64(text)), "DataOfCmd": "base64", "TypeOfRemote": "SendInputString"]
        )
    }

    static func inputEnd() throws(TVError) -> String {
        try frame("ms.remote.control", ["TypeOfRemote": "SendInputEnd"])
    }

    /// A relative pointer move in TV pixels (only while the TV reports `ms.remote.touchEnable`).
    static func pointerMove(dx: Int, dy: Int) throws(TVError) -> String {
        let position: JSONValue = ["Time": "0", "x": .number(Double(dx)), "y": .number(Double(dy))]
        return try frame(
            "ms.remote.control",
            ["Cmd": "Move", "Position": position, "TypeOfRemote": "ProcessMouseDevice"]
        )
    }

    static func pointerClick() throws(TVError) -> String {
        try frame("ms.remote.control", ["Cmd": "LeftClick", "TypeOfRemote": "ProcessMouseDevice"])
    }

    static func installedAppsRequest() throws(TVError) -> String {
        try frame("ms.channel.emit", ["event": "ed.installedApp.get", "to": "host"])
    }

    static func launch(appID: String, type: SamsungLaunchType, metaTag: String) throws(TVError) -> String {
        let data: JSONValue = [
            "action_type": .string(type.rawValue),
            "appId": .string(appID),
            "metaTag": .string(metaTag),
        ]
        return try frame("ms.channel.emit", ["data": data, "event": "ed.apps.launch", "to": "host"])
    }

    /// Standard base64 (padded) of the UTF-8 bytes of `text`.
    static func base64(_ text: String) -> String {
        Data(text.utf8).base64EncodedString()
    }

    private static func frame(_ method: String, _ params: JSONValue) throws(TVError) -> String {
        let message: JSONValue = ["method": .string(method), "params": params]
        return try message.jsonString()
    }

    // MARK: URLs

    /// `wss://<host>:8002/...?name=<base64>&token=<token>` or `ws://<host>:8001/...?name=<base64>`.
    /// The token goes only to port 8002. Query values are percent-encoded (RFC 3986 unreserved
    /// characters stay), so `=` in the base64 name becomes `%3D`.
    static func channelURL(host: String, secure: Bool, clientName: String, token: String?) -> URL? {
        guard
            let base = EndpointURL.make(
                scheme: secure ? "wss" : "ws",
                host: host,
                port: secure ? securePort : plainPort,
                path: channelPath
            ),
            var components = URLComponents(url: base, resolvingAgainstBaseURL: false)
        else { return nil }
        var query = "name=" + percentEncoded(base64(clientName))
        if secure, let token {
            query += "&token=" + percentEncoded(token)
        }
        components.percentEncodedQuery = query
        return components.url
    }

    /// `http://<host>:8001/api/v2/`.
    static func deviceInfoURL(host: String) -> URL? {
        EndpointURL.make(scheme: "http", host: host, port: plainPort, path: "/api/v2/")
    }

    static func percentEncoded(_ value: String) -> String {
        let digits = Array("0123456789ABCDEF")
        var result = ""
        for byte in value.utf8 {
            if isUnreserved(byte) {
                result.unicodeScalars.append(Unicode.Scalar(byte))
            } else {
                result += "%" + String([digits[Int(byte >> 4)], digits[Int(byte & 0x0F)]])
            }
        }
        return result
    }

    private static func isUnreserved(_ byte: UInt8) -> Bool {
        switch byte {
        case UInt8(ascii: "A")...UInt8(ascii: "Z"), UInt8(ascii: "a")...UInt8(ascii: "z"),
            UInt8(ascii: "0")...UInt8(ascii: "9"):
            true
        case UInt8(ascii: "-"), UInt8(ascii: "."), UInt8(ascii: "_"), UInt8(ascii: "~"):
            true
        default:
            false
        }
    }
}
