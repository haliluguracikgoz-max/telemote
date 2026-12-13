import Foundation
import ProtocolSupport
import RemoteCore

/// One message on the pointer input socket (docs/protocols/lg.md section 9.2).
enum LGPointerMessage: Hashable, Sendable {
    case button(String)
    case move(dx: Int, dy: Int, drag: Bool)
    case click
    case scroll(dx: Int, dy: Int)

    /// `key:value` lines ended by an empty line.
    var text: String {
        switch self {
        case .button(let name):
            "type:button\nname:\(name)\n\n"
        case .move(let dx, let dy, let drag):
            "type:move\ndx:\(dx)\ndy:\(dy)\ndown:\(drag ? 1 : 0)\n\n"
        case .click:
            "type:click\n\n"
        case .scroll(let dx, let dy):
            "type:scroll\ndx:\(dx)\ndy:\(dy)\n\n"
        }
    }
}

/// Carries the fractions of pointer moves: the TV gets whole pixels, the rest waits for the next
/// move (docs/protocols/lg.md section 9.2).
struct LGPointerRemainder: Hashable, Sendable {
    private var pendingX = 0.0
    private var pendingY = 0.0

    /// Adds a move (non-finite values count as 0, others are capped at
    /// `Command.Limits.maximumPointerDelta`) and returns the whole pixels to send now.
    mutating func add(dx: Double, dy: Double) -> (dx: Int, dy: Int) {
        pendingX += Self.capped(dx)
        pendingY += Self.capped(dy)
        let wholeX = pendingX.rounded(.towardZero)
        let wholeY = pendingY.rounded(.towardZero)
        pendingX -= wholeX
        pendingY -= wholeY
        return (Int(wholeX), Int(wholeY))
    }

    /// A finite value within `Command.Limits.maximumPointerDelta`; 0 for NaN and infinities.
    static func capped(_ value: Double) -> Double {
        guard value.isFinite else { return 0 }
        let limit = Command.Limits.maximumPointerDelta
        return min(max(value, -limit), limit)
    }
}

/// The pointer input socket's address (docs/protocols/lg.md section 9.1).
enum LGPointerSocket {
    /// The URL to open for the `socketPath` the TV reported, or nil when it must not be followed:
    /// only `ws` or `wss`, only the TV's own address, only a `/resources/<token>/netinput.pointer.sock`
    /// path and nothing else in the URL. A `ws` path while the main socket uses TLS is opened as
    /// `wss` on the main socket's port.
    static func url(socketPath: String, tvHost: String, main: LGEndpoint) -> URL? {
        guard socketPath.utf8.count <= 512, let components = URLComponents(string: socketPath),
            let scheme = components.scheme?.lowercased(), scheme == "ws" || scheme == "wss",
            let host = components.host, LGHost.isSame(host, as: tvHost),
            components.user == nil, components.password == nil,
            components.query == nil, components.fragment == nil,
            isValidPath(components.path)
        else { return nil }
        if scheme == "ws", main.usesTLS {
            return EndpointURL.make(scheme: "wss", host: tvHost, port: main.port, path: components.path)
        }
        let port = components.port ?? main.port
        return EndpointURL.make(scheme: scheme, host: tvHost, port: port, path: components.path)
    }

    /// `/resources/<letters and digits>/netinput.pointer.sock`.
    static func isValidPath(_ path: String) -> Bool {
        let parts = path.split(separator: "/", omittingEmptySubsequences: false)
        guard parts.count == 4, parts[0].isEmpty, parts[1] == "resources", parts[3] == "netinput.pointer.sock"
        else { return false }
        let token = parts[2]
        guard (1...128).contains(token.count) else { return false }
        return token.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber) }
    }
}

/// How the controller sends a remote key (docs/protocols/lg.md sections 7 and 9.3).
enum LGKeyRoute: Hashable, Sendable {
    /// A button on the pointer socket.
    case button(String)
    /// An SSAP request without arguments.
    case request(String)
    /// `audio/setMute` with the opposite of the reported state.
    case toggleMute
    case powerOff
    case powerOn
}

