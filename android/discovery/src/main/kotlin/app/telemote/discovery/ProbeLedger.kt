// Ported from ios/Packages/Discovery/Sources/Discovery/Engine/ProbeLedger.swift.
package app.telemote.discovery

import kotlin.time.ComparableTimeMark
import kotlin.time.Duration

/**
 * A probe the ledger let through: which brands on which host, and whether a strategy pointed at the
 * host (targeted) or the sweep reached it.
 */
internal data class ProbeTicket(
    val host: String,
    val brands: Set<ProbeBrand>,
    val isTargeted: Boolean,
    /** The ledger's generation when the ticket was issued. */
    val generation: Int,
)

/**
 * Which hosts and brands a scan probes, and when again (issue #28).
 *
 * - A probe whose endpoint answered (a reply or a refused connection) is not repeated by a sweep for
 *   [reprobeInterval], nor by a targeted probe when a targeted probe got that answer. The refusal of
 *   a TV that is starting up does not count ([ScanSession.finish]).
 * - A probe that got no answer holds nothing back: the host may not exist, a packet may have been
 *   lost, or the system may still be waiting for local network access, which fails every local
 *   packet.
 * - A targeted probe (a saved TV, an mDNS or SSDP hint, a second look after a sweep) is never held
 *   back by the sweep, and runs once at a time per host and brand.
 *
 * Not thread-safe: the scan session confines it.
 */
internal class ProbeLedger(val reprobeInterval: Duration) {
    private data class Key(val host: String, val brand: ProbeBrand)

    private class Record {
        var answered: ComparableTimeMark? = null
        var targetedAnswered: ComparableTimeMark? = null
        var isTargeted = false
    }

    /** Changes when the ledger is cleared, so probes that started before record nothing. */
    var generation = 0
        private set
    private val records = HashMap<Key, Record>()

    /** The sweep's ticket for the due brands of [brands] on [host]; null when none is due. */
    fun sweepTicket(host: String, brands: Set<ProbeBrand> = ProbeBrand.EVERY_BRAND, now: ComparableTimeMark): ProbeTicket? {
        val due = brands.filterTo(LinkedHashSet()) { brand ->
            val record = records[Key(host, brand)] ?: return@filterTo true
            !record.isTargeted && !isRecent(record.answered, now)
        }
        if (due.isEmpty()) return null
        return ProbeTicket(host, due, isTargeted = false, generation = generation)
    }

    /**
     * A targeted ticket for the due brands of [brands] on [host], marked as running until it is
     * finished; null when none is due.
     */
    fun targetedTicket(host: String, brands: Set<ProbeBrand>, now: ComparableTimeMark): ProbeTicket? {
        val due = brands.filterTo(LinkedHashSet()) { brand ->
            val record = records[Key(host, brand)] ?: return@filterTo true
            !record.isTargeted && !isRecent(record.targetedAnswered, now)
        }
        if (due.isEmpty()) return null
        for (brand in due) {
            records.getOrPut(Key(host, brand)) { Record() }.isTargeted = true
        }
        return ProbeTicket(host, due, isTargeted = true, generation = generation)
    }

    /**
     * Records the end of [ticket]'s probe: [answered] are the brands whose endpoint answered.
     * Ignored when the ledger was cleared after the ticket was issued.
     */
    fun finish(ticket: ProbeTicket, answered: Set<ProbeBrand>, now: ComparableTimeMark) {
        if (ticket.generation != generation) return
        for (brand in ticket.brands) {
            val record = records.getOrPut(Key(ticket.host, brand)) { Record() }
            if (ticket.isTargeted) record.isTargeted = false
            if (brand in answered) {
                record.answered = now
                if (ticket.isTargeted) record.targetedAnswered = now
            }
        }
    }

    /** Forgets everything (a new network): every host is due again at once. */
    fun forget() {
        records.clear()
        generation += 1
    }

    private fun isRecent(instant: ComparableTimeMark?, now: ComparableTimeMark): Boolean =
        instant != null && now - instant < reprobeInterval
}

/**
 * How long a scan has been running, without the time the app spent frozen: Android freezes cached
 * apps, but the clocks run on. A gap between two ticks longer than [longestGap] is a suspension, and
 * counts as [longestGap].
 */
internal class RunningTime(start: ComparableTimeMark, val longestGap: Duration) {
    private var accumulated = Duration.ZERO
    private var lastTick = start

    /** The running time at [now]. */
    fun elapsed(now: ComparableTimeMark): Duration = accumulated + (now - lastTick).coerceIn(Duration.ZERO, longestGap)

    /** Adds the time up to [now]. Returns true when the gap since the last tick was a suspension. */
    fun tick(now: ComparableTimeMark): Boolean {
        val gap = (now - lastTick).coerceAtLeast(Duration.ZERO)
        accumulated += minOf(gap, longestGap)
        lastTick = now
        return gap > longestGap
    }
}
