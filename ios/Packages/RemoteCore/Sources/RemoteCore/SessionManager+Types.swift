import Foundation

extension SessionManager {
    public struct Configuration: Sendable {
        public var backoff: ExponentialBackoff
        /// Connection attempts before the TV is shown as asleep (or failed).
        public var maximumReconnectAttempts: Int
        /// After those attempts, keep trying a TV that does not answer while the app is in the
        /// foreground, the delay growing to the backoff's maximum, until it answers: a paired TV
        /// stays paired and reconnects by itself (#21). A refusal of the stored pairing stops it.
        public var keepsTrying: Bool
        /// A TV that does not answer but announces itself (`TVPresence`) is on. It is shown as
        /// unreachable not sooner than this after the connection was lost or the connect began:
        /// until then it may be a hiccup.
        public var unreachableDelay: Duration
        /// A TV that refuses the connection is starting up: it is on the network before the service
        /// that accepts connections. It is shown as reconnecting for this long, and only then as
        /// `.failed(.connectionRefused)`.
        public var startupWindow: Duration
        /// The longest pause between attempts while the TV is on, because it announces itself or
        /// starts up, instead of the growing backoff: the next attempt should come soon after the
        /// moment when the TV can be reached.
        public var awakeRetryInterval: Duration
        /// How long the connection stays open in the background.
        public var backgroundTimeout: Duration
        /// After a wake signal, how long to keep trying to connect, and how often.
        public var wakeRetryWindow: Duration
        public var wakeRetryInterval: Duration
        /// How long a command waits for a reconnect in progress before it fails.
        public var commandGracePeriod: Duration
        /// Also wake the TV when `connect(to:)` or a foreground reconnect finds it asleep. Off by
        /// default: the UI offers "Wake TV" instead of switching a TV on by surprise.
        public var wakesOnConnect: Bool
        public var keyRepeat: KeyRepeatTiming

        public init(
            backoff: ExponentialBackoff = ExponentialBackoff(),
            maximumReconnectAttempts: Int = 6,
            keepsTrying: Bool = true,
            unreachableDelay: Duration = .seconds(8),
            startupWindow: Duration = .seconds(120),
            awakeRetryInterval: Duration = .seconds(3),
            backgroundTimeout: Duration = .seconds(300),
            wakeRetryWindow: Duration = .seconds(25),
            wakeRetryInterval: Duration = .seconds(2),
            commandGracePeriod: Duration = .seconds(2),
            wakesOnConnect: Bool = false,
            keyRepeat: KeyRepeatTiming = KeyRepeatTiming()
        ) {
            self.backoff = backoff
            self.maximumReconnectAttempts = maximumReconnectAttempts
            self.keepsTrying = keepsTrying
            self.unreachableDelay = unreachableDelay
            self.startupWindow = startupWindow
            self.awakeRetryInterval = awakeRetryInterval
            self.backgroundTimeout = backgroundTimeout
            self.wakeRetryWindow = wakeRetryWindow
            self.wakeRetryInterval = wakeRetryInterval
            self.commandGracePeriod = commandGracePeriod
            self.wakesOnConnect = wakesOnConnect
            self.keyRepeat = keyRepeat
        }
    }

    enum Phase: Equatable, Sendable {
        /// The first connection to this TV in this session (pairing allowed).
        case connecting
        case connected
        case reconnecting(attempt: Int)
        case asleep
        /// Closed after the background timeout, lost in the background, or pairing cancelled.
        case suspended
        case failed(TVError)
    }

    struct Session {
        let id: Int
        var device: TVDevice
        let controller: any TVController
        let engine: CommandEngine
        let gate: ConnectionGate
        var phase = Phase.connecting
        /// The latest snapshot from the controller.
        var latest = ControllerState()
        /// The snapshot from the last time the session was connected.
        var lastConnected: ControllerState?
        var observer: Task<Void, Never>?
        var run: Task<Void, any Error>?
        var runID = 0
        /// What started the run in progress (or the last one).
        var runKind: Run?
        /// The run whose connect attempt is in progress.
        var attemptingRun: Int?
        /// The prompt the TV showed during that attempt (Allow during an automatic reconnect):
        /// what the UI sees until the attempt ends, even once the TV moves on to connecting.
        var attemptPrompt: PairingPrompt?
        /// Closing the controller after the session was parked.
        var teardown: Task<Void, Never>?
        /// When the user last switched the TV off from the app: a drop soon after is expected,
        /// so the session shows the TV asleep instead of reconnecting.
        var poweredOffAt: Stopwatch?
        /// The question to `TVPresence` whose answer the session has not used yet.
        var presenceQuestion: PresenceQuestion?
        /// What the TV's announcements said while it did not answer.
        var announcements = Announcements.unknown
        /// The TV refuses connections, as one that starts up does; nil when it does not.
        var startup: Startup?

        var wasPoweredOffRecently: Bool {
            guard let poweredOffAt else { return false }
            return poweredOffAt.elapsed < SessionManager.powerOffWindow
        }

        /// The session reconnects by itself after a drop, or while the TV starts up (nobody waits
        /// for that run), so the foreground or a network change may try again at once instead of
        /// waiting out the backoff.
        var isReconnectingAfterDrop: Bool {
            guard case .reconnecting = phase, run != nil, case .reconnect? = runKind else { return false }
            return true
        }

