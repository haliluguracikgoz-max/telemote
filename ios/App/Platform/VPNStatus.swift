import CFNetwork
import Foundation

/// Whether a VPN is on, for the troubleshooting center's VPN check: a VPN's tunnel shows among the
/// network interfaces that have proxy settings of their own. Nothing is stored or sent.
enum VPNStatus {
    /// Interface name prefixes of VPN tunnels (IKEv2 and WireGuard use utun or ipsec).
    static let tunnelPrefixes = ["utun", "ipsec", "ppp", "tap", "tun"]

    static func isActive() -> Bool {
        guard let settings = CFNetworkCopySystemProxySettings()?.takeRetainedValue() as? [String: Any],
            let scoped = settings["__SCOPED__"] as? [String: Any]
        else { return false }
        return containsTunnel(Array(scoped.keys))
    }

    /// True when one of `interfaces` is a VPN tunnel.
    static func containsTunnel(_ interfaces: [String]) -> Bool {
        interfaces.contains { name in tunnelPrefixes.contains { name.hasPrefix($0) } }
    }
}
