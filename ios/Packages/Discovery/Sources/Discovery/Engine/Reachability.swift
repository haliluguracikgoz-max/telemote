import Foundation

/// Why this device cannot reach an address on the local network.
public enum ReachabilityProblem: Hashable, Sendable {
    /// No Wi-Fi or Ethernet with a private IPv4 address.
    case noNetwork
    /// iOS lets no connection out to the local network.
    case localNetworkDenied
    /// The address is outside this device's own subnet.
    case otherNetwork(deviceAddress: String)
}

extension DiscoveryService {
    /// Why nothing answered at `host`, as far as this device can tell; nil when nothing here explains
    /// it. Ask after `identify(host:)` got no response. Takes about 1.5 s at most, and returns
    /// promptly when the calling task is cancelled.
    public func reachabilityProblem(host input: String) async -> ReachabilityProblem? {
        guard let address = try? ManualAddress(input) else { return nil }
        let target = IPv4Host(address.host)
        let interfaces = dependencies.interfaces.currentInterfaces()
        let isOnOwnSubnet = SubnetPlanner.isOnSubnet(target, of: interfaces)
        let interface = SubnetPlanner.preferredInterface(among: interfaces)
        guard isOnOwnSubnet || interface != nil else { return .noNetwork }

        // iOS blocks what goes straight to the local network. A connection to another network leaves
        // through the router, so it says nothing: the nearest host is tried instead.
        let nearest = interface.flatMap { SubnetPlanner.sweepHosts(around: $0, limit: 1).first }
        if await isBlocked(checking: isOnOwnSubnet ? address.host : nearest ?? address.host) {
            return .localNetworkDenied
        }
        guard let interface, target != nil, !isOnOwnSubnet, !Task.isCancelled else { return nil }
        return .otherNetwork(deviceAddress: interface.address)
    }

    /// Whether iOS blocks the app's connections: what a running scan found out or, when that is not
    /// known, two checks of `host` that are `blockedAfter` apart. Never once a running scan has an
    /// answer.
    private func isBlocked(checking host: String) async -> Bool {
        switch scanAccess.value {
        case .granted:
            return false
        case .denied:
            return true
        case .undetermined, nil:
            break
        }
        guard await isBlockedNow(host) else { return false }
        try? await Task.sleep(for: configuration.blockedAfter)
        guard !Task.isCancelled, await isBlockedNow(host) else { return false }
        return scanAccess.value != .granted
    }

    private func isBlockedNow(_ host: String) async -> Bool {
        let result = await dependencies.connectionChecker.check(
            host: host,
            port: UInt16(clamping: configuration.ports.first(of: .samsung)),
            timeout: configuration.connectionCheckTimeout
        )
        return result == .blocked
    }
}
