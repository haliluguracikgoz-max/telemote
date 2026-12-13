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

    /// The token of a result, or the error it means (docs §4.2, §8). `paired`: we connected to this
    /// TV before (stored credentials), so it knows us. `promptShown`: the attempt already waited
    /// long enough to say the TV shows its prompt.
    static func token(from outcome: Outcome, paired: Bool, promptShown: Bool) throws(TVError) -> String? {
        switch outcome {
        case .connected(let token):
            return token
        case .denied:
            // A TV that knew us refuses us: a revoked pairing. Otherwise the user chose Deny.
            throw paired ? TVError.unauthorized : TVError.pairingRejected
        case .timedOut:
            // An instant time-out comes without a prompt: another subnet, or a TV going to sleep.
            // For a TV we paired with that is no lost pairing (#21).
            throw paired && !promptShown ? TVError.timedOut : TVError.pairingTimedOut
        case .gaveUp:
            throw .protocolViolation("No pairing result")
        }
    }

    /// The socket closed after the upgrade without a result. Home Assistant reads that as access
    /// denied (docs §8), which fits a first pairing. A TV we paired with refuses with
    /// `ms.channel.unauthorized`, so for it this is a failed attempt to retry (#21).
    static func closedBeforeResult(paired: Bool) -> TVError {
        paired ? TVError.protocolViolation("Closed before the pairing result") : TVError.pairingRejected
    }

    /// No result within `SamsungTiming.pairing`. A TV that shows its prompt ends it itself with
    /// `ms.channel.timeOut` after about 30 s (`token(from:)`), so a TV we paired with that said
    /// nothing at all is silent, not waiting for the user: in standby with the socket still
    /// accepted, for example. That is asleep and worth another attempt, never a stop (#21).
    static func expired(paired: Bool) -> TVError {
        paired ? TVError.timedOut : TVError.pairingTimedOut
    }
}

/// What the handshake waits for, in arrival order.
enum SamsungHandshakeSignal: Sendable {
    /// No result yet after `SamsungTiming.promptShown` (`pairedPromptShown` for a TV we paired
    /// with): the TV shows its Allow prompt.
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

    /// The one channel for this TV: 8002 when it supports token pairing, else 8001 (2016 sets); nil
    /// for unsupported sets. A token TV never uses 8001, not even when 8002 fails during a first
    /// pairing: 8001 takes no token, so a TV paired there would ask again at its next connection or
    /// refuse 8001 altogether (§4.1), and a paired TV must never ask again (#21).
    static func channel(for info: SamsungDeviceInfo) -> SamsungChannel? {
        guard info.isSupported else { return nil }
        return info.supportsTokenAuth ? .secure : .plain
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
    /// The same for a TV we paired with. It should answer without a prompt, so a slow answer is no
    /// reason to say "Choose Allow on your TV" early; the attempt waits for the result (#21).
    static let pairedPromptShown: Duration = .seconds(5)
    /// The prompt stays up about 30 s: no result after this long ends the attempt.
    static let pairing: Duration = .seconds(35)
    static let appList: Duration = .seconds(4)
    /// Newer TVs send no launch acknowledgement: after this the launch counts as sent.
    static let launchAcknowledgement: Duration = .seconds(3)
    // No silence limit on the channel (`WebSocketRequest.idleTimeout` stays nil): with a 12 s limit
    // the owner's 2023 set dropped every 30-40 s and each drop looked like a lost pairing (#21).
    // TCP keep-alive (about 25 s), failed sends and the standby poll find a dead channel (§4.3).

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
