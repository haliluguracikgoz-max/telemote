import Foundation
import RemoteCore
import Transport

/// The pure part of pairing (docs/protocols/samsung.md §4.2): after the WebSocket upgrade the TV
/// sends events until a terminal one (`ms.channel.connect`, `ms.channel.unauthorized` or
/// `ms.channel.timeOut`). Other events are skipped, at most `maximumSkippedMessages` of them.
struct SamsungHandshake {
    enum Outcome: Hashable, Sendable {
        case connected(token: String?)
        case denied
        case timedOut
        /// Too many non-terminal messages: an unexpected response.
        case gaveUp
    }

    static let maximumSkippedMessages = 32

    private(set) var skippedMessages = 0
    /// The last touch state the TV announced before the result (The Frame sends touch events first).
    private(set) var touchEnabled: Bool?

    /// The outcome once `message` is terminal; nil to keep waiting.
    mutating func receive(_ message: WebSocketMessage) -> Outcome? {
        guard case .text(let text) = message else { return skip() }
        switch (try? SamsungEvent.decode(text)) ?? .ignored {
        case .connected(let token):
            return .connected(token: token)
        case .unauthorized:
            return .denied
        case .pairingTimedOut:
            return .timedOut
        case .touchEnabled:
            touchEnabled = true
        case .touchDisabled:
            touchEnabled = false
        default:
            break
        }
        return skip()
    }

    private mutating func skip() -> Outcome? {
        skippedMessages += 1
        return skippedMessages > Self.maximumSkippedMessages ? .gaveUp : nil
    }
}

/// What the handshake waits for, in arrival order.
enum SamsungHandshakeSignal: Sendable {
    /// No result yet after `SamsungTiming.promptShown`: the TV shows its Allow prompt.
    case promptDue
    /// No result within `SamsungTiming.pairing`.
    case expired
    case finished(SamsungHandshake.Outcome)
    /// The socket closed (nil) or failed before a result.
    case closed(TVError?)
}

/// What to do with the stored token after `ms.channel.connect` (fixtures README, "Token action").
enum SamsungTokenAction: Hashable, Sendable {
    /// First token for this TV.
    case store(String)
    /// The stored token stays (the TV sent the same one, or none).
    case keep
    /// The TV handed out a new token.
    case replace(String)
    /// Nothing stored and nothing received (port 8001).
    case none

    init(received: String?, stored: String?) {
        switch (received, stored) {
        case (nil, nil):
            self = .none
        case (nil, .some):
            self = .keep
        case (.some(let token), nil):
            self = .store(token)
        case (.some(let token), .some(let current)):
            self = token == current ? .keep : .replace(token)
        }
    }

    /// The token to store afterwards.
    func apply(to stored: String?) -> String? {
        switch self {
        case .store(let token), .replace(let token):
            token
        case .keep, .none:
            stored
        }
    }
}

/// Which remote channel to open (docs §4.1).
enum SamsungChannel: Hashable, Sendable {
    /// `wss://<ip>:8002` with a token, TLS pinned on first use.
    case secure
    /// `ws://<ip>:8001`, name only.
    case plain

    /// The channels to try, in order: 8002 first when the TV supports token pairing, then 8001 when
    /// 8002 fails at the transport level; 8001 only otherwise. Empty for unsupported sets.
    static func candidates(for info: SamsungDeviceInfo) -> [SamsungChannel] {
        guard info.isSupported else { return [] }
        return info.supportsTokenAuth ? [.secure, .plain] : [.plain]
    }

    /// Whether a failure on 8002 lets the adapter try 8001: only transport failures. A changed
    /// certificate, a host that may not use trust on first use, or any answer from the TV never do.
    static func allowsPlainFallback(after error: TVError) -> Bool {
        switch error {
        case .unreachable, .connectionRefused, .timedOut, .protocolViolation("TLS handshake failed"):
            true
        default:
            false
        }
    }
}

/// Timeouts and pacing (docs §4.3, §6, §8).
enum SamsungTiming {
    static let deviceInfo: Duration = .seconds(2)
    static let deviceInfoAttempts = 2
    /// TCP connect, TLS and the WebSocket upgrade.
    static let connect: Duration = .seconds(5)
    /// No result this long after the upgrade means the TV shows its Allow prompt.
    static let promptShown: Duration = .milliseconds(1_500)
    /// The prompt stays up about 30 s.
    static let pairing: Duration = .seconds(35)
    static let appList: Duration = .seconds(4)
    /// Newer TVs send no launch acknowledgement: after this the launch counts as sent.
    static let launchAcknowledgement: Duration = .seconds(3)
    /// The TV pings the client but never answers client pings: a socket without any frame for this
    /// long is dead (`WebSocketRequest.idleTimeout`; references use 8-10 s watchdogs, docs §4.3).
    static let channelIdle: Duration = .seconds(12)
    /// How often a connected TV that reports `PowerState` is asked whether it went to standby.
    static let standbyPoll: Duration = .seconds(10)
    /// Between the messages of one command (digits, then Enter).
    static let sequenceGap: Duration = .milliseconds(300)
    /// A hold without a release ends after this long, so a lost touch-up cannot keep a key down.
    static let maximumHold: Duration = .seconds(30)
    /// The Frame switches off on a long power press: Press every 100 ms for 4 s, then Release.
    static let framePowerInterval: Duration = .milliseconds(100)
    static let framePowerPresses = 40
}
