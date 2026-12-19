package app.telemote.core

import kotlin.time.TimeMark

// A TV that refuses the connection is on the network, but the service that accepts connections is not
// there (#28): it is starting up. A Samsung TV did not answer for about 30 s after a restart, and then
// refused connections for about 50 s. A TV that goes off may refuse them for a moment too, so right
// after it was switched off a refusal means nothing.
//
// No TV is known that refuses connections in standby. The adapter of one would throw
// [TVError.Unreachable] instead, and the session would show it as asleep.

/** A TV that refuses connections while it starts up. */
internal class Startup(
    /** When it refused a connection for the first time. */
    val began: TimeMark,
) {
    /** Attempts in a row that it did not answer since then. */
    var unanswered: Int = 0

    /**
     * One attempt without an answer may be the moment when the TV begins to accept connections. After
     * more of them it may be off again.
     */
    val isQuiet: Boolean get() = unanswered > 1
}

/** Takes in why an attempt failed, before the session decides what follows. */
internal fun SessionManager.learn(failure: TVError) {
    val current = session ?: return
    if (failure.isNoAnswer) {
        current.startup?.let { it.unanswered += 1 }
        // Without anyone who can hear the TV, this was its silence.
        if (presence == null) current.announcements = current.announcements.hearing(false)
        return
    }
    // The TV was reached, so its announcements say nothing new.
    forgetPresence()
    current.startup?.unanswered = 0
    if (failure == TVError.ConnectionRefused && current.startup == null &&
        current.announcements != Announcements.Fading
    ) {
        current.startup = Startup(began = timeSource.markNow())
    }
}

/**
 * The startup the session waits for: null once it takes longer than
 * [SessionManager.Configuration.startupWindow]. In the background no run goes on past its attempts,
 * and a run with a pairing screen ends with its only one.
 */
internal fun SessionManager.startupInProgress(id: Int): Startup? {
    val current = session?.takeIf { it.id == id } ?: return null
    if (isInBackground || current.runKind?.pairing != null) return null
    return current.startup?.takeIf { it.began.elapsedNow() < configuration.startupWindow }
}
