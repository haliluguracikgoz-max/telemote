import Foundation
import ProtocolSupport
import RemoteCore
import Synchronization

/// Messages from one connection, in order, for one consumer. A reader task calls `deliver` for each
/// message and `close` when the connection ends; `next` waits for the next message. After `close`,
/// buffered messages still come out first, then every `next` throws the close error.
final class MessageInbox<Message: Sendable>: Sendable {
    private struct Waiter {
        let id: Int
        let continuation: CheckedContinuation<Message, any Error>
    }

    private struct State {
        var messages: [Message] = []
        var closeError: TVError?
        var waiter: Waiter?
        /// Waits cancelled before they were registered.
        var cancelled: Set<Int> = []
        var nextID = 0
    }

    /// More buffered messages than this means the consumer stopped reading: the inbox closes.
    static var maximumBufferedMessages: Int { 64 }

    private let state = Mutex(State())
    private let clock: any Clock<Duration>

    init(clock: any Clock<Duration>) {
        self.clock = clock
    }

    func deliver(_ message: Message) {
        let resumed = state.withLock { state -> (Waiter?, overflow: Bool) in
            guard state.closeError == nil else { return (nil, false) }
            if let waiter = state.waiter {
                state.waiter = nil
                return (waiter, false)
            }
            guard state.messages.count < Self.maximumBufferedMessages else { return (nil, true) }
            state.messages.append(message)
            return (nil, false)
        }
        if resumed.overflow {
            close(.protocolViolation("Too many messages"))
        }
        resumed.0?.continuation.resume(returning: message)
    }

    /// Ends the inbox. Only the first error counts.
    func close(_ error: TVError) {
        let waiter = state.withLock { state -> Waiter? in
            if state.closeError == nil {
                state.closeError = error
            }
            // A registered waiter means nothing is buffered.
            let waiter = state.waiter
            state.waiter = nil
            return waiter
        }
        waiter?.continuation.resume(throwing: error)
    }

    /// The next message. Throws `.timedOut` after `timeout` (nil waits as long as it takes), the
    /// close error, or `.cancelled`. A message that arrives as the wait times out may be dropped.
    func next(timeout: Duration?) async throws(TVError) -> Message {
        do {
            guard let timeout else { return try await take() }
            let clock = self.clock
            return try await withThrowingTaskGroup(of: Message.self) { group in
                group.addTask {
                    try await self.take()
                }
                group.addTask {
                    try await clock.sleep(for: timeout)
                    throw TVError.timedOut
                }
                defer { group.cancelAll() }
                guard let message = try await group.next() else { throw TVError.cancelled }
                return message
            }
        } catch {
            throw TVError(mapping: error)
        }
    }

    private func take() async throws -> Message {
        let id = state.withLock { state -> Int in
            state.nextID += 1
            return state.nextID
        }
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Message, any Error>) in
                let ready = state.withLock { state -> Result<Message, any Error>? in
                    if state.cancelled.remove(id) != nil {
                        return .failure(CancellationError())
                    }
                    if !state.messages.isEmpty {
                        return .success(state.messages.removeFirst())
                    }
                    if let error = state.closeError {
                        return .failure(error)
                    }
                    guard state.waiter == nil else { return .failure(TVError.protocolViolation("Concurrent reads")) }
                    state.waiter = Waiter(id: id, continuation: continuation)
                    return nil
                }
                if let ready {
                    continuation.resume(with: ready)
                }
            }
        } onCancel: {
            cancel(id)
        }
    }

    private func cancel(_ id: Int) {
        let waiter = state.withLock { state -> Waiter? in
            if let waiter = state.waiter, waiter.id == id {
                state.waiter = nil
                return waiter
            }
            // Not registered yet (the latest wait), so registering must fail. An older id finished.
            if id == state.nextID {
                state.cancelled.insert(id)
            }
            return nil
        }
        waiter?.continuation.resume(throwing: CancellationError())
    }
}
