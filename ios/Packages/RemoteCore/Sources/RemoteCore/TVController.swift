import Foundation

/// Errors every adapter reports. Associated text is a short static description for diagnostics:
/// never a token, code, address or name.
public enum TVError: Error, Hashable, Sendable {
    /// The TV did not answer (off, asleep or on another network). As the state of a session
    /// (`.failed(.unreachable)`) it says more: the TV is on, because it announces itself on the
    /// network, but it cannot be reached.
    case unreachable
    /// The TV is on the network but refuses the connection: it is starting up. The adapter of a TV that
    /// does this in standby throws `.unreachable` instead.
    case connectionRefused
    case timedOut
    /// The TV needs pairing and no pairing UI is available (for example in a widget).
    case pairingRequired
    /// The user declined the prompt on the TV.
    case pairingRejected
    case pairingTimedOut
    case invalidPairingCode
    /// The TV revoked our token or key: pair again.
    case unauthorized
    /// The TV does not support this command or query.
    case unsupported
    /// Roku "Control by mobile apps" is set to Limited (Roku OS 14.1+).
    case limitedMode
    /// The TV presented a different certificate than the one pinned on first use.
    case certificateChanged
    /// TOFU was requested for a host that is not a private, link-local or unique-local address.
    case untrustedHost
    /// The TV sent something we could not understand.
    case protocolViolation(String)
    /// The backend disabled this protocol remotely (a firmware update broke it).
    case disabledRemotely
    case cancelled
}

/// The connection lifecycle shown in the connection chip.
public enum ConnectionState: Hashable, Sendable {
    case disconnected
    case connecting
    /// Waiting for the user (prompt on the TV or a code to enter).
    case pairing(PairingPrompt)
    case connected
    case reconnecting(attempt: Int)
    /// Known TV that does not answer and does not announce itself either; the UI offers "Wake TV"
    /// when `.powerOn` is supported. A TV that is on but cannot be reached is
    /// `.failed(.unreachable)`.
    case asleep
    case failed(TVError)
}

/// Volume as reported by the TV, when it reports it.
public struct VolumeState: Hashable, Sendable {
    /// 0...100, when known.
    public var level: Int?
    public var isMuted: Bool?

    public init(level: Int? = nil, isMuted: Bool? = nil) {
        self.level = level
        self.isMuted = isMuted
    }
}

/// A snapshot of a controller, published on every change.
public struct ControllerState: Hashable, Sendable {
    public var connection: ConnectionState
    /// What the connected TV supports (model and firmware dependent). Empty until connected.
    public var capabilities: Set<Capability>
    /// Keys the connected TV accepts.
    public var supportedKeys: Set<RemoteKey>
    /// Keys with native press-and-hold (`KeyAction.down` / `.up`). Others accept `.tap` only.
    public var holdableKeys: Set<RemoteKey>
    public var volume: VolumeState?
    public var foregroundAppID: String?
    /// The `TVInput.id` (as `inputs()` lists it) of the source the TV shows now; nil when unknown or
    /// when an app is in front. Set only by adapters with `.inputList`.
    public var currentInputID: String?
    /// The TV has a text field focused (show the keyboard).
    public var isTextInputFocused: Bool

    public init(
        connection: ConnectionState = .disconnected,
        capabilities: Set<Capability> = [],
        supportedKeys: Set<RemoteKey> = [],
        holdableKeys: Set<RemoteKey> = [],
        volume: VolumeState? = nil,
        foregroundAppID: String? = nil,
        currentInputID: String? = nil,
        isTextInputFocused: Bool = false
    ) {
        self.connection = connection
        self.capabilities = capabilities
        self.supportedKeys = supportedKeys
        self.holdableKeys = holdableKeys
        self.volume = volume
        self.foregroundAppID = foregroundAppID
        self.currentInputID = currentInputID
        self.isTextInputFocused = isTextInputFocused
    }
}

/// What the TV asks the user to do while pairing.
public enum PairingPrompt: Hashable, Sendable {
    /// Accept the prompt shown on the TV (Samsung "Allow", LG).
    case acceptOnTV
    /// Type the code the TV shows (Android TV, Vizio, Fire TV).
    case enterCode(CodeFormat)
}

