import Foundation

/// The local network permission flow (spec §5): the explainer comes first, starting discovery
/// triggers the iOS prompt, a refusal shows the recovery screen, and coming back from Settings (or
/// "Check again") restarts discovery to check again. So does any scan that starts while the
/// recovery screen shows.
///
/// While iOS's own prompt is up, the app is not active and its connections are already blocked, so
/// discovery reports a refusal before the user has answered (#28). A refusal that arrives then is
/// held: it opens the recovery screen only when it is still the latest answer
/// `DiscoveryTimings.activationGrace` after the app became active. So Allow leads straight back to
/// the search, and Don't Allow to the recovery screen.
public struct LocalNetworkPermission: Hashable, Sendable {
    public enum Status: Hashable, Sendable {
        /// No scan has run yet, so iOS has not answered.
        case unknown
        /// A scan runs and no refusal counts: iOS's prompt may be on screen, or connections get out
        /// and nothing has answered yet.
        case requested
        /// Something on the local network answered.
        case granted
        /// iOS refused access: the recovery screen shows.
        case denied
        /// The user left for Settings from the recovery screen.
        case inSettings
        /// Checking again, with the recovery screen still on.
        case rechecking
    }

    public enum Event: Hashable, Sendable {
        case scanStarted
        case accessReported(LocalNetworkAccess)
        case openSettingsTapped
        /// iOS's prompt or Control Center is up, or the app is on its way to the background.
        case appBecameInactive
        case appBecameActive
        /// The app has been active for `DiscoveryTimings.activationGrace`.
        case activationGracePassed
        case checkAgainTapped
        /// A re-check scan ran for `DiscoveryTimings.recheckGrace` without a refusal.
        case recheckGracePassed
    }

    public private(set) var status: Status
    /// What the running scan reported last; nil until its first answer.
    private(set) var latestAnswer: LocalNetworkAccess?
    /// True while the app is not active and until `activationGracePassed`: a refusal does not open
    /// the recovery screen yet.
    private(set) var isHoldingRefusals = false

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
            latestAnswer = nil
            switch status {
            case .unknown:
                status = .requested
            case .denied, .inSettings:
                // An earlier scan was refused, for example before the screen went away.
                status = .rechecking
            case .requested, .granted, .rechecking:
                break
            }
        case .accessReported(let answer):
            receive(answer)
        case .openSettingsTapped:
            if isBlocking {
                status = .inSettings
            }
        case .appBecameInactive:
            isHoldingRefusals = true
        case .activationGracePassed:
            isHoldingRefusals = false
            if latestAnswer == .denied {
                refuse()
            }
        case .appBecameActive, .checkAgainTapped:
            guard status == .denied || status == .inSettings else { return false }
            status = .rechecking
            latestAnswer = nil
            return true
        case .recheckGracePassed:
            if status == .rechecking {
                status = .requested
            }
        }
        return false
    }

    private mutating func receive(_ answer: LocalNetworkAccess) {
        let previous = latestAnswer
        latestAnswer = answer
        switch answer {
        case .granted:
            status = .granted
        case .denied:
            // On the recovery screen a refusal counts at once: there is no other screen to flash.
            if isBlocking || !isHoldingRefusals {
                refuse()
            }
        case .undetermined:
            // Connections get out again. The .undetermined that every scan starts with says nothing.
            if isBlocking, previous == .denied {
                status = .requested
            }
        }
    }

    /// iOS refuses access: the recovery screen shows.
    private mutating func refuse() {
        // A late refusal while the user is in Settings must not hide that they went there.
        if status != .inSettings {
            status = .denied
        }
    }
}
