import Foundation

/// What the scan knows about local network access, and what runs again once connections get out
/// (issue #28).
extension ScanSession {
    var access: DiscoverySnapshot.Access {
        accessTracker.access
    }

    /// Tries a connection to the nearest host until something answers: at the start, on a new
    /// network and every `connectionCheckInterval`, or every `blockedCheckInterval` while iOS seems
    /// to block the app or a check tells nothing. Searches and sweeps go on meanwhile: a wrong
    /// "blocked" never hides a TV.
    func watchAccess() async {
        while !Task.isCancelled, access != .granted {
            let subnet = subnetKey
            var result: ConnectionCheckResult?
            if let host = subnetHosts.first {
                let checked = await dependencies.connectionChecker.check(
                    host: host,
                    port: UInt16(clamping: configuration.ports.first(of: .samsung)),
                    timeout: configuration.connectionCheckTimeout
                )
                guard !Task.isCancelled else { return }
                record(checked)
                result = checked
            }
            guard subnet == subnetKey else { continue }
            if accessTracker.isBlocked || result == .unknown {
                await pause(configuration.blockedCheckInterval)
            } else {
                await pause(configuration.connectionCheckInterval) { self.accessTracker.isBlocked }
            }
        }
    }

    private func record(_ result: ConnectionCheckResult) {
        if accessTracker.record(result, at: .now) {
            startOver()
        } else if result == .answered {
            noteSignOfAccess()
        }
        publish()
    }

    /// `host` answered. `fromSearch`: a search round got the answer. A host behind the router says
    /// nothing about local network access: iOS does not block the way there.
    func noteAnswer(from host: String, fromSearch: Bool = false) {
        if answeringHosts.count < configuration.maximumSearchHosts {
            answeringHosts.insert(host)
        }
        guard access != .granted else { return }
        let interfaces = dependencies.interfaces.currentInterfaces()
        guard SubnetPlanner.isOnSubnet(IPv4Host(host), of: interfaces) else { return }
        if accessTracker.hostAnswered() {
            startOver()
        } else {
            noteSignOfAccess(fromSearch: fromSearch)
        }
    }

    func noteBonjourService() {
        accessTracker.serviceFound()
        noteSignOfAccess()
        publish()
    }

    func noteRefusedBrowse() {
        accessTracker.browseRefused()
        publish()
    }

    /// The first sign that iOS lets the app in: an answer or a Bonjour service. While iOS asks the
    /// user for local network access, every local packet fails, and a connection check may not tell.
    /// So a search round and a sweep that failed before that sign run again at once, except a search
    /// round when the sign came from one (`fromSearch`): that round got through.
    private func noteSignOfAccess(fromSearch: Bool = false) {
        guard !hasSignOfAccess else { return }
        hasSignOfAccess = true
        if hasSearchedWithoutAccess, !fromSearch {
            isSearchRoundRequested = true
        }
        if hasSweptWithoutAccess {
            isSweepRequested = true
        }
    }

    /// Connections get out after iOS blocked them: everything that failed meanwhile runs again, and
    /// the TVs that announce themselves get their time to answer from now on.
    private func startOver() {
        hasSignOfAccess = true
        isSearchRoundRequested = true
        isSweepRequested = true
        announcedTVs.startOver(at: .now)
        probeKnownDevices()
    }
}
