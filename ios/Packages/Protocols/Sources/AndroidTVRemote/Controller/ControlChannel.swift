import Foundation
import ProtocolSupport
import RemoteCore
import Transport

// The control connection on port 6466 (§7): reading frames, answering the TV and watching for
// silence. Every event carries the connection's generation; events from an older connection are
// ignored.
extension AndroidTVRemoteController {
    /// Starts the single reader of `connection.incoming`. The ready request may call this after a
    /// hop to this actor; by then `disconnect()` may have ended that connection, and nothing starts.
    func startReading(_ connection: any StreamConnection, generation: Int) {
        guard generation == self.generation else { return }
        readerTask?.cancel()
        readerTask = Task { [weak self] in
            var decoder = FrameDecoder()
            var end = ConnectionEnd.closed
            do {
                for try await chunk in connection.incoming {
                    let payloads = try decoder.append(chunk)
                    guard let self else { return }
                    await self.received(payloads, generation: generation)
                }
            } catch let error as WireError {
                end = .failed(error.tvError)
            } catch TransportError.tlsHandshakeFailed {
                end = .tlsFailure
            } catch {
                end = .failed(TVError(mapping: error))
            }
            await self?.connectionEnded(end, generation: generation)
        }
    }

    /// Applies frames from the TV and sends the replies (configure, set active, pong) in one write.
    /// A payload that does not decode is skipped (§7.8); a framing error ends the connection.
    func received(_ payloads: [[UInt8]], generation: Int) async {
        guard generation == self.generation, let connection else { return }
        keepAlive?.noteActivity()
        var replies: [RemoteMessage] = []
        for payload in payloads {
            messageCount += 1
            guard let message = try? RemoteMessage(serialized: payload) else { continue }
            if message.pingRequest != nil {
                heardPing = true
            }
            replies.append(contentsOf: session.receive(message))
        }
        if session.isReady {
            ready.resolve(generation, with: ())
        }
        if phase == .connected {
            watchSilenceIfPinging(generation: generation)
            publish()
        }
        guard !replies.isEmpty else { return }
        do {
            try await connection.send(Framing.frames(replies.map(\.serialized)))
        } catch {
            // The reader sees the connection end and reports it.
        }
    }

    /// The TV closed the connection or it failed. While connecting, the waiting connect handles it;
    /// once connected, the session manager reconnects after `.disconnected`.
    func connectionEnded(_ end: ConnectionEnd, generation: Int) async {
        guard generation == self.generation else { return }
        lastEnd = end
        let failure: TVError
        switch end {
        case .closed: failure = .unreachable
        case .tlsFailure: failure = .protocolViolation("TLS handshake failed")
        case .failed(let error): failure = error
        }
        ready.failAll(failure)
        guard phase == .connected else { return }
        await closeControlConnection()
        if case .failed(.protocolViolation) = end {
            phase = .failed(failure)
        } else {
            phase = .disconnected
        }
        publish()
    }

    /// Watches for silence once the TV has pinged on this connection (§7.3). The TV pings about every
    /// 5 s while no command is sent; before its first ping, or without the ping feature, nothing
    /// arrives regularly, so silence means nothing. Messages in both directions count as activity.
    func watchSilenceIfPinging(generation: Int) {
        guard keepAlive == nil, heardPing, session.negotiated.contains(.ping) else { return }
        let supervisor = KeepAliveSupervisor(
            interval: Self.silenceCheckInterval,
            timeout: Self.silenceTimeout,
            clock: dependencies.clock,
            onTimeout: { [weak self] in
                await self?.silenceTimedOut(generation: generation)
            }
        )
        keepAlive = supervisor
        supervisor.start()
    }

    func silenceTimedOut(generation: Int) async {
        guard generation == self.generation, phase == .connected else { return }
        self.generation += 1
        await closeControlConnection()
        phase = .disconnected
        publish()
    }
}
