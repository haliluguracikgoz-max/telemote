# Discovery

Finds TVs on the local network and identifies a TV at a typed address (spec §5). Entry point:
`DiscoveryService`. Its defaults live in `DiscoveryService.Configuration`; this page records them, so
change both together.

## How a scan finds a TV

Each `discover(knownDevices:)` call runs its own scan with these strategies side by side:

- **Bonjour** browses `BonjourServiceType.all` (`_androidtvremote2._tcp`, `_samsungmsf._tcp`,
  `_airplay._tcp`, `_googlecast._tcp`) for the whole scan. A service that fails to resolve is tried
  3 times. A TV's AirPlay TXT `manufacturer` (for example samsung) points the probe at that brand.
- **SSDP** sends multicast M-SEARCH when the app has the multicast entitlement. Without it, and in a
  round whose multicast fails, it sends unicast M-SEARCH to the known TVs and the nearest 254 hosts.
  Every search goes out twice, 150 ms apart, because TVs skip searches now and then.
- **The subnet sweep** looks at every host of the subnet, nearest first: the whole /24, /23 or /22, and
  for a wider mask the /22 around the phone (up to 1,021 hosts). See below.
- **Known TVs** are probed at the start and on every new network.

TVs that a strategy finds are identified over their brand's API. The scan publishes them as they come.

## The subnet sweep (issue #28)

Some TVs answer nothing but a request to their own address: a 2023 Samsung CU7100 answers no SSDP
search and no multicast mDNS question (`docs/protocols/samsung.md` §14.1). So the sweep starts with the
scan, with or without multicast, and whatever else was found. One sweep is two passes:

1. **The quick pass** finds every TV that accepts connections promptly, wherever its address is. It
   opens one TCP connection at a time to a host and waits 600 ms for it, on 128 hosts at once.
   - The first wave tries Samsung's port on every host. A host that accepts or refuses the connection
     exists, so its other ports are tried at once. A TV that refuses closed ports is therefore found
     in the first wave, whatever its brand: after at most 1.2 s on a /24.
   - The other waves try LG's, Roku's and Android TV's port on the hosts that are still silent. They
     find a TV that drops what it does not expect, and they are three more chances for a host whose
     first packet was lost. All four waves take under 5 s on a /24.
   - An open port gets its brand's probe with 3 s for the answer, and the TV is listed at once.
2. **The patient pass** gives the hosts and brands that did not answer 2.5 s each, with all brands of
   a host at once, on 32 hosts at once. A host that answers there on one brand's port, is no TV, and
   stays silent on another brand's port gets a second look at the silent ones (3 s).

The brand probes:

- Samsung: `GET /api/v2/` on 8001, or on 8002 over TLS when 8001 refuses.
- LG: wss 3001, or ws 3000 when 3001 refuses.
- Roku: `GET /query/device-info` on 8060.
- Android TV: TCP 6466.

A new network, a return from a suspension, and iOS letting the app into the local network cut a
running sweep short and start a new one.

Why this way: a silent address costs its whole timeout, and nearly all addresses of a home network are
silent. So the time to reach a TV depends on the timeout and on how many hosts are tried at once. iOS
lets an app have 256 files and sockets open, which rules out simply trying everything at once. One
connection per host covers the most addresses for that budget, and any answer to it, even a refusal,
is enough to single out the few hosts worth a full probe.

## Local network access (issue #28)

iOS has no API that tells whether the app may use the local network, and it can let Bonjour in while it
still blocks the app's connections. So a scan infers `DiscoverySnapshot.access` from what it sees
(`AccessTracker`):

| What the scan sees | `access` |
| --- | --- |
| A host on the phone's own subnet answers: a probe, a search, a description or a connection check (a refusal is an answer) | `.granted` for the rest of the scan |
| No connection check gets out for 1 s | `.denied` |
| iOS refuses the Bonjour browse | `.denied` |
| After that, a connection gets out, or a refused browse finds a service | `.undetermined` |
| A Bonjour service, otherwise | unchanged |

