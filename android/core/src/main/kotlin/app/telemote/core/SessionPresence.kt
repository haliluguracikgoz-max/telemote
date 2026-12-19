package app.telemote.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// A TV that does not answer is off, or it is on and cannot be reached (#28): some TVs stop receiving
// what is sent to everyone on the network, so no device can look up their hardware address, and every
// connection times out while the TV goes on announcing itself. Both look the same to a connect
// attempt, so the session asks the app's [TVPresence] while it tries to connect.

/**
 * What the announcements of a TV that does not answer say, from one answer of [TVPresence] to the
 * next.
 */
internal enum class Announcements {
    /** No answer yet. */
    Unknown,

    /** None: the TV is off or asleep, or its kind does not announce itself. */
    Silent,

    /**
     * Heard for the first time after a silence: the TV was probably just switched on and may answer in
     * a moment, so it is not called unreachable yet.
     */
    Starting,

    /** The TV is on. */
    Steady,

    /**
     * The TV was switched off: with the app, or it said so itself. It may announce itself or refuse
     * connections a little longer, which means nothing until it was silent once, or the app was away
     * for a while.
     */
    Fading,
    ;

    val isOn: Boolean get() = this == Starting || this == Steady

    val isOff: Boolean get() = this == Silent || this == Fading

    /** With the next answer. */
    fun hearing(isAnnouncing: Boolean): Announcements = when {
        !isAnnouncing -> Silent
        this == Silent -> Starting
        this == Fading -> Fading
        else -> Steady
    }

    /** Starting over. A TV that was switched off stays off. */
    fun forgotten(): Announcements = if (this == Fading) Fading else Unknown
}

/**
 * One question to [TVPresence]. It outlives an attempt that fails at once, so the answer is there (or
 * almost) when the session needs it.
 */
internal class PresenceQuestion(
    presence: TVPresence,
    device: TVDevice,
    /** Not the scope of the run: a [TVPresence] that ignores cancellation never holds up the next run. */
    scope: CoroutineScope,
    timeSource: TimeSource,
) {
    private val asked = timeSource.markNow()

    /** The answer; null once the question was cancelled. */
    private val outcome = CompletableDeferred<Boolean?>()

    private val job: Job = scope.launch {
        val isAnnouncing = try {
            presence.isAnnouncing(device)
        } catch (_: Exception) {
            // It cannot listen, so it heard nothing. A cancelled question has its outcome already.
            false
        }
        outcome.complete(isAnnouncing)
    }

    val isRecent: Boolean get() = asked.elapsedNow() < LIFETIME

    /** The answer, as soon as it is there; null when the question was cancelled. */
    suspend fun answer(): Boolean? = outcome.await()

    fun cancel() {
        outcome.complete(null)
        job.cancel()
    }

    private companion object {
        /**
         * How long a question that nobody needed the answer of stays good. After that the TV may have
         * been switched on or off, and the next attempt asks again.
         */
        val LIFETIME: Duration = 5.seconds
    }
}

/**
 * Asks whether the TV announces itself, when an attempt to connect starts: the attempt and the
 * question run side by side. A recent question whose answer nobody needed yet goes on. Nothing is
 * asked in the background, nor about the Demo TV, which is not on the network.
 */
internal fun SessionManager.askForPresence(id: Int) {
    val presence = presence ?: return
    val current = session?.takeIf { it.id == id } ?: return
    if (isInBackground || current.device.tvProtocol == TVProtocol.Demo) return
    val question = current.presenceQuestion
    if (question != null) {
        if (question.isRecent) return
        question.cancel()
    }
    current.presenceQuestion = PresenceQuestion(presence, current.device, scope, timeSource)
}

/**
 * What the TV's announcements say after a failed attempt: waits for the answer to the question in
 * progress. Without one (no [TVPresence], the background, the Demo TV) nothing changes.
 */
internal suspend fun SessionManager.hearPresence(id: Int, runId: Int): Announcements {
    val question = current(id, runId).presenceQuestion
    if (question != null) {
        val answer = question.answer()
        val current = current(id, runId)
        current.presenceQuestion = null
        if (answer != null) current.announcements = current.announcements.hearing(answer)
    }
    return current(id, runId).announcements
}

/** Ends the question in progress. What the TV announced so far still counts. */
internal fun SessionManager.stopAskingForPresence() {
    val current = session ?: return
    current.presenceQuestion?.cancel()
    current.presenceQuestion = null
}

/**
 * Ends the question in progress and forgets what the TV announced: it answered something, or the app
 * moved to the background, where nobody listens.
 */
internal fun SessionManager.forgetPresence() {
    stopAskingForPresence()
    session?.let { it.announcements = it.announcements.forgotten() }
}
