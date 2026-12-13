#if os(macOS)
import Foundation
import Synchronization
import Testing
import TransportTesting

/// The handling of the mock TV's process. A time limit cannot end a blocking wait, so a mock that
/// hangs has to fail its test by itself instead of stopping the whole run (macOS run 49104213201).
@Suite(
    "LG mock TV process",
    .enabled(if: MockLGTV.isEnabled, "Needs macOS and TELEMOTE_INTEGRATION=1"),
    .timeLimit(.minutes(1))
)
struct LGMockProcessTests {
    @Test func stopsAProcessThatIgnoresSIGTERM() async throws {
        let script = "process.on('SIGTERM', () => {}); console.log('ready'); setInterval(() => {}, 1000);"
        let process = try await MockLGProcess.start(node: ["-e", script], readyLine: "ready", within: .seconds(15))
        let clock = ContinuousClock()
        let started = clock.now
        process.stop(waitingAfterSIGTERM: .milliseconds(200))
        #expect(!process.isRunning)
        #expect(clock.now - started < .seconds(5))
    }

    @Test func givesUpOnAProcessThatNeverGetsReady() async {
        let clock = ContinuousClock()
        let started = clock.now
        let error = await #expect(throws: MockLGTV.Failure.self) {
            try await MockLGProcess.start(node: ["-e", Self.silent], readyLine: "ready", within: .milliseconds(300))
        }
        guard case .timedOut? = error else {
            Issue.record("Expected a time-out, got \(String(describing: error))")
            return
        }
        #expect(clock.now - started < .seconds(10))
    }

    @Test func reportsAProcessThatEndsBeforeItIsReady() async {
        let script = "process.stderr.write('listen EADDRINUSE 127.0.0.1:13001\\n', () => process.exit(1));"
        let error = await #expect(throws: MockLGTV.Failure.self) {
            try await MockLGProcess.start(node: ["-e", script], readyLine: "ready", within: .seconds(15))
        }
        guard case .notStarted(let output)? = error else {
            Issue.record("Expected the end of the process, got \(String(describing: error))")
            return
        }
        #expect(output.contains("listen EADDRINUSE"))
    }

    /// A process that runs and prints nothing.
    static let silent = "setInterval(() => {}, 1000);"
}

/// A node process for one test, such as the mock LG TV, stopped with SIGTERM, or SIGKILL when that
/// does not end it. Every wait here has a limit and no test thread blocks on a read (a time limit
/// cannot end either), so a mock that hangs fails its test, not the run.
final class MockLGProcess: @unchecked Sendable {
    // @unchecked: the process is only touched from the test task that owns this object.
    private let process = Process()
    /// The process's stdout and stderr, drained by its readability handler for the life of the
    /// process, so it never writes to a full or closed pipe.
    private let output = Pipe()
    private let printed = PrintedText()

    /// The mock LG TV (`tools/mock-tvs/lg/server.mjs` on the test ports, with Wake-on-LAN off), once
    /// it listens on both ports: its start-up banner ends with the console commands.
    static func start() async throws -> MockLGProcess {
        let arguments = [
            Fixtures.url("tools/mock-tvs/lg/server.mjs").path,
            "--wss-port", String(MockLGTV.securePort),
            "--ws-port", String(MockLGTV.plainPort),
            "--wol-port", "off",
        ]
        return try await start(node: arguments, readyLine: "Type a command", within: .seconds(15))
    }

    /// Runs `node` with `arguments` and returns once it printed `readyLine`. Stops it and throws
    /// `notStarted` when it ends first, or `timedOut` when the line does not come within `limit`.
    static func start(
        node arguments: [String],
        readyLine: String,
        within limit: Duration
    ) async throws -> MockLGProcess {
        let process = MockLGProcess()
        do {
            try await process.run(arguments, readyLine: readyLine, within: limit)
        } catch {
            process.stop()
            throw error
        }
        return process
    }

    var isRunning: Bool {
        process.isRunning
    }

    /// Ends the process: SIGTERM, then SIGKILL when it still runs after `grace`.
    func stop(waitingAfterSIGTERM grace: Duration = .seconds(3)) {
        if process.isRunning {
            process.terminate()
            if !waitForExit(within: grace) {
                kill(process.processIdentifier, SIGKILL)
                _ = waitForExit(within: .seconds(2))
            }
        }
        output.fileHandleForReading.readabilityHandler = nil
    }

    private func run(_ arguments: [String], readyLine: String, within limit: Duration) async throws {
        process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
        process.arguments = ["node"] + arguments
        process.standardInput = FileHandle.nullDevice
        process.standardOutput = output
        process.standardError = output
        // Read on a dispatch queue: a blocking read would hold a thread of the test pool.
        output.fileHandleForReading.readabilityHandler = { [printed] handle in
            let data = handle.availableData
            if data.isEmpty {
                handle.readabilityHandler = nil  // the end of the output
            }
            printed.append(data)
        }
        try process.run()
        let deadline = ContinuousClock.now + limit
        while !printed.contains(readyLine) {
            guard process.isRunning else {
                let last = await outputAtItsEnd()
                throw MockLGTV.Failure.notStarted("The process ended: \(last)")
            }
            guard ContinuousClock.now < deadline else {
                throw MockLGTV.Failure.timedOut("The process did not get ready: \(printed.tail)")
            }
            try await Task.sleep(for: .milliseconds(20))
        }
    }

    /// The end of the output once the pipe reports it, so a failure shows the process's last words;
    /// one second at most.
    private func outputAtItsEnd() async -> String {
        let deadline = ContinuousClock.now + .seconds(1)
        while !printed.ended, ContinuousClock.now < deadline {
            try? await Task.sleep(for: .milliseconds(10))
        }
        return printed.tail
    }

    /// Polls for the end of the process; false when it still runs at the limit.
    private func waitForExit(within limit: Duration) -> Bool {
        let deadline = ContinuousClock.now + limit
        while process.isRunning {
            guard ContinuousClock.now < deadline else { return false }
            usleep(10_000)
        }
        return true
    }
}

/// What the process printed so far, appended by the pipe's readability handler.
private final class PrintedText: Sendable {
    private let state = Mutex((bytes: Data(), ended: false))

    /// Adds what the pipe delivered; empty data is the end of the output.
    func append(_ data: Data) {
        state.withLock { current in
            if data.isEmpty {
                current.ended = true
            } else {
                current.bytes.append(data)
            }
        }
    }

    /// Whether the pipe reported the end of the output.
    var ended: Bool {
        state.withLock { $0.ended }
    }

    func contains(_ text: String) -> Bool {
        state.withLock { $0.bytes.range(of: Data(text.utf8)) != nil }
    }

    /// The last 500 characters, for a failure message.
    var tail: String {
        let bytes = state.withLock { $0.bytes }
        let text = String(bytes: bytes, encoding: .utf8) ?? "\(bytes.count) bytes that are not UTF-8"
        return String(text.suffix(500))
    }
}
#endif
