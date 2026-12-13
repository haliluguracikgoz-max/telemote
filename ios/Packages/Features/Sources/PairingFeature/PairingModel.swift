import Observation
import RemoteCore

/// Drives the pairing screen for one TV.
///
/// It runs the connection attempt, implements `PairingInteraction` for the adapter (accept on the
/// TV, enter a code) and turns those calls into `phase`, counts down a prompt the user never
/// answers, and maps every `TVError` to a next step (`PairingFailure`).
///
/// ```swift
/// let model = PairingModel(controller: controller, credentials: keychainStore)
/// // PairingView(model: model, ...): call start() when it appears.
/// // phase == .paired: `controller` is connected; hand it to the remote.
/// ```
///
/// Each attempt gets its own `PairingInteraction`; calls from an attempt that was cancelled, timed
/// out or replaced by a retry are ignored (a late `requestCode` throws `TVError.cancelled`).
@MainActor
@Observable
public final class PairingModel {
    /// The TV being paired.
    public let device: TVDevice
    public let timing: PairingTiming
    /// Where the screen is. `.paired` hands the controller to the remote; `.cancelled` closes it.
    public private(set) var phase: PairingPhase = .idle
    /// The code typed so far, while the TV shows one.
    public private(set) var codeEntry: CodeEntry?
    /// Attempts started on this screen: 1 after `start()`, one more per retry.
    public private(set) var attemptCount = 0

    private let connection: PairingConnection
    private let clock: any Clock<Duration>
    @ObservationIgnored private var attemptID = 0
    @ObservationIgnored private var attemptTask: Task<Void, Never>?
    @ObservationIgnored private var timerTask: Task<Void, Never>?
    @ObservationIgnored private var disconnectTask: Task<Void, Never>?
    @ObservationIgnored private var pendingCode: PendingCode?
    @ObservationIgnored private var codeRequestCount = 0

    /// - Parameters:
    ///   - timing: nil picks `PairingTiming.standard(for:)` for the TV's protocol.
    ///   - clock: drives the countdown and the timeouts; tests inject a manual clock.
    public init(
        device: TVDevice,
        connection: PairingConnection,
        timing: PairingTiming? = nil,
        clock: any Clock<Duration> = ContinuousClock()
    ) {
        self.device = device
        self.connection = connection
        self.timing = timing ?? .standard(for: device.tvProtocol)
        self.clock = clock
    }

    /// Pairs through `controller`; `credentials` is the store its adapter uses (for "Pair again").
    public convenience init(
        controller: any TVController,
        credentials: (any CredentialStore)? = nil,
        timing: PairingTiming? = nil,
        clock: any Clock<Duration> = ContinuousClock()
    ) {
        self.init(
            device: controller.device,
            connection: .controller(controller, credentials: credentials),
            timing: timing,
            clock: clock
        )
    }

    /// Which brand instructions and illustration to show.
    public var brand: TVBrandFamily { TVBrandFamily(device.tvProtocol) }

    /// Opens the troubleshooting center for this TV and the current failure.
    public var troubleshootingContext: TroubleshootingContext {
        var issue: TVError?
        if case .failed(let failure) = phase {
            issue = failure.error
        }
        return TroubleshootingContext(entryPoint: .pairing, tvProtocol: device.tvProtocol, issue: issue)
    }

    // MARK: - User actions

    /// Starts the first attempt. Does nothing once started.
    public func start() {
        guard phase == .idle else { return }
        beginAttempt()
    }

    /// Starts a new attempt after a failure or a cancellation.
    public func retry() {
        switch phase {
        case .failed, .cancelled:
            tearDown()
            beginAttempt()
        case .idle, .connecting, .awaitingAcceptance, .enteringCode, .checkingCode, .paired:
            break
        }
    }

    /// Pairs again after `.unauthorized` or `.certificateChanged`, keeping the TV's stored secrets: a
    /// TV that still accepts them connects without a prompt, and the adapter replaces them only when
    /// a new pairing succeeds (issue #21). After `.certificateChanged` the tap is the user's
    /// confirmation that this is their TV, so the old certificate pin is forgotten first and the
    /// certificate the TV presents now is trusted.
    public func pairAgain() {
        guard case .failed(let failure) = phase else { return }
        tearDown()
        guard failure.reason == .certificateChanged else {
            beginAttempt()
            return
        }
        let forget = connection.forgetCredentials
        beginAttempt {
            try? await forget()
        }
    }

