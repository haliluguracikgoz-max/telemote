import Foundation
import RemoteCore
import Synchronization
import Testing
import TransportTesting

@testable import AndroidTVRemote

/// Fixture files of this brand, under `shared/protocol-fixtures/androidtv/`.
enum AndroidTVFixtures {
    static let directory = "shared/protocol-fixtures/androidtv/"

    static func decode<Value: Decodable>(_ type: Value.Type, _ file: String) throws -> Value {
        try JSONDecoder().decode(type, from: Fixtures.data(directory + file))
    }

    static func pairingMessages() throws -> [MessageFixture] {
        try decode(MessageFile.self, "pairing/messages.json").messages
    }

    static func controlFile() throws -> ControlFile {
        try decode(ControlFile.self, "control/messages.json")
    }

    static func controlMessage(_ id: String) throws -> MessageFixture {
        let messages = try controlFile().messages
        return try #require(messages.first(where: { $0.id == id }), "control message \(id)")
    }

    static func pairingMessage(_ id: String) throws -> MessageFixture {
        try #require(pairingMessages().first(where: { $0.id == id }), "pairing message \(id)")
    }

    static func secretVectors() throws -> SecretVectorFile {
        try decode(SecretVectorFile.self, "pairing-secret-vectors.json")
    }

    static func vector(_ id: String) throws -> SecretVector {
        try #require(secretVectors().vectors.first(where: { $0.id == id }), "vector \(id)")
    }
}

struct MessageFile: Decodable {
    var messages: [MessageFixture]
}

struct ControlFile: Decodable {
    var messages: [MessageFixture]
    var typicalSequence: [String]

    enum CodingKeys: String, CodingKey {
        case messages
        case typicalSequence = "typical_sequence"
    }
}

struct MessageFixture: Decodable {
    var id: String
    var direction: String
    var payloadHex: String
    var frameHex: String
    var roundtrip: Bool

    enum CodingKeys: String, CodingKey {
        case id
        case direction
        case payloadHex = "payload_hex"
        case frameHex = "frame_hex"
        case roundtrip
    }

    var payload: [UInt8] {
        get throws { try Hex.bytes(payloadHex) }
    }

    var frame: [UInt8] {
        get throws { try Hex.bytes(frameHex) }
    }

    var isFromTV: Bool { direction == "tv_to_client" }
}

struct SecretVectorFile: Decodable {
    var vectors: [SecretVector]
    var invalidCodes: [InvalidCode]

    enum CodingKeys: String, CodingKey {
        case vectors
        case invalidCodes = "invalid_codes"
    }
}

struct SecretVector: Decodable {
    var id: String
    var code: String
    var clientCertificateBase64: String
    var serverCertificateBase64: String
    var secretHex: String
    var secretFrameHex: String
    var secretAckFrameHex: String

    enum CodingKeys: String, CodingKey {
        case id
        case code
        case clientCertificateBase64 = "client_certificate_der_base64"
        case serverCertificateBase64 = "server_certificate_der_base64"
        case secretHex = "secret_hex"
        case secretFrameHex = "secret_frame_hex"
        case secretAckFrameHex = "secret_ack_frame_hex"
    }

    var clientCertificate: Data {
        get throws { try #require(Data(base64Encoded: clientCertificateBase64)) }
    }

    var serverCertificate: Data {
        get throws { try #require(Data(base64Encoded: serverCertificateBase64)) }
    }
}

struct InvalidCode: Decodable {
    var code: String
    var error: String
}

enum Hex {
    struct InvalidHex: Error {}

    static func bytes(_ hex: String) throws -> [UInt8] {
        let digits = Array(hex.utf8)
        guard digits.count.isMultiple(of: 2) else { throw InvalidHex() }
        var bytes: [UInt8] = []
        bytes.reserveCapacity(digits.count / 2)
        for index in stride(from: 0, to: digits.count, by: 2) {
            guard let high = value(digits[index]), let low = value(digits[index + 1]) else { throw InvalidHex() }
            bytes.append(high << 4 | low)
        }
        return bytes
    }

    static func data(_ hex: String) throws -> Data {
        try Data(bytes(hex))
    }

    static func string(_ bytes: some Sequence<UInt8>) -> String {
        bytes.map { byte in
            let text = String(byte, radix: 16)
            return byte < 16 ? "0" + text : text
        }.joined()
    }

    private static func value(_ digit: UInt8) -> UInt8? {
        switch digit {
        case UInt8(ascii: "0")...UInt8(ascii: "9"): digit - UInt8(ascii: "0")
        case UInt8(ascii: "a")...UInt8(ascii: "f"): digit - UInt8(ascii: "a") + 10
        case UInt8(ascii: "A")...UInt8(ascii: "F"): digit - UInt8(ascii: "A") + 10
        default: nil
        }
    }
}

/// SplitMix64: a small deterministic generator, so fuzz runs repeat exactly.
struct SeededGenerator: RandomNumberGenerator {
    private var state: UInt64

    init(seed: UInt64) {
        state = seed
    }

    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var value = state
        value = (value ^ (value >> 30)) &* 0xBF58_476D_1CE4_E5B9
        value = (value ^ (value >> 27)) &* 0x94D0_49BB_1331_11EB
        return value ^ (value >> 31)
    }
}

/// A pairing screen that types the given codes in order and records what the adapter asked.
final class ScriptedPairing: PairingInteraction {
    private struct Log {
        var codes: [String]
        var prompts: [PairingPrompt] = []
        var attempts: [Int] = []
        var finishCount = 0
    }

    private let log: Mutex<Log>

    init(codes: [String]) {
        log = Mutex(Log(codes: codes))
    }

    var prompts: [PairingPrompt] { log.withLock { $0.prompts } }
    var attempts: [Int] { log.withLock { $0.attempts } }
    var finishCount: Int { log.withLock { $0.finishCount } }

    func show(_ prompt: PairingPrompt) async {
        log.withLock { $0.prompts.append(prompt) }
    }

    func requestCode(_ format: CodeFormat, attempt: Int) async throws -> String {
        let code = log.withLock { log -> String? in
            log.attempts.append(attempt)
            return log.codes.isEmpty ? nil : log.codes.removeFirst()
        }
        guard let code else { throw TVError.cancelled }
        return code
    }

    func finish() async {
        log.withLock { $0.finishCount += 1 }
    }
}

/// Waits until `condition` holds, checking every millisecond for up to `timeout` of real time.
func eventually(
    timeout: Duration = .seconds(10),
    _ condition: @Sendable () async -> Bool,
    sourceLocation: SourceLocation = #_sourceLocation
) async {
    let clock = ContinuousClock()
    let deadline = clock.now.advanced(by: timeout)
    while clock.now < deadline {
        if await condition() {
            return
        }
        _ = try? await Task.sleep(for: .milliseconds(1))
    }
    Issue.record("Condition never became true", sourceLocation: sourceLocation)
}
