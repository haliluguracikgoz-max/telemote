import Foundation
import ProtocolSupport
import RemoteCore
import Transport

/// Pairs this remote with the TV on port 6467 (§6), asking the user for the code the TV shows.
///
/// A wrong code is caught locally when its check byte does not match, and the user is asked again
/// on the same connection. When the TV refuses the secret (`STATUS_BAD_SECRET`) or closes its code
/// dialog, a new connection makes it show a new code. Nothing here logs codes or secrets.
struct PairingFlow: Sendable {
    /// Pairing connections before giving up.
    static let maximumConnections = 5
    /// Codes asked from the user before giving up, over all connections.
    static let maximumCodeRequests = 10
    /// How long the TV may take to answer one pairing message. The user types without a limit.
    static let replyTimeout: Duration = .seconds(10)

    var host: String
    var port: UInt16
    var clientName: String
    var identity: any ClientIdentity
    var streams: any StreamConnecting
    var clock: any Clock<Duration>
    var interaction: any PairingInteraction
    /// Called each time a TV starts showing a code, after `interaction.show(_:)`.
    var codeShown: @Sendable () async -> Void

    private enum Outcome {
        case paired
        /// The TV ended this pairing session: start a new one, which shows a new code.
        case restart(TVError)
    }

    private enum CodeEvent: Sendable {
        case code(String)
        case tv(Result<PoloOuterMessage, TVError>)
    }

    /// Pairs, or throws: `.cancelled` when the user cancels, `.pairingRejected` when the TV
    /// refuses, `.invalidPairingCode` after too many wrong codes, or a connection error.
    func run() async throws(TVError) {
        var attempt = 1
        var lastError = TVError.unreachable
        for _ in 1...Self.maximumConnections {
            guard attempt <= Self.maximumCodeRequests else { break }
            switch try await pairOnce(attempt: &attempt) {
            case .paired:
                return
            case .restart(let error):
                lastError = error
                attempt += 1
            }
        }
        throw lastError
    }

    private func pairOnce(attempt: inout Int) async throws(TVError) -> Outcome {
        let request = StreamRequest(
            host: host,
            port: port,
            tls: .trustOnFirstUse(pinnedSHA256: nil),
            clientIdentity: identity
        )
        let connection: any StreamConnection
        do {
            connection = try await streams.connect(request)
        } catch {
            throw TVError(mapping: error)
        }
        let inbox = MessageInbox<PoloOuterMessage>(clock: clock)
        let reader = Task {
            await Self.read(connection, into: inbox)
        }
        let result: Result<Outcome, TVError>
        do {
            result = .success(try await converse(on: connection, inbox: inbox, attempt: &attempt))
        } catch {
            result = .failure(TVError(mapping: error))
        }
        reader.cancel()
        await connection.close()
        return try result.get()
    }

    private func converse(
        on connection: any StreamConnection,
        inbox: MessageInbox<PoloOuterMessage>,
        attempt: inout Int
    ) async throws(TVError) -> Outcome {
        guard let serverCertificate = connection.peerCertificate?.der else {
            throw .protocolViolation("No server certificate")
        }
        var handshake = PairingHandshake()
        try await send(PairingHandshake.request(clientName: clientName), on: connection)
        while true {
            let message: PoloOuterMessage
            do {
                message = try await inbox.next(timeout: Self.replyTimeout)
            } catch {
                let failure = TVError(mapping: error)
                // The TV may close instead of answering a wrong secret (§6.4).
                guard handshake.step == .secretSent, failure == .unreachable else { throw failure }
                return .restart(failure)
            }
            let next: PairingHandshake.Next
            do {
                next = try handshake.receive(message)
            } catch {
                let failure = TVError(mapping: error)
                guard failure == .invalidPairingCode else { throw failure }
                return .restart(failure)
            }
            switch next {
            case .send(let reply):
                try await send(reply, on: connection)
            case .enterCode:
                await interaction.show(.enterCode(.sixHex))
                await codeShown()
                guard let alpha = try await askForSecret(serverCertificate, inbox: inbox, attempt: &attempt) else {
                    return .restart(.unreachable)
                }
                do {
                    try await connection.send(Framing.frame(handshake.secret(alpha).serialized))
                } catch {
                    // The TV closed its dialog just before the code arrived.
                    return .restart(TVError(mapping: error))
                }
            case .paired:
                return .paired
            }
        }
    }

    /// The secret for a code with a matching check byte, or nil when the TV ended the session while
    /// the user was typing (its dialog timed out or was dismissed).
    private func askForSecret(
        _ serverCertificate: Data,
        inbox: MessageInbox<PoloOuterMessage>,
        attempt: inout Int
    ) async throws(TVError) -> [UInt8]? {
        while true {
            guard attempt <= Self.maximumCodeRequests else { throw .invalidPairingCode }
            switch try await nextCodeEvent(attempt: attempt, inbox: inbox) {
            case .code(let input):
                if let secret = try secret(for: input, serverCertificate: serverCertificate) {
                    return secret
                }
                attempt += 1
            case .tv(.success(let message)):
                try PairingHandshake.check(message.status)
                throw .protocolViolation("Unexpected pairing message")
            case .tv(.failure(let error)):
                guard error == .unreachable else { throw error }
                return nil
            }
        }
    }

    /// The secret for what the user typed, or nil for a code that cannot be right.
    private func secret(for input: String, serverCertificate: Data) throws(TVError) -> [UInt8]? {
        guard let normalized = CodeFormat.sixHex.normalized(input), let code = try? PairingCode(normalized) else {
            return nil
        }
        do {
            return try PairingSecret.secret(
                for: code,
                clientCertificate: identity.certificateDER,
                serverCertificate: serverCertificate
            )
        } catch PairingCodeError.checkByteMismatch {
            return nil
        } catch {
            throw TVError(mapping: error)
        }
    }

    /// The user's code, or what the TV did first while the user was typing.
    private func nextCodeEvent(attempt: Int, inbox: MessageInbox<PoloOuterMessage>) async throws(TVError) -> CodeEvent {
        let interaction = self.interaction
        do {
            return try await withThrowingTaskGroup(of: CodeEvent.self) { group in
                group.addTask {
                    try await .code(interaction.requestCode(.sixHex, attempt: attempt))
                }
                group.addTask {
                    do {
                        return try await .tv(.success(inbox.next(timeout: nil)))
                    } catch {
                        return .tv(.failure(TVError(mapping: error)))
                    }
                }
                defer { group.cancelAll() }
                guard let event = try await group.next() else { throw TVError.cancelled }
                return event
            }
        } catch {
            throw TVError(mapping: error)
        }
    }

    private func send(_ message: PoloOuterMessage, on connection: any StreamConnection) async throws(TVError) {
        do {
            try await connection.send(Framing.frame(message.serialized))
        } catch {
            throw TVError(mapping: error)
        }
    }

    /// Reads pairing messages until the connection ends. A malformed message ends the session.
    private static func read(_ connection: any StreamConnection, into inbox: MessageInbox<PoloOuterMessage>) async {
        var decoder = FrameDecoder()
        do {
            for try await chunk in connection.incoming {
                for payload in try decoder.append(chunk) {
                    let message = try PoloOuterMessage(serialized: payload)
                    inbox.deliver(message)
                }
            }
            inbox.close(.unreachable)
        } catch let error as WireError {
            inbox.close(error.tvError)
        } catch {
            inbox.close(TVError(mapping: error))
        }
    }
}
