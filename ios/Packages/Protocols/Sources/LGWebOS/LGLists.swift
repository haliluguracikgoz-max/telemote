import Foundation
import ProtocolSupport
import RemoteCore

/// Apps from `listLaunchPoints` (docs/protocols/lg.md section 7.2).
enum LGLaunchPoints {
    /// A TV shows a few dozen apps; longer lists are cut.
    static let maximumCount = 512

    /// A later update of the subscription: one launch point with `change`.
    enum Change: Hashable, Sendable {
        case upsert(TVApp)
        case remove(id: String)
    }

    /// The full list from the first reply; nil when the payload has none (an update).
    static func apps(from payload: [String: JSONValue], tvHost: String) -> [TVApp]? {
        guard let points = payload["launchPoints"]?.arrayValue else { return nil }
        var apps: [TVApp] = []
        var seen: Set<String> = []
        for point in points.prefix(maximumCount) {
            guard let app = Self.app(from: point, tvHost: tvHost), seen.insert(app.id).inserted else { continue }
            apps.append(app)
        }
        return apps
    }

    /// An update: `"change":"removed"` deletes the app, any other change adds or replaces it
    /// (aiowebostv's rule).
    static func change(from payload: [String: JSONValue], tvHost: String) -> Change? {
        guard let change = payload["change"] else { return nil }
        if change.stringValue == "removed" {
            return LGText.identifier(payload["id"]?.stringValue).map { Change.remove(id: $0) }
        }
        return app(from: .object(payload), tvHost: tvHost).map { Change.upsert($0) }
    }

    /// The name is the title, else the id: either way a cleaned display name. An app with neither
    /// is left out.
    static func app(from point: JSONValue, tvHost: String) -> TVApp? {
        guard let id = LGText.identifier(point["id"]?.stringValue),
            let name = LGText.displayName(point["title"]?.stringValue) ?? LGText.displayName(id)
        else { return nil }
        let largeIcon = LGIcons.url(point["largeIcon"]?.stringValue, tvHost: tvHost)
        let icon = largeIcon ?? LGIcons.url(point["icon"]?.stringValue, tvHost: tvHost)
        return TVApp(id: id, name: name, iconURL: icon)
    }
}

/// One external input: what `inputs()` lists, and the app the TV runs while the input is on screen.
struct LGInput: Hashable, Sendable {
    var input: TVInput
    /// `com.webos.app.hdmi1` and the like; nil when the TV sent none or an unusable one.
    var appID: String?
}

/// Inputs from `getExternalInputList` (docs/protocols/lg.md section 7.3). The label is the name the
/// user gave the input on the TV; without one the id is shown, cleaned the same way.
enum LGInputs {
    static let maximumCount = 64

    static func devices(from payload: [String: JSONValue]) -> [LGInput]? {
        guard let devices = payload["devices"]?.arrayValue else { return nil }
        var inputs: [LGInput] = []
        var seen: Set<String> = []
        for device in devices.prefix(maximumCount) {
            guard let id = LGText.identifier(device["id"]?.stringValue),
                let name = LGText.displayName(device["label"]?.stringValue) ?? LGText.displayName(id),
                seen.insert(id).inserted
            else { continue }
            let appID = LGText.identifier(device["appId"]?.stringValue)
            inputs.append(LGInput(input: TVInput(id: id, name: name), appID: appID))
        }
        return inputs
    }

    static func inputs(from payload: [String: JSONValue]) -> [TVInput]? {
        devices(from: payload)?.map(\.input)
    }

    /// The input on screen: the one whose app is in front. Nil for any other app, an app id no
    /// input has, or no app id at all (section 7.3).
    static func current(in inputs: [LGInput]?, foregroundAppID: String?) -> String? {
        guard let foregroundAppID else { return nil }
        return inputs?.first { $0.appID == foregroundAppID }?.input.id
    }
}

/// Channels from `getChannelList` (docs/protocols/lg.md section 7.3). Hidden and skipped channels
/// are left out.
enum LGChannels {
    static let maximumCount = 10_000

    static func channels(from payload: [String: JSONValue]) -> [TVChannel]? {
        guard let list = payload["channelList"]?.arrayValue else { return nil }
        var channels: [TVChannel] = []
        var seen: Set<String> = []
        for item in list.prefix(maximumCount) {
            guard let id = LGText.identifier(item["channelId"]?.stringValue),
                item["isInvisible"]?.boolValue != true, item["isSkipped"]?.boolValue != true,
                seen.insert(id).inserted
            else { continue }
            let number = LGText.displayName(item["channelNumber"]?.stringValue)
            let name = LGText.displayName(item["channelName"]?.stringValue)
            channels.append(TVChannel(id: id, number: number, name: name))
        }
        return channels
    }
}
