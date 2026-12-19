import Foundation

/// Stand-in on a verify branch (never for main): lets the screens that use the check compile early.
public enum ReachabilityProblem: Hashable, Sendable {
    case noNetwork
    case localNetworkDenied
    case otherNetwork(deviceAddress: String)
}

extension DiscoveryService {
    public func reachabilityProblem(host: String) async -> ReachabilityProblem? {
        nil
    }
}
