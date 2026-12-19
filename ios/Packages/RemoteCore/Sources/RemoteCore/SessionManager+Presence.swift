import Foundation

// A TV that does not answer is off, or it is on and cannot be reached (#28): some TVs stop receiving
// what is sent to everyone on the network, so no device can look up their hardware address, and
// every connection times out while the TV goes on announcing itself. Both look the same to a connect
// attempt, so the session asks the app's `TVPresence` while it tries to connect.

/// What the announcements of a TV that does not answer say, from one answer of `TVPresence` to the
/// next.
enum Announcements: Equatable, Sendable {
    /// No answer yet.
    case unknown
    /// None: the TV is off or asleep, or its kind does not announce itself.
    case silent
    /// Heard for the first time after a silence: the TV was probably just switched on and may
    /// answer in a moment, so it is not called unreachable yet.
    case starting
    /// The TV is on.
    case steady
    /// The TV was switched off: with the app, or it said so itself. It may announce itself or refuse
    /// connections a little longer, which means nothing until it was silent once, or the app was away
    /// for a while.
    case fading

    var isOn: Bool { self == .starting || self == .steady }

    var isOff: Bool { self == .silent || self == .fading }

    /// Takes the next answer.
    mutating func hear(_ isAnnouncing: Bool) {
        guard isAnnouncing else {
            self = .silent
            return
        }
        switch self {
        case .unknown, .starting, .steady:
            self = .steady
        case .silent:
            self = .starting
        case .fading:
            break
        }
    }

    /// Starts over. A TV that was switched off stays off.
    mutating func forget() {
        if self != .fading {
            self = .unknown
        }
    }
}

/// One question to `TVPresence`. It outlives an attempt that fails at once, so the answer is there
/// (or almost) when the session needs it.
struct PresenceQuestion: Sendable {
    /// How long a question that nobody needed the answer of stays good. After that the TV may have
    /// been switched on or off, and the next attempt asks again.
    static let lifetime = Duration.seconds(5)

    private let age: Stopwatch
    private let answers: AsyncStream<Bool>
    private let continuation: AsyncStream<Bool>.Continuation
    private let task: Task<Void, Never>

    init(_ presence: any TVPresence, about device: TVDevice, clock: any Clock<Duration>) {
        let (answers, continuation) = AsyncStream.makeStream(of: Bool.self)
        self.answers = answers
        self.continuation = continuation
        age = Stopwatch(clock: clock)
        task = Task {
            continuation.yield(await presence.isAnnouncing(device))
            continuation.finish()
        }
    }

    var isRecent: Bool { age.elapsed < Self.lifetime }

    /// The answer, once; nil when the question or the waiting task was cancelled. The wait ends at
    /// once then, whatever the app's `TVPresence` does, so it never holds up the next run.
    func answer() async -> Bool? {
        for await answer in answers {
            return answer
        }
        return nil
    }

    func cancel() {
        continuation.finish()
        task.cancel()
    }
}

extension SessionManager {
    /// Asks whether the TV announces itself, when an attempt to connect starts: the attempt and the
    /// question run side by side. A recent question whose answer nobody needed yet goes on. Nothing
    /// is asked in the background, nor about the Demo TV, which is not on the network.
    func askForPresence(_ id: Int) {
        guard let presence, !isInBackground, let current = session, current.id == id,
            current.device.tvProtocol != .demo
        else { return }
        if let question = current.presenceQuestion {
            if question.isRecent {
                return
            }
            question.cancel()
        }
        session?.presenceQuestion = PresenceQuestion(presence, about: current.device, clock: clock)
    }

    /// What the TV's announcements say after a failed attempt: waits for the answer to the question
    /// in progress. Without one (no `TVPresence`, the background, the Demo TV) nothing changes.
    func hearPresence(_ id: Int, _ runID: Int) async throws(TVError) -> Announcements {
        if let question = try current(id, runID).presenceQuestion {
            let answer = await question.answer()
            try ensureCurrent(id, runID)
            session?.presenceQuestion = nil
            if let answer {
                session?.announcements.hear(answer)
            }
        }
        return try current(id, runID).announcements
    }

    /// Ends the question in progress. What the TV announced so far still counts.
    func stopAskingForPresence() {
        session?.presenceQuestion?.cancel()
        session?.presenceQuestion = nil
    }

    /// Ends the question in progress and forgets what the TV announced: it answered something, or
    /// the app moved to the background, where nobody listens.
    func forgetPresence() {
        stopAskingForPresence()
        session?.announcements.forget()
    }
}
