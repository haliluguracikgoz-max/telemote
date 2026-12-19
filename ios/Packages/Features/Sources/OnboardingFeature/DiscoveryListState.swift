import Foundation
import RemoteCore

/// What the discovery screen shows.
public enum DiscoveryPhase: Hashable, Sendable {
    /// Not scanning yet.
    case idle
    /// Scanning; nothing found yet.
    case searching
    /// Still nothing after `DiscoveryTimings.slowAfter`: manual entry and help move up. The search
    /// goes on.
    case slow
    /// Nothing within the search window (`DiscoveryTimings.emptyAfter`), or the scan ended without
    /// a TV.
    case empty
    /// At least one supported TV is listed; scanning may go on.
    case found
    /// No TV is listed, but one is on the network and does not respond: the steps to restart it. They
    /// stay while it restarts, and the search goes on.
    case notResponding
    /// iOS refused local network access: the recovery screen.
    case permissionDenied
    /// No local network (Wi-Fi is off or not joined).
    case noNetwork
}

/// Inputs of the discovery state machine.
public enum DiscoveryEvent: Hashable, Sendable {
    /// A scan starts a new search window. `clearsList` is true when the user asked to search again.
    case scanStarted(clearsList: Bool)
    /// The app came back during a search: the scan starts again, and the search window goes on.
    case scanResumed
    case received(DiscoveryUpdate)
    case slowThresholdPassed
    /// The search window ended without a TV.
    case emptyThresholdPassed
    /// The scanner ended on its own.
    case scanFinished
    /// The screen went away, so scanning stopped.
    case scanStopped
    /// iOS's prompt or Control Center is up, or the app is on its way to the background.
    case appBecameInactive
    /// The app went to the background.
    case appWentToBackground
    case openSettingsTapped
    case appBecameActive
    /// The app has been active for `DiscoveryTimings.activationGrace`.
    case activationGracePassed
    case checkAgainTapped
    case recheckGracePassed
    /// A TV that does not respond was silent for `DiscoveryTimings.restartGrace`.
    case restartGracePassed(UnresponsiveTV.ID)
}

/// Work the state machine asks its owner to do.
public enum DiscoveryEffect: Hashable, Sendable {
    /// Start a new search (to check local network access again, or after a search ended).
    case restartScan
    /// Stop the scan while the app is in the background; the search window waits.
    case pauseScan
    /// Scan again, and let the search window go on.
    case resumeScan
}

/// The discovery list as a value: everything the screen shows, changed only by `apply(_:)`, so
/// it is tested without timers or tasks.
public struct DiscoveryListState: Hashable, Sendable {
    public enum ScanStatus: Hashable, Sendable {
        case idle
        /// Searching, within the search window.
        case scanning
        /// The app is in the background: the scan is stopped, and the search window waits.
        case paused
        /// The search is over: its window ended, or the scanner stopped. A scan may still watch,
        /// so TVs can still appear.
        case finished
    }

    /// How far the current search has gone, in foreground time.
    public enum WaitStage: Int, Comparable, Hashable, Sendable {
        case brief
        case slow
        case long

        public static func < (lhs: WaitStage, rhs: WaitStage) -> Bool {
            lhs.rawValue < rhs.rawValue
        }
    }

    /// Protocols this build can control. Other TVs are counted, not listed.
    public let supportedProtocols: Set<TVProtocol>
    /// Supported TVs, in the order they were first found.
    public private(set) var tvs: [DiscoveredTV] = []
    /// TVs found that this build cannot control: protocols it does not control (DLNA renderers are
    /// not counted: they are not TVs to remote-control) and TVs discovery reports as unsupported.
    public var unsupportedCount: Int { unsupportedProtocolCount + reportedUnsupportedCount }
    public private(set) var status = ScanStatus.idle
    public private(set) var waitStage = WaitStage.brief
    public private(set) var permission = LocalNetworkPermission()
    public private(set) var isNetworkAvailable = true
    /// The list still shows TVs from an earlier scan; they stay until this scan reports TVs, so
    /// the list does not flash empty when scanning restarts.
    public private(set) var isListFromEarlierScan = false
    /// Supported TVs that are on the network but do not respond, in the order they were first
    /// reported. A TV stays while it restarts, and is never in `tvs` at the same time.
    public var unresponsiveTVs: [UnresponsiveTV] { unresponsive.tvs }
    /// Those of them that fell silent: `restartGracePassed` ends their wait.
    var silentTVIDs: Set<UnresponsiveTV.ID> { unresponsive.silentIDs }
    private var unresponsive = UnresponsiveTVList()
    private var unsupportedProtocolCount = 0
    private var reportedUnsupportedCount = 0

