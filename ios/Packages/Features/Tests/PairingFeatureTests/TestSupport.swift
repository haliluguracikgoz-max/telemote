import RemoteCore
import Testing

@testable import PairingFeature

// MARK: - Fake TV

/// A controller whose `connect` runs a script, so tests play the adapter's side of pairing.
actor FakeTVController: TVController {
    typealias Script = @Sendable (_ attempt: Int, _ pairing: any PairingInteraction) async throws -> Void

    nonisolated let device: TVDevice
    private(set) var state = ControllerState()
    private(set) var connectCount = 0
    private(set) var disconnectCount = 0
    private let script: Script

    init(device: TVDevice = .fixture(), script: @escaping Script) {
        self.device = device
        self.script = script
    }

    func stateUpdates() -> AsyncStream<ControllerState> {
        let current = state
        return AsyncStream { continuation in
            continuation.yield(current)
            continuation.finish()
        }
    }

    func connect(pairing: (any PairingInteraction)?) async throws {
        connectCount += 1
        guard let pairing else {
            throw TVError.pairingRequired
        }
        state.connection = .connecting
        try await script(connectCount, pairing)
        state.connection = .connected
    }

    func disconnect() async {
        disconnectCount += 1
        state.connection = .disconnected
    }

    func perform(_ command: Command) async throws {
        throw TVError.unsupported
    }
}

extension TVDevice {
    static func fixture(_ tvProtocol: TVProtocol = .androidTVRemote) -> TVDevice {
        TVDevice(
            id: DeviceID(rawValue: "living-room"),
            tvProtocol: tvProtocol,
            name: "Living Room TV",
            host: "192.168.1.20"
        )
    }
}

// MARK: - Async helpers

/// A one-shot signal a fake waits on; the test opens or fails it. Waiting is cancellable.
actor Gate {
    private var result: Result<Void, any Error>?
    private var waiters: [Int: CheckedContinuation<Void, any Error>] = [:]
    private var nextID = 0

    func wait() async throws {
        if let result {
            return try result.get()
        }
        nextID += 1
        let id = nextID
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
                if let result {
                    continuation.resume(with: result)
                } else if Task.isCancelled {
                    continuation.resume(throwing: CancellationError())
                } else {
                    waiters[id] = continuation
                }
            }
        } onCancel: {
            Task { await self.cancelWaiter(id) }
        }
    }

    func open() {
        resolve(.success(()))
    }

    func fail(_ error: any Error) {
        resolve(.failure(error))
    }

    private func resolve(_ value: Result<Void, any Error>) {
        guard result == nil else { return }
        result = value
        let pending = waiters
        waiters = [:]
        for continuation in pending.values {
            continuation.resume(with: value)
        }
    }

    private func cancelWaiter(_ id: Int) {
        waiters.removeValue(forKey: id)?.resume(throwing: CancellationError())
    }
}

/// Collects values from fakes running on other executors.
actor Recorder<Value: Sendable> {
    private(set) var values: [Value] = []

    func append(_ value: Value) {
        values.append(value)
    }
}

/// Yields (and briefly sleeps) until `condition` holds, or records an issue after about 2 s.
@MainActor
func waitUntil(
    _ description: String = "the condition",
    sourceLocation: SourceLocation = #_sourceLocation,
    _ condition: @MainActor () async -> Bool
) async {
    for iteration in 1...20_000 {
        if await condition() {
            return
        }
        if iteration.isMultiple(of: 20) {
            try? await Task.sleep(for: .milliseconds(1))
        } else {
            await Task.yield()
        }
    }
    Issue.record("Timed out waiting for \(description)", sourceLocation: sourceLocation)
}

extension PairingPhase {
    var failure: PairingFailure? {
        guard case .failed(let failure) = self else { return nil }
        return failure
    }

    var codeRequest: CodeRequest? {
        guard case .enteringCode(let request) = self else { return nil }
        return request
    }

    var countdown: AcceptanceCountdown? {
        guard case .awaitingAcceptance(let countdown) = self else { return nil }
        return countdown
    }
}
