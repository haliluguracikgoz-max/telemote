/// The TVs that announce themselves during a scan, and since when.
struct AnnouncedTVs: Sendable {
    /// A TV that announces itself.
    struct Announcer: Hashable, Sendable {
        let uuid: String
        let host: String
        /// Since when it has announced itself without a longer break.
        var since: ContinuousClock.Instant
        var lastHeard: ContinuousClock.Instant

        /// Not heard for longer than `lifetime`.
        func isGone(after lifetime: Duration, at now: ContinuousClock.Instant) -> Bool {
            now - lastHeard > lifetime
        }
    }

    /// More than any home has. A device that invents TVs fills no memory.
    static let maximumCount = 32

    /// A TV that was not heard for this long is gone.
    let lifetime: Duration
    /// Every address where a TV announced itself so far. It may be back there after a restart.
    private(set) var hosts: Set<String> = []
    /// In the order they were first heard.
    private var tvs: [Announcer] = []

    init(lifetime: Duration) {
        self.lifetime = lifetime
    }

    mutating func hear(_ announcement: SamsungAnnouncement, at now: ContinuousClock.Instant) {
        let lifetime = self.lifetime
        tvs.removeAll { $0.isGone(after: lifetime, at: now) }
        let index = tvs.firstIndex { $0.uuid == announcement.uuid }
        if let index, tvs[index].host == announcement.host {
            if announcement.isGoodbye {
                tvs.remove(at: index)
            } else {
                tvs[index].lastHeard = now
            }
            return
        }
        guard !announcement.isGoodbye else { return }
        if let index {
            tvs.remove(at: index)  // it has a new address
        }
        guard tvs.count < Self.maximumCount else { return }
        tvs.append(Announcer(uuid: announcement.uuid, host: announcement.host, since: now, lastHeard: now))
        if hosts.count < Self.maximumCount {
            hosts.insert(announcement.host)
        }
    }

    /// Counts the time of every TV from `now`.
    mutating func startOver(at now: ContinuousClock.Instant) {
        for index in tvs.indices {
            tvs[index].since = now
        }
    }

    /// The TVs that still announce themselves, and have done so for at least `duration`.
    func present(for duration: Duration, at now: ContinuousClock.Instant) -> [Announcer] {
        tvs.filter { !$0.isGone(after: lifetime, at: now) && now - $0.since >= duration }
    }
}
