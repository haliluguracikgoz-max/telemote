import Foundation
import ProtocolSupport
import RemoteCore
import Transport

extension LGWebOSController {
    /// `hello`, then `register` with the stored key, or with the prompt on the TV when there is
    /// none (docs/protocols/lg.md section 5). `skipStoredKey` pairs anew after the TV refused the
    /// stored key while the user pairs.
    ///
    /// Pair once (issue #21): without a pairing screen, only the TV's own answer to the stored key
    /// ends in a pairing error, and the key is never deleted here; a new pairing replaces it.
    func handshake(pairing: (any PairingInteraction)?, skipStoredKey: Bool, ticket: Int) async throws {
        let helloFrame = try SSAPCodec.hello(id: LGLink.helloID)
        let reply = try await exchange(LGLink.helloID, frame: helloFrame, timeout: timing.handshakeTimeout)
        guard case .hello(let payload) = reply else {
            throw TVError.protocolViolation("Unexpected reply to hello")
        }
        try checkTicket(ticket)
        let hello = LGHelloInfo(payload: payload)
        link?.hello = hello
        guard let credentials = link?.credentials else {
            throw TVError.unreachable
        }
        let storedKey = skipStoredKey ? nil : Self.usableKey(in: credentials, for: hello)
        guard storedKey != nil || pairing != nil else {
            // A key goes only to the TV that issued it. Another TV answering at the paired TV's
            // address is not the paired TV: unreachable for now, not a lost pairing.
            throw Self.keyIssuedElsewhere(credentials, hello: hello) ? TVError.unreachable : TVError.pairingRequired
        }
        let registered: [String: JSONValue]
        do {
            registered = try await register(clientKey: storedKey, pairing: pairing)
        } catch TVError.unauthorized where storedKey != nil && pairing != nil {
            throw LGHandshakeError.keyRefusedWhilePairing
        } catch let failure as TVError where storedKey != nil && pairing == nil && Self.refusesTheKey(failure) {
            await rememberKeyRefused()
            throw failure
        }
        try checkTicket(ticket)
        try await saveRegistration(registered, sentKey: storedKey, hello: hello)
    }

    /// The stored key, unless another TV issued it (`deviceUUID` changed): a key is only ever sent
    /// to the TV that issued it.
    static func usableKey(in credentials: DeviceCredentials, for hello: LGHelloInfo) -> String? {
        guard let key = credentials.clientKey, LGClientKey.isUsable(key) else { return nil }
        guard let issuer = credentials.extras[LGCredentialKey.deviceUUID], let current = hello.deviceUUID else {
            return key
        }
        return issuer == current ? key : nil
    }

    /// The TV's own refusal of the key it was sent: its prompt (it no longer knows the key), `401`
    /// or `403`. A timeout or a closed socket is none.
    static func refusesTheKey(_ failure: TVError) -> Bool {
        switch failure {
        case .pairingRequired, .unauthorized, .pairingRejected:
            true
        default:
            false
        }
    }

    /// Marks the stored key as refused by the TV (`LGCredentialKey.keyRefused`); the key stays.
    func rememberKeyRefused() async {
        let store = dependencies.credentials
        guard var stored = try? await store.credentials(for: device.id), stored.clientKey != nil,
            stored.extras[LGCredentialKey.keyRefused] == nil
        else { return }
        stored.extras[LGCredentialKey.keyRefused] = "1"
        try? await store.setCredentials(stored, for: device.id)
    }

    /// Whether a usable key is stored but was issued by a TV with another `deviceUUID`.
    static func keyIssuedElsewhere(_ credentials: DeviceCredentials, hello: LGHelloInfo) -> Bool {
        guard let key = credentials.clientKey, LGClientKey.isUsable(key),
            let issuer = credentials.extras[LGCredentialKey.deviceUUID], let current = hello.deviceUUID
        else { return false }
        return issuer != current
    }