        /// A connect attempt of the current run waits for the user's answer on the TV (Allow):
        /// starting over would take the prompt away.
        var isWaitingForAnswerOnTV: Bool {
            attemptingRun == runID && attemptPrompt != nil
        }
    }

    /// What started a connection run (see `startRun(_:session:)`).
    enum Run: Sendable {
        /// `connect(to:)`: pairing allowed on the first attempt.
        case initial((any PairingInteraction)?)
        /// Foreground, "Try again", or a kill switch lifted: first attempt at once.
        case resume
        /// The connection dropped, or a TV that did not answer is starting up: backoff before every
        /// attempt, never a wake.
        case reconnect
        /// `wake()` or power on while asleep.
        case wake
        /// `adopt(_:)`: the controller arrives connected (a pairing flow connected it); when it is
        /// not connected any more, it is connected again without pairing and without a wake.
        case adopt
        /// A run gave up on a TV that does not answer (asleep, or failed for a reason that may
        /// pass): keeps trying while the app is in the foreground, the delay growing to the
        /// backoff's maximum, and leaves the phase as it is until the TV answers. Nobody waits for
        /// it, and it never wakes the TV.
        case probe
    }

    /// How long after a power-off command a drop counts as the TV switching off.
    static let powerOffWindow = Duration.seconds(30)
}

extension SessionManager.Run {
    var pairing: (any PairingInteraction)? {
        if case .initial(let pairing) = self {
            return pairing
        }
        return nil
    }

    /// The phase a run starts in; nil keeps the current one.
    var initialPhase: SessionManager.Phase? {
        switch self {
        case .initial, .adopt:
            .connecting
        case .resume, .reconnect, .wake:
            .reconnecting(attempt: 1)
        case .probe:
            // What the screen shows stays until the TV answers.
            nil
        }
    }

    func phase(forAttempt attempt: Int) -> SessionManager.Phase {
        if case .initial = self, attempt == 1 {
            return .connecting
        }
        return .reconnecting(attempt: attempt)
    }

    /// The pause before `attempt`: none before the first attempt of a run someone is waiting for.
    func delay(beforeAttempt attempt: Int, backoff: ExponentialBackoff) -> Duration? {
        switch self {
        case .reconnect, .probe:
            return backoff.delay(forAttempt: attempt)
        case .initial, .resume, .wake, .adopt:
            return attempt == 1 ? nil : backoff.delay(forAttempt: attempt - 1)
        }
    }
}

extension SessionManager.Phase {
    var isConnecting: Bool {
        switch self {
        case .connecting, .reconnecting:
            true
        case .connected, .asleep, .suspended, .failed:
            false
        }
    }

    /// A TV that does not answer, or failed for a reason that may pass: the session keeps trying
    /// it by itself, and it never needs pairing again.
    var isWorthRetrying: Bool {
        switch self {
        case .asleep:
            true
        case .failed(let error):
            error.isTransient
        case .connecting, .connected, .reconnecting, .suspended:
            false
        }
    }

    /// Whether coming back to the foreground should try to connect again.
    var resumesOnForeground: Bool {
        switch self {
        case .suspended, .asleep:
            true
        case .failed(let error):
            error.isTransient || error == .limitedMode || error == .disabledRemotely
        case .connecting, .connected, .reconnecting:
            false
        }
    }

    var gateStatus: ConnectionGate.Status {
        switch self {
        case .connected:
            .open
        case .connecting, .reconnecting:
            .waiting
        case .asleep, .suspended:
            .closed(.unreachable)
        case .failed(let error):
            .closed(error)
        }
    }

    /// Whether a power command should wake (or retry) the TV instead of going to the controller.
    func wantsWake(for intent: PowerIntent) -> Bool {
        switch self {
        case .connected:
            false
        case .connecting, .reconnecting:
            intent == .on
        case .asleep, .suspended, .failed:
            intent != .off
        }
    }

    /// The error a command gets while the session is in this phase.
    var commandError: TVError {
        if case .failed(let error) = self {
            return error
        }
        return .unreachable
    }
}

extension SessionManager.Session {
    /// The controller state the UI sees in the current phase.
    var snapshot: ControllerState {
        switch phase {
        case .connecting:
            var state = latest
            switch state.connection {
            case .connecting, .pairing:
                break
            default:
                state.connection = .connecting
            }
            return state
        case .connected:
            var state = latest
            state.connection = .connected
            return state
        case .reconnecting(let attempt):
            return keeping(promptOr(.reconnecting(attempt: attempt)))
        case .asleep:
            return keeping(promptOr(.asleep))
        case .suspended:
            return keeping(.disconnected)
        case .failed(let error):
            return keeping(promptOr(.failed(error)))
        }
    }

    /// The prompt the TV shows while an attempt waits for the user's answer there (Allow during
    /// an automatic reconnect), so the UI can ask for it; otherwise `connection`.
    private func promptOr(_ connection: ConnectionState) -> ConnectionState {
        guard isWaitingForAnswerOnTV, let attemptPrompt else { return connection }
        return .pairing(attemptPrompt)
    }

    private func keeping(_ connection: ConnectionState) -> ControllerState {
        var state = lastConnected ?? latest
        state.connection = connection
        return state
    }
}

extension ConnectionState {
    var failure: TVError? {
        if case .failed(let error) = self {
            return error
        }
        return nil
    }
}
