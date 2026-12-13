// Discovery finds TVs on the local network (spec §5). Strategies, all running at once:
// - Bonjour (`BonjourServiceType.all`): Android TV remote services, Samsung multiscreen, and AirPlay
//   and Google Cast receivers as hints.
// - SSDP: multicast M-SEARCH only with the multicast entitlement; unicast M-SEARCH to candidate
//   hosts (known TVs and the local subnet) always.
// - Unicast probe of the brand endpoints (Samsung 8001/8002, LG 3001/3000, Roku 8060, Android TV
//   6466) on hosts that a strategy pointed at, and a bounded sweep of the local /24.
// Everything a strategy finds is merged per TV (shared hardware id, then MAC address, then address) and
// streamed as snapshots. Entry point: `DiscoveryService`.
