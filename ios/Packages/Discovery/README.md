# Discovery

Finds TVs on the local network and identifies a TV at a typed address (spec §5). Entry point:
`DiscoveryService`. Its defaults live in `DiscoveryService.Configuration`; this page records them, so
change both together.

## How a scan finds a TV

Each `discover(knownDevices:)` call runs its own scan with these strategies side by side:

- **Bonjour** browses `BonjourServiceType.all` (`_androidtvremote2._tcp`, `_samsungmsf._tcp`,
  `_airplay._tcp`, `_googlecast._tcp`) for the whole scan. A service that fails to resolve is tried
  3 times. A TV's AirPlay TXT `manufacturer` (for example samsung) points the probe at that brand.
- **SSDP** sends multicast M-SEARCH while the multicast entitlement works. Without it, it sends
  unicast M-SEARCH to the known TVs and the nearest 254 hosts. Every search goes out twice, 150 ms
  apart, because TVs skip searches now and then.
- **The subnet sweep** probes every host of the subnet, nearest first: the whole /24, /23 or /22, and
  for a wider mask the /22 around the phone (up to 1,021 hosts). It probes 16 hosts at once. Each host
  gets every brand's probe at once:
  - Samsung: `GET /api/v2/` on 8001, or on 8002 over TLS when 8001 refuses.
  - LG: wss 3001, or ws 3000 when 3001 refuses.
  - Roku: `GET /query/device-info` on 8060.
  - Android TV: TCP 6466.
- **Known TVs** are probed at the start and on every new network.
- **A second look:** sometimes a host answers or refuses one brand's port, is not identified as a TV,
  and stays silent on another brand's port. Only then does it get one longer probe of the silent
  ones. A TV can be slow to answer.

TVs that a strategy finds are identified over their brand's API. The scan publishes them as they come.

## Timings (issue #28)

| What | Default |
| --- | --- |
| Active search (`DiscoverySnapshot.isSearching`) | the first 5 minutes of running time; time suspended in the background does not count |
| Bonjour | continuously |
| SSDP search rounds (`searchSchedule`) | start at 0, 10, 30 and 60 s, then every 45 s (unicast) or every 20 s (multicast) |
| Sweeps (`sweepSchedule`) | after a 0.8 s head start (6 s with multicast): start at 0, 20, 45 and 90 s, then every 90 s |
| Sweep rest | a sweep never starts sooner after the last one ended than that one took |
| Sweep probe (`probeTimeout`) | 2.5 s per host, 16 hosts at once |
| Targeted probe: a hint, a second look, a known TV | 3 s |
| Hold-back | a host and brand that answered is not swept again for 60 s; a silent host waits for the next sweep |
| Start over | a new network, the first answer after local network access is granted, a return from a suspension: a search round and a sweep run at once (on a new network the sweep after its head start), and both schedules start over |

After the active search the scan goes on at the last pace (searches every 45 s or 20 s, sweeps every
90 s) until the consumer stops it. Onboarding owns the list's 5-minute window of foreground time and
stops the scan while the app is in the background.

## Load

- A sweep keeps at most 16 hosts in flight, with 4 to 6 connections each. A silent host holds its
  slot for the 2.5 s timeout plus a 200 ms margin.
- On a /24 of silent addresses a sweep takes up to about 45 s. In the first 5 minutes sweeps then
  start at about 0, 85, 170 and 260 s.
- On a /22 a sweep takes up to about 3 minutes. The rest rule then leaves one full sweep in the first
  5 minutes.
- A unicast search round sends every search target (4) to up to 254 hosts and the known TVs, twice.
  That is about 2,000 small datagrams, in bursts of 64 with 10 ms between them.

## Why 2.5 s

A 2023 Samsung (CU7100) answered `GET /api/v2/` within about 2 s on every connection.
References wait 1.5 s (homebridge), 3 s (samsung-tv-control) and 5 s (Home Assistant).
Details: `docs/protocols/samsung.md` §2.

## Tests

`swift test --package-path ios/Packages/Discovery` runs on Linux in CI. `macos-packages.yml` also runs
the Network.framework code and `SamsungMockDiscoveryTests` against `tools/mock-tvs/samsung`
(`TELEMOTE_INTEGRATION=1`).
