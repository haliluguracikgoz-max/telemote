import Foundation

/// Weighs the signs of local network access during a scan. iOS has no API to ask for it, and the
/// signs prove different things (issue #28):
///
/// - An answer from a host on the own subnet proves that the app's connections get out. It settles
///   the question for the rest of the scan: a claim that iOS blocks the app must never stand against
///   a TV that answers.
/// - A blocked connection check may be a moment's matter. It means denied once no check got out for
///   `blockedAfter`.
/// - A refused Bonjour browse means denied at once.
/// - A Bonjour service shows that iOS allows the browse, no more: iOS can let Bonjour in and still
///   block the app's connections.
///
/// iOS also blocks connections and refuses browses while its prompt is up, and nothing tells that
/// apart from a refusal. So denied ends as soon as connections get out.
struct AccessTracker {
    let blockedAfter: Duration

    private var hasAnswer = false
    private var isBrowseRefused = false
    /// When the current run of blocked checks started; nil once a connection gets out.
    private var blockedSince: ContinuousClock.Instant?
    private var isBlockConfirmed = false
    private var hasEndedBlock = false

    init(blockedAfter: Duration) {
        self.blockedAfter = blockedAfter
    }

    var access: DiscoverySnapshot.Access {
        if hasAnswer {
            return .granted
        }
        return isBrowseRefused || isBlockConfirmed ? .denied : .undetermined
    }

    /// True while iOS seems to keep the app from the local network, even before that counts as denied.
    var isBlocked: Bool {
        !hasAnswer && (isBrowseRefused || blockedSince != nil)
    }

    /// A host on the own subnet answered. Returns true when the scan should start over.
    mutating func hostAnswered() -> Bool {
        let startsOver = endBlock()
        hasAnswer = true
        return startsOver
    }

    /// Records a connection check. Returns true when the scan should start over.
    mutating func record(_ result: ConnectionCheckResult, at now: ContinuousClock.Instant) -> Bool {
        guard !hasAnswer else { return false }
        switch result {
        case .blocked:
            let since = blockedSince ?? now
            blockedSince = since
            isBlockConfirmed = now - since >= blockedAfter
            return false
        case .answered:
            return hostAnswered()
        case .silent:
            return endBlock()
        case .unknown:
            return false
        }
    }

    mutating func browseRefused() {
        isBrowseRefused = true
    }

    mutating func serviceFound() {
        isBrowseRefused = false
    }

    /// Connections get out. Returns true when they were blocked, so that whatever the scan sent
    /// meanwhile is lost. A block too short to count as denied returns true only once per scan:
    /// connections that get out every now and then must not cut every sweep short.
    private mutating func endBlock() -> Bool {
        guard blockedSince != nil else { return false }
        let startsOver = isBlockConfirmed || !hasEndedBlock
        blockedSince = nil
        isBlockConfirmed = false
        isBrowseRefused = false
        hasEndedBlock = true
        return startsOver
    }
}