    /// The TV's first answer to `register`. A PROMPT acknowledgement means the prompt is now on the
    /// screen; anything else is already the outcome, which also resolved the result waiter. Without
    /// a pairing screen a key was sent, so the prompt is the TV's refusal of it: the TV no longer
    /// knows the key (reset, or removed in its settings).
    func registrationAnswered(_ first: SSAPInbound, pairing: (any PairingInteraction)?) async throws {
        guard case .response = first else { return }
        guard case .success = first.outcome else {
            throw TVError.protocolViolation("Registration failed")
        }
        guard let pairing else {
            throw TVError.pairingRequired
        }
        let clock = dependencies.clock
        prompt = Stopwatch(clock: clock)
        state = ControllerState(connection: .pairing(.acceptOnTV))
        await pairing.show(.acceptOnTV)
    }

    /// `400` while the TV boots; `401` for a key the TV rejects; `403 cancelled` when the user
    /// declined, or when the TV gave up on its prompt after about 120 s (section 5.3). Anything that
    /// is not the TV's answer (a timeout, a closed socket) stays transient in `register`.
    static func registrationFailure(_ error: SSAPError, promptShownFor: Duration?, expiry: Duration) -> any Error {
        switch error.code {
        case 400?:
            return LGHandshakeError.booting
        case 401?:
            return TVError.unauthorized
        case 403?:
            guard let promptShownFor, promptShownFor >= expiry else { return TVError.pairingRejected }
            return TVError.pairingTimedOut
        default:
            return TVError.protocolViolation("Registration failed")
        }
    }

    /// Sends `register` and returns the `registered` payload. After a PROMPT acknowledgement the user
    /// decides on the TV, for up to `promptTimeout`.
    private func register(clientKey: String?, pairing: (any PairingInteraction)?) async throws -> [String: JSONValue] {
        guard let replies = link?.replies, let connection = link?.connection else {
            throw TVError.unreachable
        }
        let frame = try SSAPCodec.register(id: LGLink.registerID, clientKey: clientKey)
        let firstReplyTimeout = timing.handshakeTimeout
        prompt = nil
        let outcome: SSAPInbound
        do {
            // The result waiter exists before the frame goes out, so a `registered` frame right
            // behind the acknowledgement is never missed.
            outcome = try await replies.request(LGLink.registerResultKey, timeout: timing.promptTimeout) {
                let first = try await replies.request(LGLink.registerID, timeout: firstReplyTimeout) {
                    try await connection.send(.text(frame))
                }
                try await self.registrationAnswered(first, pairing: pairing)
            }
        } catch {
            let prompted = prompt != nil
            await endPrompt(pairing)
            let failure = TVError(mapping: error)
            throw prompted && failure == .timedOut ? TVError.pairingTimedOut : failure
        }
        let shownFor = prompt?.elapsed
        await endPrompt(pairing)
        switch outcome {
        case .registered(_, let payload):
            return payload
        case .error(_, let error):
            throw Self.registrationFailure(error, promptShownFor: shownFor, expiry: timing.promptExpiry)
        default:
            throw TVError.protocolViolation("Unexpected reply to register")
        }
    }

    /// Ends a prompt shown while registering: back to `.connecting`, and the pairing UI hears of it.
    private func endPrompt(_ pairing: (any PairingInteraction)?) async {
        guard prompt != nil else { return }
        prompt = nil
        if case .pairing = state.connection {
            state = ControllerState(connection: .connecting)
        }
        await pairing?.finish()
    }

    /// Stores the key, the certificate pin and the TV's identity; writes only on a change.
    private func saveRegistration(_ payload: [String: JSONValue], sentKey: String?, hello: LGHelloInfo) async throws {
        guard let current = link else {
            throw TVError.unreachable
        }
        guard let key = try LGClientKey.parse(payload) ?? sentKey else {
            throw TVError.protocolViolation("No client key")
        }
        var updated = current.credentials
        updated.clientKey = key
        updated.extras[LGCredentialKey.keyRefused] = nil
        if let deviceUUID = hello.deviceUUID {
            updated.extras[LGCredentialKey.deviceUUID] = deviceUUID
        }
        if current.endpoint.usesTLS {
            updated.extras[LGCredentialKey.transport] = "wss"
            if let pin = current.connection.peerCertificate?.sha256 {
                updated.pinnedCertificateSHA256 = pin
            }
        }
        guard updated != current.credentials else { return }
        link?.credentials = updated
        // A failed write only means the TV prompts again next time.
        try? await dependencies.credentials.setCredentials(updated, for: device.id)
    }
}
