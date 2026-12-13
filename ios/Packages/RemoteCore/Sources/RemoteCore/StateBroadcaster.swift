import Synchronization

/// Fans the latest value out to any number of `AsyncStream` subscribers. Each stream starts with
/// the current value; a slow subscriber keeps only the newest `bufferSize` values. `finish()`, or
/// releasing the broadcaster, ends every stream.
///
/// Adapters use it for `TVController.stateUpdates()`: keep one in the actor, `send` every new
/// `ControllerState`, and return `stream()`.
public final class StateBroadcaster<Element: Sendable>: Sendable {
    private struct State {
        var value: Element
        var subscribers: [Int: AsyncStream<Element>.Continuation] = [:]
        var nextID = 0
        var isFinished = false
    }

    private let state: Mutex<State>
    private let bufferSize: Int

    public init(_ initial: Element, bufferSize: Int = 16) {
        state = Mutex(State(value: initial))
        self.bufferSize = max(1, bufferSize)
    }

    deinit {
        finish()
    }

    /// The latest value.
    public var value: Element {
        state.withLock { $0.value }
    }

    /// The number of live streams (for tests).
    public var subscriberCount: Int {
        state.withLock { $0.subscribers.count }
    }

    /// Makes `value` the current value and delivers it to every stream. Ignored after `finish()`.
    public func send(_ value: Element) {
        state.withLock { state in
            guard !state.isFinished else { return }
            state.value = value
            for continuation in state.subscribers.values {
                continuation.yield(value)
            }
        }
    }

    /// A new stream that starts with the current value. After `finish()` it yields the last
    /// value and ends.
    public func stream() -> AsyncStream<Element> {
        let (stream, continuation) = AsyncStream.makeStream(
            of: Element.self,
            bufferingPolicy: .bufferingNewest(bufferSize)
        )
        let id = state.withLock { state -> Int? in
            continuation.yield(state.value)
            guard !state.isFinished else { return nil }
            state.nextID += 1
            state.subscribers[state.nextID] = continuation
            return state.nextID
        }
        guard let id else {
            continuation.finish()
            return stream
        }
        continuation.onTermination = { [weak self] _ in
            self?.removeSubscriber(id)
        }
        return stream
    }

    /// Ends every stream; later `send` calls are ignored.
    public func finish() {
        let subscribers = state.withLock { state -> [AsyncStream<Element>.Continuation] in
            guard !state.isFinished else { return [] }
            state.isFinished = true
            let all = Array(state.subscribers.values)
            state.subscribers.removeAll()
            return all
        }
        for continuation in subscribers {
            continuation.finish()
        }
    }

    private func removeSubscriber(_ id: Int) {
        _ = state.withLock { $0.subscribers.removeValue(forKey: id) }
    }
}
