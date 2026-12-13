import Foundation

/// The local network permission flow (spec §5): the explainer comes first, starting discovery
/// triggers the iOS prompt, a refusal shows the recovery screen, and coming back from Settings (or
/// "Check again") restarts discovery to check again.
public struct LocalNetworkPermission: Hashable, Sendable {
    public enum Status: Hashable, Sendable {
        /// No scan has run yet, so iOS has not answered.
        case unknown
        /// A scan runs and iOS has not refused it; its prompt may be on screen.
        case requested
        /// A device answered, or discovery reported access.
        case granted
        /// iOS refused access: the recovery screen shows.
        case denied
        /// The user left for Settings from the recovery screen.
        case inSettings
        /// Checking again after Settings or "Check again".
        case rechecking
    }

    public enum Event: Hashable, Sendable {
        case scanStarted
        case accessReported(LocalNetworkAccess)
        case devicesFound
        case openSettingsTapped
        case appBecameActive
        case checkAgainTapped
        /// A re-check scan ran for `DiscoveryTimings.recheckGrace` without a refusal.
        case recheckGracePassed
    }

    public private(set) var status: Status

    public init(status: Status = .unknown) {
        self.status = status
    }

    /// True while the recovery screen shows, including during a re-check.
    public var isBlocking: Bool {
        switch status {
        case .denied, .inSettings, .rechecking:
            true
        case .unknown, .requested, .granted:
            false
        }
    }

    /// Applies `event`. Returns true when discovery must restart to check access again.
    @discardableResult
    public mutating func handle(_ event: Event) -> Bool {
        switch event {
        case .scanStarted:
            if status == .unknown {
                status = .requested
            }
            return false
        case .accessReported(.granted), .devicesFound:
            status = .granted
            return false
        case .accessReported(.denied):
            // A late refusal while the user is in Settings must not hide that they went there.
            if status != .inSettings {
                status = .denied
            }
            return false
        case .accessReported(.undetermined):
            return false
        case .openSettingsTapped:
            if isBlocking {
                status = .inSettings
            }
            return false
        case .appBecameActive, .checkAgainTapped:
            guard status == .denied || status == .inSettings else { return false }
            status = .rechecking
            return true
        case .recheckGracePassed:
            if status == .rechecking {
                status = .requested
            }
            return false
        }
    }
}
