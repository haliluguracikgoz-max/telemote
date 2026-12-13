import Foundation
import RemoteCore

/// The pairing conversation on port 6467 as a pure state machine (§6.2): request, options,
/// configuration, then the secret once the user typed the code. The flow sends what it returns.
struct PairingHandshake: Hashable, Sendable {
    enum Step: Hashable, Sendable {
        case requestSent
        case optionsSent
        case configurationSent
        /// The TV shows the code; the flow asks the user for it.
        case awaitingCode
        case secretSent
        case paired
    }

    enum Next: Hashable, Sendable {
        case send(PoloOuterMessage)
        /// The TV now shows the code.
        case enterCode
        case paired
    }

    /// The service name every v2 client sends.
    static let serviceName = "atvremote"

    private(set) var step = Step.requestSent

    /// The first message, with the name the TV shows in its pairing dialog.
    static func request(clientName: String) -> PoloOuterMessage {
        .pairingRequest(serviceName: serviceName, clientName: clientName)
    }

    /// Applies one TV message and returns what to do next.
    mutating func receive(_ message: PoloOuterMessage) throws(TVError) -> Next {
        try Self.check(message.status)
        guard message.protocolVersion == PoloOuterMessage.protocolVersion2 else {
            throw .protocolViolation("Unsupported pairing protocol version")
        }
        switch step {
        case .requestSent where message.pairingRequestAck != nil:
            step = .optionsSent
            return .send(.options())
        case .optionsSent where message.options != nil:
            step = .configurationSent
            return .send(.configuration())
        case .configurationSent where message.configurationAck != nil:
            step = .awaitingCode
            return .enterCode
        case .secretSent where message.secretAck != nil:
            step = .paired
            return .paired
        default:
            throw .protocolViolation("Unexpected pairing message")
        }
    }

    /// The secret message for the code the user typed.
    mutating func secret(_ alpha: [UInt8]) -> PoloOuterMessage {
        step = .secretSent
        return .secret(alpha)
    }

    /// The error for a status other than OK (§6.1). A wrong secret makes the TV end the session; the
    /// flow then starts again with a new code.
    static func check(_ status: PoloStatus?) throws(TVError) {
        switch status {
        case .ok: return
        case .badSecret: throw .invalidPairingCode
        case .badConfiguration: throw .protocolViolation("Pairing configuration rejected")
        case .error: throw .pairingRejected
        case nil: throw .protocolViolation("Missing pairing status")
        }
    }
}
