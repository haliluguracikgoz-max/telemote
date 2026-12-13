import Foundation
import ProtocolSupport
import RemoteCore
import Transport

/// LG webOS TVs over SSAP (docs/protocols/lg.md): JSON messages on a WebSocket, on port 3001 with
/// the TV's self-signed certificate pinned on first use, or on port 3000 for firmware from before
/// 2018. The app registers this adapter in its `TVControllerFactory`.
public enum LGWebOSAdapter: TVAdapter {
    public static let tvProtocol: TVProtocol = .lgWebOS

    /// The TLS port every webOS TV opens; webOS 22 and later open only this one.
    public static let securePort = 3_001
    /// The plain port of firmware from before 2018 (webOS 1 to 3.5).
    public static let plainPort = 3_000

    public static func makeController(for device: TVDevice, dependencies: AdapterDependencies) -> any TVController {
        LGWebOSController(device: device, dependencies: dependencies)
    }
}

/// Timeouts and delays of the LG controller (docs/protocols/lg.md section 13). Tests shorten them.
public struct LGTiming: Hashable, Sendable {
    /// TCP, TLS and the WebSocket upgrade.
    public var connectTimeout: Duration = .seconds(3)
    /// `hello`, `getSystemInfo`, the first reply to `register` and the setup after it.
    public var handshakeTimeout: Duration = .seconds(10)
    /// The user's answer to the prompt on the TV (the TV itself gives up after 120 s).
    public var promptTimeout: Duration = .seconds(130)
    /// A `403 cancelled` this long after the prompt appeared is the TV's own timeout, not a refusal.
    public var promptExpiry: Duration = .seconds(115)
    public var commandTimeout: Duration = .seconds(5)
    /// Queries that can return long lists (channels).
    public var queryTimeout: Duration = .seconds(20)
    /// After `400 prevent registering` (the TV is booting): wait, then connect again.
    public var bootRetryDelay: Duration = .seconds(2)
    public var bootRetries = 5
    /// A request this often keeps the socket alive; this much silence closes it.
    public var keepAliveInterval: Duration = .seconds(10)
    public var keepAliveTimeout: Duration = .seconds(15)

    public init() {}

    public static let standard = LGTiming()
}