    /// Stops the running attempt and closes its connection. Does nothing when no attempt runs, so
    /// it is safe to call when the screen disappears (a paired TV stays connected).
    public func cancel() {
        guard phase.isInProgress else { return }
        tearDown()
        phase = .cancelled
    }

    /// Takes the text field's new content (typed or pasted). A complete code is sent at once.
    public func updateCode(_ input: String) {
        guard var entry = codeEntry, case .enteringCode = phase else { return }
        let wasComplete = entry.isComplete
        entry.update(input)
        codeEntry = entry
        if entry.isComplete && !wasComplete {
            submitCode()
        }
    }

    /// Sends the typed code once it is complete and the TV asked for it.
    public func submitCode() {
        guard case .enteringCode = phase, let code = codeEntry?.code, let pending = pendingCode else { return }
        pendingCode = nil
        phase = .checkingCode
        startTimeout(timing.codeCheckTimeout, error: .timedOut)
        pending.continuation.resume(returning: code)
    }

    /// The app returned to the foreground: after a fix made outside the app (Roku Limited mode),
    /// test again by itself.
    public func appDidBecomeActive() {
        guard case .failed(let failure) = phase, failure.retestsOnForeground else { return }
        retry()
    }
}

// MARK: - Adapter callbacks

extension PairingModel {
    func handleShow(_ prompt: PairingPrompt, attempt: Int) {
        guard attempt == attemptID, phase.isInProgress else { return }
        switch prompt {
        case .acceptOnTV:
            startAcceptanceCountdown()
        case .enterCode(let format):
            if case .enteringCode(let request) = phase, request.format == format {
                return
            }
            resumePendingCode(throwing: .cancelled)
            codeEntry = CodeEntry(format: format)
            phase = .enteringCode(CodeRequest(format: format, attempt: 1))
            // The user types at their own pace; the adapter times out the TV's code dialog.
            cancelTimer()
        }
    }

    func handleCodeRequest(_ format: CodeFormat, codeAttempt: Int, attempt: Int) async throws -> String {
        guard attempt == attemptID, phase.isInProgress else {
            throw TVError.cancelled
        }
        resumePendingCode(throwing: .cancelled)
        if !canKeepTypedCode(for: format, codeAttempt: codeAttempt) {
            codeEntry = CodeEntry(format: format)
        }
        phase = .enteringCode(CodeRequest(format: format, attempt: codeAttempt))
        cancelTimer()
        codeRequestCount += 1
        let requestID = codeRequestCount
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                pendingCode = PendingCode(id: requestID, continuation: continuation)
                // The user may have typed the code before the adapter asked for it.
                if codeEntry?.isComplete == true {
                    submitCode()
                }
            }
        } onCancel: {
            Task { @MainActor in
                self.resumePendingCode(id: requestID, throwing: .cancelled)
            }
        }
    }

    func handleFinish(attempt: Int) {
        guard attempt == attemptID, phase.isInProgress, phase != .connecting else { return }
        resumePendingCode(throwing: .cancelled)
        codeEntry = nil
        phase = .connecting
        startTimeout(timing.connectTimeout, error: .timedOut)
    }
}

// MARK: - Attempts and timers

extension PairingModel {
    private func beginAttempt(prepare: (@Sendable () async -> Void)? = nil) {
        attemptCount += 1
        attemptID += 1
        let attempt = attemptID
        codeEntry = nil
        phase = .connecting
        startTimeout(timing.connectTimeout, error: .timedOut)
        let connection = self.connection
        let previousDisconnect = disconnectTask
        let interaction = AttemptInteraction(model: self, attempt: attempt)
        attemptTask = Task { [weak self] in
            await previousDisconnect?.value
            await prepare?()
            let result: Result<Void, any Error>
            do {
                try await connection.connect(interaction)
                result = .success(())
            } catch {
                result = .failure(error)
            }
            self?.attemptEnded(attempt: attempt, result: result)
        }
    }

