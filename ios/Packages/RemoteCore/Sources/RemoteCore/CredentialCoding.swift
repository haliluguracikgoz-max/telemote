import Foundation

/// Why credentials could not be stored. Safe to log: it never carries a secret.
public enum CredentialStoreError: Error, Hashable, Sendable {
    /// The credentials are larger than one item may be (64 KiB once encoded).
    case tooLarge
    /// The Keychain refused the operation with this `OSStatus`.
    case keychain(status: Int32)
}

/// How one TV's credentials are kept in a Keychain item: compact JSON, at most 64 KiB. Data that
/// does not decode (damaged, or written by an unknown version) reads as no credentials, so the TV
/// asks to pair again instead of failing.
enum CredentialCoding {
    static let maximumBytes = 64 * 1_024
    static let maximumDepth = 8

    static func encode(_ credentials: DeviceCredentials) throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        let data = try encoder.encode(credentials)
        guard data.count <= maximumBytes else { throw CredentialStoreError.tooLarge }
        return data
    }

    static func decode(_ data: Data) -> DeviceCredentials? {
        guard JSONShape.fits(data, maximumBytes: maximumBytes, maximumDepth: maximumDepth) else { return nil }
        return try? JSONDecoder().decode(DeviceCredentials.self, from: data)
    }
}
