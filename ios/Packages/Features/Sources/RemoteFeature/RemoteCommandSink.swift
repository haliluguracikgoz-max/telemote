import Foundation
import RemoteCore

/// Where the remote screen sends what the user presses. `SessionCommandSink` sends to the app's
/// `SessionManager`, `EngineCommandSink` to a `CommandEngine` (Demo TV); tests use fakes.
///
/// `RemoteScreenModel` calls it in the order the user pressed, one call at a time: each call
/// returns before the next one starts. A thrown error becomes an error haptic and an inline toast.
public protocol RemoteCommandSink: Sendable {
    /// Presses and releases `key` once.
    func tap(_ key: RemoteKey) async throws(TVError)

    /// Starts pressing `key` and returns once the press has begun, never waiting for the release
    /// (`CommandEngine.keyDown(_:)`): a key the TV holds natively (`ControllerState.holdableKeys`)
    /// goes down; a key that repeats while held sends one tap now and repeats until `release(_:)`.
    func hold(_ key: RemoteKey) async throws(TVError)

    /// Ends a press started with `hold(_:)`. Does nothing for a key that is not held.
    func release(_ key: RemoteKey) async throws(TVError)

    /// Wakes a sleeping TV (Wake-on-LAN) and reconnects to it.
    func wake() async throws(TVError)

    /// Tries to connect to the TV again now ("Try again").
    func reconnect() async throws(TVError)

    /// The TV's inputs (`Capability.inputList`), for the Source list (#27).
    func inputs() async throws(TVError) -> [TVInput]

    /// Switches the TV to the input with `id` (`Capability.inputSwitch`).
    func switchInput(id: String) async throws(TVError)
}

/// Sends to the app's session: commands go through its command engine in order, and the power
/// key wakes a TV that is not connected.
public struct SessionCommandSink: RemoteCommandSink {
    private let session: SessionManager

    public init(session: SessionManager) {
        self.session = session
    }

    public func tap(_ key: RemoteKey) async throws(TVError) {
        try await session.send(.key(key, .tap))
    }

    public func hold(_ key: RemoteKey) async throws(TVError) {
        try await session.keyDown(key)
    }

    public func release(_ key: RemoteKey) async throws(TVError) {
        try await session.keyUp(key)
    }

    public func wake() async throws(TVError) {
        try await session.wake()
    }

    public func reconnect() async throws(TVError) {
        try await session.reconnect()
    }

    public func inputs() async throws(TVError) -> [TVInput] {
        try await session.inputs()
    }

    public func switchInput(id: String) async throws(TVError) {
        try await session.send(.switchInput(id: id))
    }
}

/// Sends straight to a `CommandEngine`, for a TV driven without a session (Demo TV, previews).
/// Such a TV cannot be woken or reconnected: `wake()` and `reconnect()` throw
/// `TVError.unsupported`.
public struct EngineCommandSink: RemoteCommandSink {
    private let engine: CommandEngine
    private let controller: (any TVController)?

    /// - Parameter controller: the engine's TV, which answers questions such as its inputs;
    ///   without it, `inputs()` throws `TVError.unsupported`.
    public init(engine: CommandEngine, controller: (any TVController)? = nil) {
        self.engine = engine
        self.controller = controller
    }

    public func tap(_ key: RemoteKey) async throws(TVError) {
        try await engine.send(.key(key, .tap))
    }

    public func hold(_ key: RemoteKey) async throws(TVError) {
        try await engine.keyDown(key)
    }

    public func release(_ key: RemoteKey) async throws(TVError) {
        try await engine.keyUp(key)
    }

    public func wake() async throws(TVError) {
        throw .unsupported
    }

    public func reconnect() async throws(TVError) {
        throw .unsupported
    }

    public func inputs() async throws(TVError) -> [TVInput] {
        guard let controller else { throw .unsupported }
        do {
            return try await controller.inputs()
        } catch {
            throw .fromSink(error)
        }
    }

    public func switchInput(id: String) async throws(TVError) {
        try await engine.send(.switchInput(id: id))
    }
}

extension TVError {
    /// `error` as a `TVError`: sinks throw only `TVError`s, so anything else is unexpected.
    static func fromSink(_ error: any Error) -> TVError {
        switch error {
        case let error as TVError: error
        case is CancellationError: .cancelled
        default: .protocolViolation("Unexpected error")
        }
    }
}
