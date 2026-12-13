import Foundation

/// Secrets for one paired TV. Stored only in the Keychain (shared access group, so widgets and
/// intents can send commands); never logged. `description` and mirrors are redacted.
public struct DeviceCredentials: Hashable, Codable, Sendable {
    /// Access token (Samsung, Vizio).
    public var token: String?
    /// Client key (LG).
    public var clientKey: String?
    /// SHA-256 of the TV's TLS certificate, pinned on first use (private addresses only).
    public var pinnedCertificateSHA256: Data?
    /// Small protocol-specific values (for example a pairing id).
    public var extras: [String: String]

    public init(
        token: String? = nil,
        clientKey: String? = nil,
        pinnedCertificateSHA256: Data? = nil,
        extras: [String: String] = [:]
    ) {
        self.token = token
        self.clientKey = clientKey
        self.pinnedCertificateSHA256 = pinnedCertificateSHA256
        self.extras = extras
    }
}

extension DeviceCredentials: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public var description: String {
        "DeviceCredentials(token: \(token == nil ? "nil" : "<redacted>"), "
            + "clientKey: \(clientKey == nil ? "nil" : "<redacted>"), "
            + "pinned: \(pinnedCertificateSHA256 != nil), extras: \(extras.count))"
    }

    public var debugDescription: String { description }

    public var customMirror: Mirror {
        Mirror(self, children: ["redacted": description], displayStyle: .struct)
    }
}

/// Where adapters keep per-TV secrets.
public protocol CredentialStore: Sendable {
    func credentials(for device: DeviceID) async throws -> DeviceCredentials?

    /// Saves the credentials; nil deletes them.
    func setCredentials(_ credentials: DeviceCredentials?, for device: DeviceID) async throws
}

/// Credentials kept in memory: tests, previews and the Demo TV.
public actor InMemoryCredentialStore: CredentialStore {
    private var storage: [DeviceID: DeviceCredentials]

    public init(_ initial: [DeviceID: DeviceCredentials] = [:]) {
        storage = initial
    }

    public func credentials(for device: DeviceID) async throws -> DeviceCredentials? {
        storage[device]
    }

    public func setCredentials(_ credentials: DeviceCredentials?, for device: DeviceID) async throws {
        storage[device] = credentials
    }
}
