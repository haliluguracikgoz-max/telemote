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

        var wasPoweredOffRecently: Bool {
            guard let poweredOffAt else { return false }
            return poweredOffAt.elapsed < SessionManager.powerOffWindow
        }

        /// The session reconnects by itself after a drop (nobody waits for that run), so the
        /// foreground or a network change may try again at once instead of waiting out the backoff.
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

    /// How long after a power-off command a drop counts as the TV switching off.
    static let powerOffWindow = Duration.seconds(30)
}
