import Foundation
import Synchronization

extension TVError {
    /// `error` as a `TVError`: cancellation becomes `.cancelled`, anything unexpected a protocol
    /// violation with a static description.
    init(_ error: any Error) {
        switch error {
        case let error as TVError:
            self = error
        case is CancellationError:
            self = .cancelled
        default:
            self = .protocolViolation("Unexpected error")
        }
    }

    /// The TV may answer if we try again later. Not an unanswered prompt on the TV
    /// (`.pairingTimedOut`): another attempt would make the TV ask again, and the app never asks
    /// for the TV's approval on its own (#21).
    var isTransient: Bool {
        switch self {
        case .unreachable, .connectionRefused, .timedOut, .protocolViolation:
            true
        default:
            false
        }
    }

    /// The TV looks switched off or asleep rather than broken.
    var suggestsAsleep: Bool {
        switch self {
        case .unreachable, .connectionRefused, .timedOut:
            true
        default:
            false
        }
    }

    /// Nothing came back from the TV: it is off, or on and cannot be reached (#28). A TV that
    /// refuses the connection was reached.
    var isNoAnswer: Bool {
        self == .unreachable || self == .timedOut
    }
}

/// Whether commands can reach the TV right now. The session manager moves it as the connection
/// changes; the command engine passes straight through when it is open, waits (bounded) while a
/// connection is being made, and fails at once when it is closed.
final class ConnectionGate: Sendable {
    enum Status: Equatable, Sendable {
        case open
        case waiting
        case closed(TVError)
    }

    private struct State {
        var status: Status
        var nextID = 0
        var pending: Set<Int> = []
        var cancelledPending: Set<Int> = []
        var waiters: [Int: CheckedContinuation<Void, any Error>] = [:]
    }

    private let state: Mutex<State>

    init(_ status: Status) {
        state = Mutex(State(status: status))
    }

    var status: Status {
        state.withLock { $0.status }
    }

    var isOpen: Bool { status == .open }

    func set(_ status: Status) {
        let released = state.withLock { state -> [CheckedContinuation<Void, any Error>] in
            state.status = status
            guard status != .waiting else { return [] }
            let waiters = Array(state.waiters.values)
            state.waiters.removeAll()
            return waiters
        }
        for waiter in released {
            switch status {
            case .open, .waiting:
                waiter.resume()
            case .closed(let error):
                waiter.resume(throwing: error)
            }
        }
    }

    /// Returns when the gate is open. Throws the closing error, `TVError.timedOut` after
    /// `timeout`, or `TVError.cancelled`.
    func waitUntilOpen(timeout: Duration, clock: any Clock<Duration>) async throws(TVError) {
        switch status {
        case .open:
            return
        case .closed(let error):
            throw error
        case .waiting:
            break
        }
        guard timeout > .zero else { throw .timedOut }
        do {
            try await withThrowingTaskGroup(of: Void.self) { group in
                group.addTask {
                    try await self.waitForChange()
                }
                group.addTask {
                    try await clock.sleep(for: timeout)
                    throw TVError.timedOut
                }
                defer { group.cancelAll() }
                _ = try await group.next()
            }
        } catch {
            throw TVError(error)
        }
    }

    private func waitForChange() async throws {
        let id = state.withLock { state in
            state.nextID += 1
            state.pending.insert(state.nextID)
            return state.nextID
        }
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
                let immediate = state.withLock { state -> Result<Void, any Error>? in
                    state.pending.remove(id)
                    if state.cancelledPending.remove(id) != nil {
                        return .failure(CancellationError())
                    }
                    switch state.status {
                    case .open:
                        return .success(())
                    case .closed(let error):
                        return .failure(error)
                    case .waiting:
                        state.waiters[id] = continuation
                        return nil
                    }
                }
                if let immediate {
                    continuation.resume(with: immediate)
                }
            }
        } onCancel: {
            let waiter = state.withLock { state -> CheckedContinuation<Void, any Error>? in
                if let waiter = state.waiters.removeValue(forKey: id) {
                    return waiter
                }
                if state.pending.contains(id) {
                    state.cancelledPending.insert(id)
                }
                return nil
            }
            waiter?.resume(throwing: CancellationError())
        }
    }
}
