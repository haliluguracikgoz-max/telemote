import Foundation
import RemoteCore
import Transport

// CEO contract: how the app creates brand adapters. Propose changes through the CEO session.

/// Everything a brand adapter needs from outside, injected by the app's `TVControllerFactory`
/// (Network.framework transports, Keychain credentials) or by tests (TransportTesting fakes,
/// `InMemoryCredentialStore`).
public struct AdapterDependencies: Sendable {
    public var webSockets: any WebSocketConnecting
    public var http: any HTTPClient
    public var streams: any StreamConnecting
    public var datagrams: any DatagramSending
    /// Client certificates for mutual TLS (Android TV Remote v2).
    public var clientIdentities: any ClientIdentityProviding
    public var credentials: any CredentialStore
    /// The name this remote shows on the TV while pairing, e.g. "Telemote (iPhone)". Not localized.
    public var clientName: String
    /// Timeouts, keep-alive and retry delays. Tests may inject a faster clock.
    public var clock: any Clock<Duration>

    public init(
        webSockets: any WebSocketConnecting,
        http: any HTTPClient,
        streams: any StreamConnecting,
        datagrams: any DatagramSending,
        clientIdentities: any ClientIdentityProviding,
        credentials: any CredentialStore,
        clientName: String,
        clock: any Clock<Duration> = ContinuousClock()
    ) {
        self.webSockets = webSockets
        self.http = http
        self.streams = streams
        self.datagrams = datagrams
        self.clientIdentities = clientIdentities
        self.credentials = credentials
        self.clientName = clientName
        self.clock = clock
    }
}

/// One brand protocol. Each brand target exposes exactly one `public enum <Brand>Adapter: TVAdapter`,
/// which the app registers in its factory, keyed by `tvProtocol`.
public protocol TVAdapter: Sendable {
    /// The protocol this adapter speaks; `TVDevice.tvProtocol` selects it.
    static var tvProtocol: TVProtocol { get }

    /// A new, disconnected controller for `device`. Connecting, pairing and reconnecting happen
    /// through the returned controller.
    static func makeController(for device: TVDevice, dependencies: AdapterDependencies) -> any TVController
}