/// The shape of a pairing code.
public struct CodeFormat: Hashable, Sendable {
    public enum Alphabet: Hashable, Sendable {
        case digits
        case hexadecimal
    }

    public var length: Int
    public var alphabet: Alphabet

    public init(length: Int, alphabet: Alphabet) {
        self.length = length
        self.alphabet = alphabet
    }

    /// Android TV Remote v2: six hexadecimal characters.
    public static let sixHex = CodeFormat(length: 6, alphabet: .hexadecimal)
    /// A four-digit PIN (Vizio, Fire TV).
    public static let fourDigits = CodeFormat(length: 4, alphabet: .digits)

    /// The code in canonical form (ASCII digits, upper-case hex, no spaces or dashes), or nil when
    /// it does not fit. Digits from any script count (Arabic keyboards type ٤٥٦٧), and the mapping
    /// is locale-independent, so Turkish dotted and dotless i rules never apply.
    public func normalized(_ input: String) -> String? {
        let symbols = Array("0123456789ABCDEF")
        var result = ""
        for character in input where !character.isWhitespace && character != "-" {
            let decimal = character.wholeNumberValue.flatMap { (0...9).contains($0) ? $0 : nil }
            let value: Int?
            switch alphabet {
            case .digits:
                value = decimal
            case .hexadecimal:
                value = character.hexDigitValue ?? decimal
            }
            guard let value else { return nil }
            result.append(symbols[value])
        }
        return result.count == length ? result : nil
    }
}

/// UI hooks an adapter calls while pairing, implemented by the pairing screen.
public protocol PairingInteraction: Sendable {
    /// The TV now shows a prompt; show the matching brand-specific instructions.
    func show(_ prompt: PairingPrompt) async
    /// Asks for the code the TV shows. `attempt` starts at 1 and grows after a wrong code.
    /// Throws `TVError.cancelled` when the user cancels.
    func requestCode(_ format: CodeFormat, attempt: Int) async throws -> String
    /// Pairing ended, successfully or not.
    func finish() async
}

/// A connection to one TV through its brand protocol. Implementations are actors; adapters load
/// and save their secrets through a `CredentialStore` injected by the factory.
public protocol TVController: Actor {
    /// The TV this controller drives.
    nonisolated var device: TVDevice { get }

    /// The latest snapshot.
    var state: ControllerState { get }

    /// Snapshots, starting with the current one. Each call returns an independent stream that
    /// finishes when the controller is released.
    func stateUpdates() -> AsyncStream<ControllerState>

    /// Connects, pairing first through `pairing` when the TV requires it. Throws
    /// `TVError.pairingRequired` when pairing is needed and `pairing` is nil.
    func connect(pairing: (any PairingInteraction)?) async throws

    /// Closes every socket. Safe to call at any time.
    func disconnect() async

    /// Sends one command. Throws `TVError.unsupported` for a command the TV does not support.
    func perform(_ command: Command) async throws

    /// Installed apps (needs `.appList`).
    func apps() async throws -> [TVApp]

    /// Inputs (needs `.inputList`).
    func inputs() async throws -> [TVInput]

    /// Channels (needs `.channelList`).
    func channels() async throws -> [TVChannel]

    /// `device` updated with what the TV reported about itself while connecting (MAC address for
    /// Wake TV, model, hardware id, firmware), or nil when it reported nothing beyond `device`.
    /// The session manager reads it after each successful connect and saves it, keeping what the
    /// user chose (such as a name they gave the TV).
    func refreshedDevice() -> TVDevice?
}

extension TVController {
    public func apps() async throws -> [TVApp] { throw TVError.unsupported }

    public func inputs() async throws -> [TVInput] { throw TVError.unsupported }

    public func channels() async throws -> [TVChannel] { throw TVError.unsupported }

    public func refreshedDevice() -> TVDevice? { nil }
}

/// Creates the adapter for a device. The app registers one factory that knows every protocol.
public protocol TVControllerFactory: Sendable {
    func makeController(for device: TVDevice) async throws -> any TVController
}

/// Protocols the backend disabled remotely, checked before connecting.
public protocol KillSwitchProvider: Sendable {
    func isDisabled(_ tvProtocol: TVProtocol) async -> Bool
}