    private func attemptEnded(attempt: Int, result: Result<Void, any Error>) {
        guard attempt == attemptID else { return }
        attemptTask = nil
        cancelTimer()
        resumePendingCode(throwing: .cancelled)
        guard phase.isInProgress else { return }
        codeEntry = nil
        switch result {
        case .success:
            phase = .paired
        case .failure(let error):
            if let failure = PairingFailure(error: error) {
                phase = .failed(failure)
            } else {
                phase = .cancelled
            }
        }
    }

    /// Ends the current attempt: late callbacks are ignored from now on, and the connection is
    /// closed before the next attempt connects.
    private func tearDown() {
        attemptID += 1
        cancelTimer()
        resumePendingCode(throwing: .cancelled)
        attemptTask?.cancel()
        attemptTask = nil
        codeEntry = nil
        let connection = self.connection
        let previousDisconnect = disconnectTask
        disconnectTask = Task {
            await previousDisconnect?.value
            await connection.disconnect()
        }
    }

    private func canKeepTypedCode(for format: CodeFormat, codeAttempt: Int) -> Bool {
        guard codeAttempt <= 1, case .enteringCode(let request) = phase else { return false }
        return request.format == format && codeEntry?.format == format
    }

    private func resumePendingCode(id: Int? = nil, throwing error: TVError) {
        guard let pending = pendingCode, id == nil || pending.id == id else { return }
        pendingCode = nil
        pending.continuation.resume(throwing: error)
    }

    private func startTimeout(_ duration: Duration, error timeoutError: TVError) {
        cancelTimer()
        let attempt = attemptID
        let clock = self.clock
        timerTask = Task { [weak self] in
            do {
                try await clock.sleep(for: duration)
            } catch {
                return
            }
            self?.timeoutFired(attempt: attempt, error: timeoutError)
        }
    }

    private func startAcceptanceCountdown() {
        resumePendingCode(throwing: .cancelled)
        codeEntry = nil
        let total = timing.acceptWindow
        let grace = timing.acceptGrace
        phase = .awaitingAcceptance(AcceptanceCountdown(total: total, remaining: total))
        cancelTimer()
        let attempt = attemptID
        let clock = self.clock
        timerTask = Task { [weak self] in
            var remaining = total
            while remaining > .zero {
                let step = min(Duration.seconds(1), remaining)
                do {
                    try await clock.sleep(for: step)
                } catch {
                    return
                }
                remaining -= step
                guard let self, self.updateCountdown(attempt: attempt, remaining: remaining) else { return }
            }
            do {
                try await clock.sleep(for: grace)
            } catch {
                return
            }
            self?.timeoutFired(attempt: attempt, error: .pairingTimedOut)
        }
    }

    private func updateCountdown(attempt: Int, remaining: Duration) -> Bool {
        guard attempt == attemptID, case .awaitingAcceptance(var countdown) = phase else { return false }
        countdown.remaining = remaining
        phase = .awaitingAcceptance(countdown)
        return true
    }

    private func timeoutFired(attempt: Int, error: TVError) {
        guard attempt == attemptID, phase.isInProgress else { return }
        tearDown()
        phase = .failed(PairingFailure(tvError: error))
    }

    private func cancelTimer() {
        timerTask?.cancel()
        timerTask = nil
    }
}

/// A code request the screen has not answered yet.
private struct PendingCode {
    let id: Int
    let continuation: CheckedContinuation<String, any Error>
}

/// The `PairingInteraction` one attempt hands to the adapter. It forwards to the model, which
/// ignores calls from attempts that already ended.
private struct AttemptInteraction: PairingInteraction {
    let model: PairingModel
    let attempt: Int

    func show(_ prompt: PairingPrompt) async {
        await model.handleShow(prompt, attempt: attempt)
    }

    func requestCode(_ format: CodeFormat, attempt codeAttempt: Int) async throws -> String {
        try await model.handleCodeRequest(format, codeAttempt: codeAttempt, attempt: attempt)
    }

    func finish() async {
        await model.handleFinish(attempt: attempt)
    }
}
