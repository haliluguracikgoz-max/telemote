// Discovery finds TVs on the local network (spec §5). Strategies, all running at once:
// - Bonjour (`BonjourServiceType.all`): Android TV remote services, Samsung multiscreen, and AirPlay
//   and Google Cast receivers as hints.
// - SSDP: multicast M-SEARCH with the multicast entitlement; without it, or when multicast fails,
//   unicast M-SEARCH to the known TVs and to the hosts that answered anything.
// - Announcements: what Samsung TVs tell everyone on the network, with the multicast entitlement.
// - Unicast probe of the brand endpoints (Samsung 8001/8002, LG 3001/3000, Roku 8060, Android TV
//   6466) on hosts that a strategy pointed at, and a sweep of the local subnet (up to a /22).
// Everything a strategy finds is merged per TV (shared hardware id, then MAC address, then address) and
// streamed as snapshots, with what the scan knows about local network access, and with the TVs that
// announce themselves but cannot be reached. Entry point: `DiscoveryService`.