- **A connection check** opens one TCP connection to the nearest host and reads from `NWConnection` why it
  does not get out (`NWPath.unsatisfiedReason`). Checks run at the start, on a new network, every 3 s, and
  every 250 ms while iOS seems to block them. They end with the first answer. On Linux they tell nothing.
- **An answer from another network** proves nothing: iOS does not block the way through the router.
- **A block never stops the scan.** Searches and sweeps go on, so a wrong "blocked" cannot hide a TV, and
  one answer outweighs every check: the scan never claims a block once anything has answered.
- **Once connections get out,** a search round (multicast first) and a sweep run at once, and the known TVs
  are probed again. Where no check can tell, the first answer or Bonjour service does the same, once.
- **iOS's prompt looks like a refusal:** connections are blocked while it is up, and nothing tells the two
  apart. A scan may report `.denied` under the prompt, and leaves it within about 0.7 s after Allow.

`reachabilityProblem(host:)` says why nothing answered at a typed address, or nil when nothing on the phone
explains it. It takes about 1.5 s at most and checks in this order:

1. `.noNetwork`: no Wi-Fi or Ethernet with a private IPv4 address.
2. `.localNetworkDenied`: the running scan reports `.denied`, or two connection checks 1 s apart are blocked
   and nothing has answered the running scan.
3. `.otherNetwork(deviceAddress:)`: the address is outside the phone's own subnet.

## Timings (issue #28)

| What | Default |
| --- | --- |
| Active search (`DiscoverySnapshot.isSearching`) | the first 5 minutes of running time; time suspended in the background does not count |
| Bonjour | continuously |
| SSDP search rounds (`searchSchedule`) | start at 0, 10, 30 and 60 s, then every 45 s (unicast) or every 20 s (multicast) |
| Sweeps (`sweepSchedule`) | start at 0, 20, 45 and 90 s, then every 90 s |
| Sweep rest | a sweep never starts sooner after the last one ended than that one took |
| Quick pass (`quickConnectTimeout`) | 600 ms per connection, 128 hosts at once |
| Patient pass (`probeTimeout`) | 2.5 s per host, 32 hosts at once |
| Targeted probe: a hint, an open port, a second look, a known TV | 3 s |
| Hold-back (`reprobeInterval`) | a host and brand that answered is not swept again for 30 s; a silent host waits for the next sweep |
| Connection check (`connectionCheckTimeout`) | 400 ms; every 3 s until something answers, every 250 ms while blocked |
| Denied (`blockedAfter`) | once no connection check got out for 1 s |
| Start over | a new network, iOS letting the app into the local network, a return from a suspension: a search round and a sweep run at once, and both schedules start over |

After the active search the scan goes on at the last pace (searches every 45 s or 20 s, sweeps every
90 s) until the consumer stops it. Onboarding owns the list's 5-minute window of foreground time and
stops the scan while the app is in the background.

## Load

- A sweep holds at most 128 connections at once: one to each of 128 hosts in the quick pass, one per
  brand to each of 32 hosts in the patient pass. Targeted probes have their own limit (16 jobs, up to
  64 connections), so a sweep never holds back a hint.
- On a /24 of silent addresses the quick pass takes about 5 s and the patient pass about 22 s. In the
  first 5 minutes sweeps then start at about 0, 53, 106, 158 and 248 s.
- On a /22 the first wave takes about 5 s, the quick pass 20 s and the patient pass 90 s. The rest rule
  then leaves two sweeps in the first 5 minutes.
- A unicast search round sends every search target (4) to up to 254 hosts and the known TVs, twice.
  That is about 2,000 small datagrams, in bursts of 64 with 10 ms between them.

## Why 2.5 s

The 2023 CU7100 answers `GET /api/v2/` within 30 ms, but not every set is that quick: references wait
1.5 s (homebridge), 3 s (samsung-tv-control) and 5 s (Home Assistant). Details:
`docs/protocols/samsung.md` §2.

## Tests

`swift test --package-path ios/Packages/Discovery` runs on Linux in CI. `macos-packages.yml` also runs
the Network.framework code and `SamsungMockDiscoveryTests` against `tools/mock-tvs/samsung`
(`TELEMOTE_INTEGRATION=1`). No test can take local network access away: the fakes play a block, and only
an iPhone shows the real one.
