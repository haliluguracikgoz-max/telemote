import Foundation

/// A probe the ledger let through: which brands on which host, and whether a strategy pointed at
/// the host (targeted) or the sweep reached it.
struct ProbeTicket: Hashable, Sendable {
    let host: String
    let brands: Set<ProbeBrand>
    let isTargeted: Bool
    /// The ledger's generation when the ticket was issued.
    let generation: Int
}

/// Which hosts and brands a scan probes, and when again (issue #28).
///
/// - A probe whose endpoint answered (a reply or a refused connection) is not repeated by a sweep
///   for `reprobeInterval`, nor by a targeted probe when a targeted probe got that answer. The refusal
///   of a TV that is starting up does not count (`ScanSession.noteStartingTVs`).
/// - A probe that got no answer holds nothing back: the host may not exist, a packet may have been
///   lost, or iOS may still be asking for local network access, which fails every local packet.
/// - A targeted probe (a saved TV, a Bonjour or SSDP hint, a second look after a sweep) is never
///   held back by the sweep, and runs once at a time per host and brand.
struct ProbeLedger {
    private struct Key: Hashable {
        let host: String
        let brand: ProbeBrand
    }

    private struct Record {
        var answered: ContinuousClock.Instant?
        var targetedAnswered: ContinuousClock.Instant?
        var isTargeted = false
    }

    let reprobeInterval: Duration
    /// Changes when the ledger is cleared, so probes that started before record nothing.
    private(set) var generation = 0
    private var records: [Key: Record] = [:]

    init(reprobeInterval: Duration) {
        self.reprobeInterval = reprobeInterval
    }

    /// The sweep's ticket for the due brands of `brands` on `host`; nil when none is due.
    func sweepTicket(
        for host: String,
        brands: Set<ProbeBrand> = ProbeBrand.everyBrand,
        at now: ContinuousClock.Instant
    ) -> ProbeTicket? {
        let due = brands.filter { brand in
            guard let record = records[Key(host: host, brand: brand)] else { return true }
            return !record.isTargeted && !isRecent(record.answered, at: now)
        }
        guard !due.isEmpty else { return nil }
        return ProbeTicket(host: host, brands: due, isTargeted: false, generation: generation)
    }

    /// A targeted ticket for the due brands of `brands` on `host`, marked as running until it is
    /// finished; nil when none is due.
    mutating func targetedTicket(
        for host: String,
        brands: Set<ProbeBrand>,
        at now: ContinuousClock.Instant
    ) -> ProbeTicket? {
        let due = brands.filter { brand in
            guard let record = records[Key(host: host, brand: brand)] else { return true }
            return !record.isTargeted && !isRecent(record.targetedAnswered, at: now)
        }
        guard !due.isEmpty else { return nil }
        for brand in due {
            records[Key(host: host, brand: brand), default: Record()].isTargeted = true
        }
        return ProbeTicket(host: host, brands: due, isTargeted: true, generation: generation)
    }

    /// Records the end of `ticket`'s probe: `answered` are the brands whose endpoint answered.
    /// Ignored when the ledger was cleared after the ticket was issued.
    mutating func finish(_ ticket: ProbeTicket, answered: Set<ProbeBrand>, at now: ContinuousClock.Instant) {
        guard ticket.generation == generation else { return }
        for brand in ticket.brands {
            let key = Key(host: ticket.host, brand: brand)
            var record = records[key] ?? Record()
            if ticket.isTargeted {
                record.isTargeted = false
            }
            if answered.contains(brand) {
                record.answered = now
                if ticket.isTargeted {
                    record.targetedAnswered = now
                }
            }
            records[key] = record
        }
    }

    /// Forgets everything (a new network): every host is due again at once.
    mutating func forget() {
        records.removeAll()
        generation += 1
    }

    private func isRecent(_ instant: ContinuousClock.Instant?, at now: ContinuousClock.Instant) -> Bool {
        guard let instant else { return false }
        return now - instant < reprobeInterval
    }
}

/// How long a scan has been running, without the time the app spent suspended: iOS stops a
/// background app, but the clocks run on. A gap between two ticks longer than `longestGap` is a
/// suspension, and counts as `longestGap`.
struct RunningTime {
    let longestGap: Duration
    private var accumulated: Duration = .zero
    private var lastTick: ContinuousClock.Instant

    init(startingAt start: ContinuousClock.Instant, longestGap: Duration) {
        lastTick = start
        self.longestGap = longestGap
    }

    /// The running time at `now`.
    func elapsed(at now: ContinuousClock.Instant) -> Duration {
        accumulated + min(max(now - lastTick, .zero), longestGap)
    }

    /// Adds the time up to `now`. Returns true when the gap since the last tick was a suspension.
    mutating func tick(at now: ContinuousClock.Instant) -> Bool {
        let gap = max(now - lastTick, .zero)
        accumulated += min(gap, longestGap)
        lastTick = now
        return gap > longestGap
    }
}
