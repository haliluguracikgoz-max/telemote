import Foundation

/// The part of LG's SSAP handshake that identifies a webOS TV without pairing
/// (docs/protocols/lg.md §3): `hello` (the payload object is mandatory) and, before registration,
/// an optional `getSystemInfo` for the model name. Neither shows anything on the TV.
enum LGHandshake {
    static let hello = #"{"id":"hello","type":"hello","payload":{}}"#
    static let systemInfoID = "telemote-system-info"
    static let systemInfoRequest =
        #"{"id":"telemote-system-info","type":"request","uri":"ssap://system/getSystemInfo","payload":{}}"#

    struct Hello: Hashable, Sendable {
        /// Lower-cased `deviceUUID`: the TV's identity.
        var deviceUUID: String?
        var osVersion: String?
    }

    /// The TV's `hello` answer; nil for anything else.
    static func parseHello(_ text: String) -> Hello? {
        guard let message = JSONValue.decode(text), message["type"]?.stringValue == "hello",
            let payload = message["payload"], payload.isObject
        else { return nil }
        let isTV = payload["deviceType"]?.stringValue == "tv"
        let isWebOS = payload["deviceOS"]?.stringValue?.lowercased() == "webos"
        guard isTV || isWebOS else { return nil }
        return Hello(
            deviceUUID: HardwareID.uuidValue(payload["deviceUUID"]?.stringValue),
            osVersion: DisplayText.clean(payload["deviceOSVersion"]?.stringValue, maximumLength: 32)
        )
    }

    /// True for any answer to the `getSystemInfo` request (a response or an error).
    static func isSystemInfoReply(_ text: String) -> Bool {
        JSONValue.decode(text)?["id"]?.stringValue == systemInfoID
    }

    /// The model name of a successful `getSystemInfo` answer.
    static func modelName(fromSystemInfoReply text: String) -> String? {
        guard let message = JSONValue.decode(text), message["id"]?.stringValue == systemInfoID,
            message["type"]?.stringValue == "response"
        else { return nil }
        return DisplayText.clean(message["payload"]?["modelName"]?.stringValue, maximumLength: 40)
    }
}
