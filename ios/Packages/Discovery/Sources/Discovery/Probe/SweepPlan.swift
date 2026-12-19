import Foundation

/// The order in which a sweep asks the hosts of a subnet (issue #28).
///
/// A connection to an address that the phone does not know yet costs a broadcast. Home routers hand
/// broadcasts on to their Wi-Fi devices slowly, and some get lost. So a sweep asks one host after the
/// other, and its order decides how soon a TV is listed: the likely addresses come first, and nobody
/// is asked only once.
enum SweepPlan {
    /// How many hosts count as likely: they are asked again soon.
    static let likelyCount = 64

    /// The hosts of `nearest` (nearest to `ownAddress` first), the likely ones first. These are, by
    /// turns, the lowest addresses of the own /24, where many routers start to hand out addresses,
    /// and the nearest ones.
    static func likelyFirst(_ nearest: [String], around ownAddress: String) -> [String] {
        guard let own = IPv4Host(ownAddress) else { return nearest }
        let lowest = nearest.compactMap { IPv4Host($0) }.filter { $0.value >> 8 == own.value >> 8 }.sorted()
        var seen: Set<String> = []
        return byTurns(lowest.map(\.description), nearest).filter { seen.insert($0).inserted }
    }

    /// The hosts that one sweep asks, one after the other. `hosts` are in the order of `likelyFirst`.
    ///
    /// 1. The likely hosts.
    /// 2. The others, by turns with the likely ones once more: an answer that came too late for the
    ///    first connection is there for the second one.
    /// 3. Everybody again, in another order every time, so that no host is always the unlucky one.
    static func requests(for hosts: [String], using generator: inout some RandomNumberGenerator) -> [String] {
        let likely = Array(hosts.prefix(likelyCount))
        let others = Array(hosts.dropFirst(likelyCount))
        let firstPass = likely + byTurns(others, likely)
        let secondPass = likely.shuffled(using: &generator) + others.shuffled(using: &generator)
        return firstPass + secondPass
    }

    /// The hosts of both lists by turns, from `first` first, then the rest of the longer one.
    private static func byTurns(_ first: [String], _ second: [String]) -> [String] {
        var merged: [String] = []
        for index in 0..<max(first.count, second.count) {
            if index < first.count {
                merged.append(first[index])
            }
            if index < second.count {
                merged.append(second[index])
            }
        }
        return merged
    }
}
