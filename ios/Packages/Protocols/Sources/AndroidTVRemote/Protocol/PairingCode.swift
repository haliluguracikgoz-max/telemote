import Foundation
import RemoteCore
import Transport

/// Why a code cannot be used. The raw values match `invalid_codes[].error` in
/// `pairing-secret-vectors.json`.
enum PairingCodeError: String, Error, Hashable, Sendable {
    case badLength = "bad_length"
    case notHex = "not_hex"
    case checkByteMismatch = "check_byte_mismatch"
}

/// The six hexadecimal digits the TV shows (§6.3): the check byte (the first byte of the secret),
/// then the two-byte nonce that goes into the secret.
struct PairingCode: Hashable, Sendable {
    let checkByte: UInt8
    let nonce: [UInt8]

    /// Strict parsing: exactly six hexadecimal digits, either case. Normalize what the user typed
    /// with `CodeFormat.sixHex.normalized(_:)` first (spaces, dashes, other scripts' digits).
    init(_ code: String) throws(PairingCodeError) {
        let characters = Array(code)
        guard characters.count == 6 else { throw .badLength }
        var bytes: [UInt8] = []
        for index in stride(from: 0, to: 6, by: 2) {
            guard let high = Self.hexValue(characters[index]), let low = Self.hexValue(characters[index + 1]) else {
                throw .notHex
            }
            bytes.append(high << 4 | low)
        }
        checkByte = bytes[0]
        nonce = Array(bytes[1...])
    }

    /// ASCII hexadecimal digits only: `Character.hexDigitValue` also accepts full-width forms.
    private static func hexValue(_ character: Character) -> UInt8? {
        guard let ascii = character.asciiValue else { return nil }
        switch ascii {
        case 0x30...0x39: return ascii - 0x30
        case 0x41...0x46: return ascii - 0x41 + 10
        case 0x61...0x66: return ascii - 0x61 + 10
        default: return nil
        }
    }
}

/// The pairing secret (§6.3): alpha = SHA-256(client modulus ‖ client exponent ‖ server modulus ‖
/// server exponent ‖ nonce), each number big-endian without leading zero bytes. The secret is a
/// credential: never log it.
enum PairingSecret {
    static func alpha(clientCertificate: Data, serverCertificate: Data, nonce: [UInt8]) throws(TVError) -> [UInt8] {
        let client: RSAPublicKey
        let server: RSAPublicKey
        do {
            client = try X509.rsaPublicKey(certificateDER: clientCertificate)
            server = try X509.rsaPublicKey(certificateDER: serverCertificate)
        } catch {
            throw .protocolViolation("Unsupported certificate")
        }
        var input = Data()
        input.append(client.modulus)
        input.append(client.exponent)
        input.append(server.modulus)
        input.append(server.exponent)
        input.append(contentsOf: nonce)
        return [UInt8](Hashing.sha256(input))
    }

    /// The secret for `code`. Throws `checkByteMismatch` when the code's first byte does not match
    /// the secret: the TV would refuse it, so the client asks again without sending anything.
    static func secret(
        for code: PairingCode,
        clientCertificate: Data,
        serverCertificate: Data
    ) throws -> [UInt8] {
        let digest = try Self.alpha(
            clientCertificate: clientCertificate,
            serverCertificate: serverCertificate,
            nonce: code.nonce
        )
        guard digest.first == code.checkByte else { throw PairingCodeError.checkByteMismatch }
        return digest
    }
}
