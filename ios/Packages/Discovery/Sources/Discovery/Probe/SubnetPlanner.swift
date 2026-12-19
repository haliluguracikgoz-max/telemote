import Foundation

/// Picks the local interface to scan and the hosts of its subnet.
enum SubnetPlanner {
    /// Interface name prefixes of Wi-Fi and Ethernet: `en*` on Apple platforms, `eth*`, `wl*` and
    /// `enp*` on Linux. Cellular (`pdp_ip*`), VPN (`utun*`, `ipsec*`) and peer-to-peer (`awdl*`,
    /// `llw*`) interfaces are never scanned.
    private static let localPrefixes = ["en", "eth", "wl"]

    /// The interface to scan: up, not loopback, a private IPv4 address, a Wi-Fi or Ethernet name;
    /// `en0` (Wi-Fi on iPhone) first.
    static func preferredInterface(among interfaces: [NetworkInterface]) -> NetworkInterface? {
        let candidates = interfaces.filter { interface in
            guard interface.isUp, !interface.isLoopback, let address = IPv4Host(interface.address),
                address.isLocalNetwork, IPv4Host(interface.netmask) != nil
            else { return false }
            let name = interface.name.lowercased()
            return localPrefixes.contains { name.hasPrefix($0) }
        }
        return candidates.first { $0.name == "en0" } ?? candidates.first
    }

    /// The widest subnet swept: a /22 (1,022 hosts). Most home networks are a /24, but some routers
    /// and mesh systems hand out a /23 or a /22.
    static let widestPrefixLength = 22
    private static let widestMask: UInt32 = 0xFFFF_FC00

    /// The hosts to sweep around `interface`: its subnet, narrowed to the /22 that holds its address
    /// when the subnet is larger, without the network, broadcast and own addresses, at most `limit`,
    /// nearest to the own address first.
    static func sweepHosts(around interface: NetworkInterface, limit: Int = 1_022) -> [String] {
        guard let address = IPv4Host(interface.address), let mask = IPv4Host(interface.netmask) else { return [] }
        let inverted = ~mask.value
        let isContiguous = inverted & (inverted &+ 1) == 0
        let prefixLength = isContiguous ? mask.value.nonzeroBitCount : 0
        // A /31 or /32 has no other hosts; a larger subnet than a /22 is narrowed to its /22.
        guard prefixLength <= 30 else { return [] }
        let effectiveMask: UInt32 = prefixLength >= widestPrefixLength ? mask.value : widestMask
        let network = address.value & effectiveMask
        let broadcast = network | ~effectiveMask
        var hosts: [IPv4Host] = []
        for value in (network + 1)..<broadcast where value != address.value {
            hosts.append(IPv4Host(value: value))
        }
        let ordered = hosts.sorted {
            (distance($0, address), $0.value) < (distance($1, address), $1.value)
        }
        return ordered.prefix(max(limit, 0)).map(\.description)
    }

    /// Whether `host` is on the private subnet of one of `interfaces`, so that no router is needed to
    /// reach it. Every interface counts: a TV can also use this device's own hotspot.
    static func isOnSubnet(_ host: IPv4Host?, of interfaces: [NetworkInterface]) -> Bool {
        guard let host else { return false }
        return interfaces.contains { interface in
            guard interface.isUp, let address = IPv4Host(interface.address), address.isLocalNetwork,
                let mask = IPv4Host(interface.netmask)
            else { return false }
            return address.value & mask.value == host.value & mask.value
        }
    }

    /// A key that changes when the scanned subnet changes.
    static func subnetKey(of interface: NetworkInterface) -> String {
        "\(interface.name)/\(interface.address)/\(interface.netmask)"
    }

    private static func distance(_ host: IPv4Host, _ origin: IPv4Host) -> UInt32 {
        host.value > origin.value ? host.value - origin.value : origin.value - host.value
    }
}
