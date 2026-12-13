import RemoteCore

/// How long the pairing screen waits. The adapters own the protocol timeouts
/// (`docs/protocols/<brand>.md`); these values drive the countdown on screen and are a safety net
/// for an adapter that never answers.
public struct PairingTiming: Hashable, Sendable {
    /// How long the TV keeps its accept prompt on screen: the countdown the user sees.
    public var acceptWindow: Duration
    /// Extra wait after the countdown ends (adapters wait a little longer than the TV) before the
    /// screen reports that the request expired.
    public var acceptGrace: Duration
    /// Longest wait for a step that shows no prompt and asks for no code (opening the connection,
    /// or finishing it after the TV accepted).
    public var connectTimeout: Duration
    /// Longest wait for the TV to check a submitted code.
    public var codeCheckTimeout: Duration

    public init(
        acceptWindow: Duration,
        acceptGrace: Duration = .seconds(15),
        connectTimeout: Duration = .seconds(45),
        codeCheckTimeout: Duration = .seconds(20)
    ) {
        self.acceptWindow = acceptWindow
        self.acceptGrace = acceptGrace
        self.connectTimeout = connectTimeout
        self.codeCheckTimeout = codeCheckTimeout
    }

    /// Defaults per protocol. Samsung keeps "Allow" on screen for about 30 s and its adapter waits
    /// 35 s (samsung.md §4.2); LG cancels its prompt after 120 s and its adapter waits 130 s
    /// (lg.md §5.3). The connect timeout covers LG's slowest handshake (scheme fallback included).
    public static func standard(for tvProtocol: TVProtocol) -> PairingTiming {
        switch tvProtocol {
        case .samsungTizen: PairingTiming(acceptWindow: .seconds(30))
        case .lgWebOS: PairingTiming(acceptWindow: .seconds(120))
        default: PairingTiming(acceptWindow: .seconds(60))
        }
    }
}
