// Ported from ios/Packages/Discovery/Sources/Discovery/Announcements/AnnouncedTVs.swift.
package app.telemote.discovery

import kotlin.time.ComparableTimeMark
import kotlin.time.Duration

/**
 * The TVs that announce themselves during a scan, and since when. A TV that was not heard for
 * [lifetime] is gone. Not thread-safe: a scan confines it.
 */
internal class AnnouncedTvs(private val lifetime: Duration) {
    /** A TV that announces itself. */
    data class Announcer(
        val uuid: String,
        val host: String,
        /** Since when it has announced itself without a longer break. */
        val since: ComparableTimeMark,
        val lastHeard: ComparableTimeMark,
    )

    /** Every address where a TV announced itself so far. It may be back there after a restart. */
    val hosts: Set<String> get() = allHosts

    private val allHosts = LinkedHashSet<String>()

    /** In the order they were first heard. */
    private val tvs = ArrayList<Announcer>()

    fun hear(announcement: SamsungAnnouncement, now: ComparableTimeMark) {
        tvs.removeAll { it.isGone(now) }
        val index = tvs.indexOfFirst { it.uuid == announcement.uuid }
        if (index >= 0 && tvs[index].host == announcement.host) {
            if (announcement.isGoodbye) tvs.removeAt(index) else tvs[index] = tvs[index].copy(lastHeard = now)
            return
        }
        if (announcement.isGoodbye) return
        if (index >= 0) tvs.removeAt(index) // it has a new address
        if (tvs.size >= MAXIMUM_COUNT) return
        tvs += Announcer(announcement.uuid, announcement.host, since = now, lastHeard = now)
        if (allHosts.size < MAXIMUM_COUNT) allHosts += announcement.host
    }

    /** Counts the time of every TV from [now]. */
    fun startOver(now: ComparableTimeMark) {
        tvs.replaceAll { it.copy(since = now) }
    }

    /** The TVs that still announce themselves, and have done so for at least [duration]. */
    fun present(duration: Duration, now: ComparableTimeMark): List<Announcer> =
        tvs.filter { !it.isGone(now) && now - it.since >= duration }

    private fun Announcer.isGone(now: ComparableTimeMark): Boolean = now - lastHeard > lifetime

    companion object {
        /** More than any home has. A device that invents TVs fills no memory. */
        const val MAXIMUM_COUNT = 32
    }
}
