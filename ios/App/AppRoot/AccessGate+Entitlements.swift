import Entitlements

extension AccessGate {
    /// The navigation gate for the access service's decision (ADR 0002): the free window and a
    /// subscription allow the app, an unknown state shows the short access check, a lock shows the
    /// hard paywall.
    init(_ state: AccessState) {
        switch state {
        case .freeWindow, .subscribed:
            self = .allowed
        case .unknown:
            self = .checking
        case .locked:
            self = .locked
        }
    }
}
