import Foundation
import ProtocolSupport
import RemoteCore
import Synchronization
import Testing
import Transport
import TransportTesting

@testable import AndroidTVRemote

/// A scripted Android TV on top of `FakeStreamConnection`: pairing on 6467, control on 6466. It
/// answers like the mock TV, with the certificates and code of a pairing-secret vector.
final class FakeAndroidTV: Sendable {
    enum SecretReply: Sendable {
        case accept
        case badSecret
    }

    /// How the control port turns away a client it does not know. Only the TLS alerts say so; the
    /// others look like a TV that is slow, restarting or dropping connections. Which one real TVs use
    /// is a real-TV check (`docs/protocols/androidtv.md` §16).
    enum Refusal: Sendable, CaseIterable, CustomTestStringConvertible {
        /// A TLS alert during the handshake: opening the connection fails.
        case alertInHandshake
        /// The TV drops the connection during the handshake, without an alert.
        case resetInHandshake
        /// TLS 1.3 sends the alert after the handshake: the first read fails.
        case alertAfterHandshake
        /// The connection opens, then the TV closes it before any message.
        case closeAfterHandshake
        /// The connection opens, then breaks (a reset) before any message.
        case resetAfterHandshake

        /// A TLS alert: the only refusal that means the pairing is lost (§9).
        var isAlert: Bool {
            self == .alertInHandshake || self == .alertAfterHandshake
        }

        var testDescription: String {
            switch self {
            case .alertInHandshake: "TLS alert in the handshake"
            case .resetInHandshake: "reset in the handshake"
            case .alertAfterHandshake: "TLS alert after the handshake"
            case .closeAfterHandshake: "close before any message"
            case .resetAfterHandshake: "reset before any message"
            }
        }
    }

    struct Script: Sendable {
        /// Whether the control port accepts this client's certificate (it does once paired).
        var knowsClient = false
        /// How the control port turns this client away while it does not know it.
        var refusal = Refusal.alertInHandshake
        var pairingRequestStatus = PoloStatus.ok
        /// How each pairing connection answers a correct secret; missing entries accept.
        var secretReplies: [SecretReply] = []
        /// Control connections that fail before the TV says anything.
        var silentControlCloses = 0
        /// Control connections open, then the TV says nothing, like a TV that is slow to wake up.
        var staysQuiet = false
        var features: Int32 = 639
        /// The control port's certificate, when it is not the pairing port's.
        var controlCertificate: PeerCertificate?
        /// Control connections wait, like a TLS handshake that never ends, until they are cancelled.
        var holdsControlConnect = false
    }

    private struct State {
        var script: Script
        var requests: [StreamRequest] = []
        var pairing: [FakeStreamConnection] = []
        var control: [FakeStreamConnection] = []
    }

    let certificate: PeerCertificate
    private let expectedSecret: [UInt8]
    private let state: Mutex<State>

    init(vector: SecretVector, script: Script = Script()) throws {
        certificate = PeerCertificate(der: try vector.serverCertificate, sha256: Data(repeating: 0x5A, count: 32))
        expectedSecret = try Hex.bytes(vector.secretHex)
        state = Mutex(State(script: script))
    }

    var requests: [StreamRequest] { state.withLock { $0.requests } }
    var ports: [UInt16] { requests.map(\.port) }
    var pairingConnections: [FakeStreamConnection] { state.withLock { $0.pairing } }
    var controlConnections: [FakeStreamConnection] { state.withLock { $0.control } }

    func connect(_ request: StreamRequest) async throws -> any StreamConnection {
        let script = state.withLock { state -> Script in
            state.requests.append(request)
            return state.script
        }
        switch request.port {
        case 6_467:
            return pairingConnection()
        case 6_466:
            if script.holdsControlConnect {
                try await Self.waitUntilCancelled()
            }
            let presented = script.controlCertificate ?? certificate
            // Like Transport: the pin is checked before the TV looks at the client certificate.
            if case .trustOnFirstUse(pinnedSHA256: let pin?)? = request.tls, pin != presented.sha256 {
                throw TransportError.tls(.certificateChanged)
            }
            guard script.knowsClient else { return try await refuse(script.refusal, with: presented) }
            return controlConnection(presenting: presented)
        default:
            throw TransportError.connectionRefused
        }
    }

    /// The TV forgets this client, as when the user removes the remote in the TV's settings.
    func forgetClient() {
        state.withLock { $0.script.knowsClient = false }
    }

    /// Sends frames from the TV on the latest control connection.
    func send(_ messages: RemoteMessage...) throws {
        let connection = try #require(controlConnections.last)
        connection.receive(Framing.frames(messages.map(\.serialized)))
    }

    private func pairingConnection() -> FakeStreamConnection {
        let index = state.withLock { $0.pairing.count }
        let connection = FakeStreamConnection(peerCertificate: certificate) { [weak self] data in
            self?.answerPairing(data, connection: index) ?? []
        }
        state.withLock { $0.pairing.append(connection) }
        return connection
    }