/// Remote keys on LG TVs.
enum LGKeyMap {
    /// The route for `key`: volume through SSAP (the reply feeds the volume subscription), most
    /// keys as pointer-socket buttons, a few SSAP requests when there is no pointer socket. Nil when
    /// the TV offers no way to send the key. `releaseMajor` is the TV's `LGHelloInfo.releaseMajor`.
    static func route(
        for key: RemoteKey,
        pointer: Bool,
        services: Set<String>,
        releaseMajor: Int? = nil
    ) -> LGKeyRoute? {
        switch key {
        case .volumeUp:
            return .request(LGURI.volumeUp)
        case .volumeDown:
            return .request(LGURI.volumeDown)
        case .mute:
            return .toggleMute
        case .power, .powerOff:
            return .powerOff
        case .powerOn:
            return .powerOn
        default:
            break
        }
        if pointer, let name = buttonName(for: key), hasButton(for: key, releaseMajor: releaseMajor) {
            return .button(name)
        }
        guard let fallback = requestFallback(for: key), services.contains(fallback.service) else { return nil }
        return .request(fallback.uri)
    }

    /// The first `deviceOSReleaseVersion` major with `INPUT_HUB`, the TV's own input picker (Home
    /// Dashboard, later Home Hub): seen working on releases 10.3 and 11.2. No source shows it on an
    /// older release, and the pointer socket reports no error for an unknown button, so older TVs
    /// get no Input key until a report shows it there (docs/protocols/lg.md section 9.3).
    static let inputHubReleaseMajor = 10

    /// Whether the TV's firmware has the pointer button for `key`. An unknown release has no
    /// `INPUT_HUB`.
    static func hasButton(for key: RemoteKey, releaseMajor: Int?) -> Bool {
        key != .input || (releaseMajor ?? 0) >= inputHubReleaseMajor
    }

    /// Button names verified across aiowebostv, lgtv2, bscpylgtv and Connect SDK (section 9.3).
    /// `POWER` is left out: what it does on the pointer socket is unverified, `system/turnOff` is
    /// used instead.
    static func buttonName(for key: RemoteKey) -> String? {
        switch key {
        case .up: "UP"
        case .down: "DOWN"
        case .left: "LEFT"
        case .right: "RIGHT"
        case .select: "ENTER"
        case .back: "BACK"
        case .home: "HOME"
        case .menu, .settings: "MENU"
        case .exit: "EXIT"
        case .info: "INFO"
        case .guide: "GUIDE"
        case .channelUp: "CHANNELUP"
        case .channelDown: "CHANNELDOWN"
        case .play: "PLAY"
        case .pause: "PAUSE"
        case .stop: "STOP"
        case .rewind: "REWIND"
        case .fastForward: "FASTFORWARD"
        case .record: "RECORD"
        case .red: "RED"
        case .green: "GREEN"
        case .yellow: "YELLOW"
        case .blue: "BLUE"
        case .captions: "CC"
        case .input: "INPUT_HUB"
        case .digit0: "0"
        case .digit1: "1"
        case .digit2: "2"
        case .digit3: "3"
        case .digit4: "4"
        case .digit5: "5"
        case .digit6: "6"
        case .digit7: "7"
        case .digit8: "8"
        case .digit9: "9"
        default: nil
        }
    }

    /// SSAP requests for keys when the pointer socket is not available, with the service each
    /// needs in `getServiceList`.
    static func requestFallback(for key: RemoteKey) -> (uri: String, service: String)? {
        switch key {
        case .channelUp: (uri: LGURI.channelUp, service: "tv")
        case .channelDown: (uri: LGURI.channelDown, service: "tv")
        case .play: (uri: LGURI.mediaPlay, service: "media.controls")
        case .pause: (uri: LGURI.mediaPause, service: "media.controls")
        case .stop: (uri: LGURI.mediaStop, service: "media.controls")
        case .rewind: (uri: LGURI.mediaRewind, service: "media.controls")
        case .fastForward: (uri: LGURI.mediaFastForward, service: "media.controls")
        default: nil
        }
    }
}