    public init(supportedProtocols: Set<TVProtocol>) {
        self.supportedProtocols = supportedProtocols.subtracting([.demo, .dlna])
    }

    public var phase: DiscoveryPhase {
        if permission.isBlocking {
            return .permissionDenied
        }
        if !isNetworkAvailable {
            return .noNetwork
        }
        if !tvs.isEmpty {
            return .found
        }
        if !unresponsiveTVs.isEmpty {
            return .notResponding
        }
        switch status {
        case .idle:
            return .idle
        case .finished:
            return .empty
        case .scanning, .paused:
            switch waitStage {
            case .brief:
                return .searching
            case .slow:
                return .slow
            case .long:
                return .empty
            }
        }
    }

    @discardableResult
    public mutating func apply(_ event: DiscoveryEvent) -> DiscoveryEffect? {
        switch event {
        case .scanStarted(let clearsList):
            startScan(clearingList: clearsList)
        case .scanResumed:
            resumeScan()
        case .received(let update):
            receive(update)
        case .slowThresholdPassed:
            waitStage = max(waitStage, .slow)
        case .emptyThresholdPassed:
            waitStage = .long
            status = .finished
            dropEarlierScanList()
        case .scanFinished:
            status = .finished
            unresponsive.report([])
            dropEarlierScanList()
        case .scanStopped:
            status = .idle
            unresponsive.report([])
        case .appBecameInactive:
            permission.handle(.appBecameInactive)
        case .appWentToBackground:
            permission.handle(.appBecameInactive)
            unresponsive.report([])
            return pauseForBackground()
        case .openSettingsTapped:
            permission.handle(.openSettingsTapped)
        case .appBecameActive:
            return becomeActive()
        case .activationGracePassed:
            permission.handle(.activationGracePassed)
        case .checkAgainTapped:
            if permission.handle(.checkAgainTapped) {
                return .restartScan
            }
        case .recheckGracePassed:
            permission.handle(.recheckGracePassed)
        case .restartGracePassed(let id):
            unresponsive.forgetSilent(id)
        }
        return nil
    }

    private mutating func startScan(clearingList: Bool) {
        status = .scanning
        waitStage = .brief
        if clearingList {
            tvs = []
            unresponsive = UnresponsiveTVList()
            unsupportedProtocolCount = 0
            reportedUnsupportedCount = 0
        }
        isListFromEarlierScan = !tvs.isEmpty
        unresponsive.report([])
        permission.handle(.scanStarted)
    }

    /// The wait stage stays: the search window goes on from where it stopped.
    private mutating func resumeScan() {
        status = .scanning
        isListFromEarlierScan = !tvs.isEmpty
        unresponsive.report([])
        permission.handle(.scanStarted)
    }

    /// A search in progress waits for the app to come back. Once a search is over, nothing waits.
    private mutating func pauseForBackground() -> DiscoveryEffect? {
        guard status == .scanning else { return nil }
        status = .paused
        return .pauseScan
    }

    /// Back from Settings, access is checked again. A search that is over starts again, and one
    /// that waited in the background goes on.
    private mutating func becomeActive() -> DiscoveryEffect? {
        if permission.handle(.appBecameActive) || status == .finished {
            return .restartScan
        }
        if status == .paused {
            return .resumeScan
        }
        return nil
    }

    private mutating func receive(_ update: DiscoveryUpdate) {
        switch update {
        case .devices(let devices):
            receive(devices)
        case .unsupported(let devices):
            receiveUnsupported(devices)
        case .unresponsive(let reported):
            receiveUnresponsive(reported)
        case .access(let access):
            permission.handle(.accessReported(access))
        case .network(let isAvailable):
            isNetworkAvailable = isAvailable
        case .searchFinished:
            // The search window decides when the search is over: it waits while the app is in the
            // background, and the scanner's own search does not.
            break
        }
    }

    /// A listed TV says nothing about local network access: Bonjour alone can list one while iOS
    /// blocks the app's connections, and then no connection to it would work. Only
    /// `.access(.granted)` counts, which comes when something answered.
    private mutating func receive(_ devices: [TVDevice]) {
        let usable = devices.filter { $0.tvProtocol != .demo && !$0.host.isEmpty }
        let candidates = DiscoveryMerge.deduplicated(usable, supported: supportedProtocols)
        let supported = candidates.filter { supportedProtocols.contains($0.tvProtocol) }
        unsupportedProtocolCount = candidates.count { device in
            !supportedProtocols.contains(device.tvProtocol) && device.tvProtocol != .dlna
        }
        if supported.isEmpty, isListFromEarlierScan {
            return
        }
        tvs = DiscoveryMerge.rows(for: supported, keeping: tvs)
        isListFromEarlierScan = false
        forgetUnresponsive(supported)
    }

