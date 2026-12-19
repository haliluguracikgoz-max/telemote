import Foundation

// A TV that refuses the connection is on the network, but the service that accepts connections is not
// there (#28): it is starting up. A Samsung TV did not answer for about 30 s after a restart, and then
// refused connections for about 50 s. A TV that goes off may refuse them for a moment too, so right
// after it was switched off a refusal means nothing.
//
// No TV is known that refuses connections in standby. The adapter of one would throw `.unreachable`
// instead, and the session would show it as asleep.

/// A TV that refuses connections while it starts up.
struct Startup: Sendable {
    /// Since it refused a connection for the first time.
    let age: Stopwatch
    /// Attempts in a row that it did not answer since then.
    var unanswered = 0

    /// One attempt without an answer may be the moment when the TV begins to accept connections. After
    /// more of them it may be off again.
    var isQuiet: Bool { unanswered > 1 }
}

extension SessionManager {
    /// Takes in why an attempt failed, before the session decides what follows.
    func learn(from failure: TVError) {
        if failure.isNoAnswer {
            session?.startup?.unanswered += 1
            if presence == nil {
                // Nobody can hear the TV, so this was its silence.
                session?.announcements.hear(false)
            }
            return
        }
        // The TV was reached, so its announcements say nothing new.
        forgetPresence()
        session?.startup?.unanswered = 0
        guard failure == .connectionRefused, let current = session, current.startup == nil,
            current.announcements != .fading
        else { return }
        let clock = self.clock
        session?.startup = Startup(age: Stopwatch(clock: clock))
    }

    /// The startup the session waits for: nil once it takes longer than `startupWindow`. In the
    /// background no run goes on past its attempts, and a run with a pairing screen ends with its only
    /// one.
    func startupInProgress(_ id: Int) -> Startup? {
        guard !isInBackground, let current = session, current.id == id, current.runKind?.pairing == nil,
            let startup = current.startup, startup.age.elapsed < configuration.startupWindow
        else { return nil }
        return startup
    }
}