    private func answerPairing(_ data: Data, connection index: Int) -> [Data] {
        var decoder = FrameDecoder()
        guard let payloads = try? decoder.append(data) else { return [] }
        let script = state.withLock { $0.script }
        var replies: [PoloOuterMessage] = []
        for payload in payloads {
            guard let message = try? PoloOuterMessage(serialized: payload) else { continue }
            var reply = PoloOuterMessage(protocolVersion: 2, status: .ok)
            if message.pairingRequest != nil {
                reply.status = script.pairingRequestStatus
                reply.pairingRequestAck = script.pairingRequestStatus == .ok ? PoloPairingRequestAck() : nil
            } else if message.options != nil {
                reply.options = PoloOptions(outputEncodings: [PoloOuterMessage.hexadecimalCode], preferredRole: .input)
            } else if message.configuration != nil {
                reply.configurationAck = PoloConfigurationAck()
            } else if let secret = message.secret?.secret {
                let accepts = index >= script.secretReplies.count || script.secretReplies[index] == .accept
                if accepts, secret == expectedSecret {
                    reply.secretAck = PoloSecretAck(secret: secret)
                    state.withLock { $0.script.knowsClient = true }
                } else {
                    reply.status = .badSecret
                }
            }
            replies.append(reply)
        }
        return replies.map { Framing.frame($0.serialized) }
    }

    /// A control connection from a client the TV does not know.
    private func refuse(_ refusal: Refusal, with certificate: PeerCertificate) async throws -> FakeStreamConnection {
        let connection = FakeStreamConnection(peerCertificate: certificate)
        switch refusal {
        case .alertInHandshake:
            throw TransportError.tlsHandshakeFailed
        case .resetInHandshake:
            // Transport reports a reset while opening as `.closed` (ECONNRESET).
            throw TransportError.closed
        case .alertAfterHandshake:
            connection.fail(TransportError.tlsHandshakeFailed)
        case .closeAfterHandshake:
            // The incoming stream ends without an error, as after the TV's FIN.
            await connection.close()
        case .resetAfterHandshake:
            // Transport reports a reset as `.closed` (ECONNRESET).
            connection.fail(TransportError.closed)
        }
        state.withLock { $0.control.append(connection) }
        return connection
    }

    private func controlConnection(presenting certificate: PeerCertificate) -> FakeStreamConnection {
        let (script, isSilent) = state.withLock { state -> (Script, Bool) in
            guard state.script.silentControlCloses > 0 else { return (state.script, false) }
            state.script.silentControlCloses -= 1
            return (state.script, true)
        }
        if script.staysQuiet {
            let connection = FakeStreamConnection(peerCertificate: certificate)
            state.withLock { $0.control.append(connection) }
            return connection
        }
        let features = script.features
        let connection = FakeStreamConnection(peerCertificate: certificate) { data in
            FakeAndroidTV.answerControl(data)
        }
        state.withLock { $0.control.append(connection) }
        if isSilent {
            connection.fail(TransportError.closed)
        } else {
            let info = RemoteDeviceInfo(model: "Fake TV", vendor: "Telemote", unknown1: 1, unknown2: "1")
            let configure = RemoteMessage(configure: RemoteConfigure(code1: features, deviceInfo: info))
            connection.receive(Framing.frame(configure.serialized))
        }
        return connection
    }

    /// Cancelling the wait fails it with `.closed`, as Transport does when a connect is cancelled.
    private static func waitUntilCancelled() async throws {
        do {
            try await Task.sleep(for: .seconds(600))
        } catch {
            throw TransportError.closed
        }
    }

    /// The TV's side of the handshake: set active after configure, then ready after set active.
    private static func answerControl(_ data: Data) -> [Data] {
        var decoder = FrameDecoder()
        guard let payloads = try? decoder.append(data) else { return [] }
        var replies: [RemoteMessage] = []
        for payload in payloads {
            guard let message = try? RemoteMessage(serialized: payload) else { continue }
            if message.configure != nil {
                replies.append(RemoteMessage(setActive: RemoteSetActive()))
            }
            if message.setActive != nil {
                replies.append(RemoteMessage(start: RemoteStart(started: true)))
                replies.append(RemoteMessage(setVolumeLevel: RemoteSetVolumeLevel(volumeMax: 100, volumeLevel: 10)))
            }
        }
        return replies.isEmpty ? [] : [Framing.frames(replies.map(\.serialized))]
    }
}

/// A pairing screen where the test types the code whenever it wants.
final class ManualPairing: PairingInteraction {
    private struct Pending {
        let id: Int
        let attempt: Int
        let continuation: CheckedContinuation<String, any Error>
    }

    private struct State {
        var pending: Pending?
        var cancelled: Set<Int> = []
        var nextID = 0
        var finishCount = 0
    }

    private let state = Mutex(State())

    /// The attempt of the code request that waits for the user, if any.
    var pendingAttempt: Int? { state.withLock { $0.pending?.attempt } }
    var finishCount: Int { state.withLock { $0.finishCount } }

    func show(_ prompt: PairingPrompt) async {}

    func finish() async {
        state.withLock { $0.finishCount += 1 }
    }

    func submit(_ code: String) {
        let pending = state.withLock { state -> Pending? in
            defer { state.pending = nil }
            return state.pending
        }
        pending?.continuation.resume(returning: code)
    }

    func requestCode(_ format: CodeFormat, attempt: Int) async throws -> String {
        let id = state.withLock { state -> Int in
            state.nextID += 1
            return state.nextID
        }
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<String, any Error>) in
                let cancelled = state.withLock { state -> Bool in
                    if state.cancelled.remove(id) != nil {
                        return true
                    }
                    state.pending = Pending(id: id, attempt: attempt, continuation: continuation)
                    return false
                }
                if cancelled {
                    continuation.resume(throwing: TVError.cancelled)
                }
            }
        } onCancel: {
            let pending = state.withLock { state -> Pending? in
                guard let pending = state.pending, pending.id == id else {
                    state.cancelled.insert(id)
                    return nil
                }
                state.pending = nil
                return pending
            }
            pending?.continuation.resume(throwing: TVError.cancelled)
        }
    }
}