    private mutating func receiveUnsupported(_ devices: [TVDevice]) {
        let usable = devices.filter { $0.tvProtocol != .demo && !$0.host.isEmpty }
        reportedUnsupportedCount = DiscoveryMerge.deduplicated(usable, supported: []).count
        forgetUnresponsive(usable)
    }

    /// The report wins over a row left from an earlier scan: that TV does not respond now. A TV that
    /// answered in this scan stays a row: connecting to it says what is wrong, if anything still is.
    private mutating func receiveUnresponsive(_ reported: [UnresponsiveTV]) {
        var reported = reported.filter { supportedProtocols.contains($0.tvProtocol) && !$0.host.isEmpty }
        if isListFromEarlierScan {
            tvs.removeAll { row in reported.contains { $0.isSameTV(as: row.device) } }
            isListFromEarlierScan = !tvs.isEmpty
        } else {
            reported.removeAll { tv in tvs.contains { tv.isSameTV(as: $0.device) } }
        }
        unresponsive.report(reported)
    }

    /// These TVs answered: they need no restart any more.
    private mutating func forgetUnresponsive(_ answered: [TVDevice]) {
        unresponsive.removeAll { tv in answered.contains { tv.isSameTV(as: $0) } }
    }

    private mutating func dropEarlierScanList() {
        guard isListFromEarlierScan else { return }
        tvs = []
        isListFromEarlierScan = false
    }
}

/// De-duplication of discovery results. The Discovery package already merges what it finds;
/// this second pass keeps the list correct even when two strategies report the same TV.
enum DiscoveryMerge {
    /// One device per physical TV. Devices with the same id, a shared hardware id, the same MAC
    /// address or (without MACs) the same address are merged; the best protocol wins: a supported
    /// one first, then the order of `TVProtocol.allCases`.
    static func deduplicated(_ devices: [TVDevice], supported: Set<TVProtocol>) -> [TVDevice] {
        var result: [TVDevice] = []
        for device in devices {
            if let index = result.firstIndex(where: { isSameTV($0, device) }) {
                result[index] = merged(result[index], device, supported: supported)
            } else {
                result.append(device)
            }
        }
        return result
    }

    /// Rows for `devices` that keep the identity and place of the rows already shown for the same
    /// TVs, so the list never jumps; new TVs go to the end.
    static func rows(for devices: [TVDevice], keeping current: [DiscoveredTV]) -> [DiscoveredTV] {
        var remaining = devices
        var rows: [DiscoveredTV] = []
        for row in current {
            guard let index = remaining.firstIndex(where: { isSameTV($0, row.device) }) else { continue }
            var device = remaining.remove(at: index)
            device.id = row.id
            rows.append(DiscoveredTV(device))
        }
        rows += remaining.map { DiscoveredTV($0) }
        return rows
    }

    static func isSameTV(_ lhs: TVDevice, _ rhs: TVDevice) -> Bool {
        if lhs.id == rhs.id || !lhs.hardwareIDs.isDisjoint(with: rhs.hardwareIDs) {
            return true
        }
        if let left = lhs.macAddress, let right = rhs.macAddress {
            return left == right
        }
        return isSameHost(lhs.host, rhs.host)
    }

    static func isSameHost(_ lhs: String, _ rhs: String) -> Bool {
        hostKey(lhs) == hostKey(rhs)
    }

    static func merged(_ lhs: TVDevice, _ rhs: TVDevice, supported: Set<TVProtocol>) -> TVDevice {
        let keepsLeft = rank(lhs.tvProtocol, supported: supported) <= rank(rhs.tvProtocol, supported: supported)
        var best = keepsLeft ? lhs : rhs
        let other = keepsLeft ? rhs : lhs
        best.manufacturer = best.manufacturer ?? other.manufacturer
        best.model = best.model ?? other.model
        best.macAddress = best.macAddress ?? other.macAddress
        best.hardwareIDs.formUnion(other.hardwareIDs)
        if best.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            best.name = other.name
        }
        return best
    }

    /// Lower is better.
    static func rank(_ tvProtocol: TVProtocol, supported: Set<TVProtocol>) -> Int {
        let all = TVProtocol.allCases
        let order = all.firstIndex(of: tvProtocol) ?? all.count
        return supported.contains(tvProtocol) ? order : order + all.count
    }

    private static func hostKey(_ host: String) -> String {
        host.trimmingCharacters(in: CharacterSet(charactersIn: "[] ")).lowercased()
    }
}
