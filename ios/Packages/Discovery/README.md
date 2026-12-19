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
  round whose multicast fails, it sends unicast M-SEARCH to the known TVs and to the hosts that answered
  anything so far. Every search goes out twice, 150 ms apart, because TVs skip searches now and then.
- **The subnet sweep** asks every host of the subnet, one after the other: the whole /24, /23 or /22, and
  for a wider mask the /22 around the phone (up to 1,021 hosts). See below.
- **Known TVs** are probed at the start and on every new network.

TVs that a strategy finds are identified over their brand's API. The scan publishes them as they come.

## The subnet sweep (issue #28)

Some TVs answer nothing but a request to their own address: a 2023 Samsung CU7100 answers no SSDP
search and no multicast mDNS question (`docs/protocols/samsung.md` §14.1). So the sweep starts with the
scan, with or without multicast, and whatever else was found.

**It asks one host every 65 ms.** The phone has to ask the whole network for an address that it does not
know yet (ARP), and a home router hands such broadcasts on slowly: about 22 per second in one home. When
more arrive, they pile up in the router, and it drops some. A TV whose request got lost looks like an
empty address. So the number of silent addresses per second counts, not the number of connections.

Each host gets one look:

- One TCP connection to the first port of every brand, all at the same time, for 850 ms. Together they
  cost one broadcast. After 1 s TCP would send another packet, and that costs another broadcast.
- A port that opens gets its brand's probe, with 3 s for the answer. The TV is listed at once.
- A port that refuses shows that the host exists, so Samsung's and LG's second port are tried as well.
- A host that answers on one brand's port, is no TV, and stays silent on another brand's port gets a
  second look at the silent ones (3 s).

**The likely addresses come first** (`SweepPlan`): by turns the lowest ones of the phone's own /24, where
many routers start to hand out addresses, and the ones nearest to the phone's own. A sweep asks:

1. The 64 likeliest hosts: within about 4 s.
2. The others, by turns with the likely ones once more. An answer that came too late for the first look is
   there for the second one. By now, about 21 s after the start, a whole /24 has been asked.
3. Everybody again, in another order every time, so that no host is always the unlucky one: until about
   37 s on a /24.

The brand probes:

- Samsung: `GET /api/v2/` on 8001, or on 8002 over TLS when 8001 refuses.
- LG: wss 3001, or ws 3000 when 3001 refuses.
- Roku: `GET /query/device-info` on 8060.
- Android TV: TCP 6466.

A new network, a return from a suspension, and iOS letting the app into the local network cut a
running sweep short and start a new one.

What iOS does with an address that nobody answers for (xnu, `bsd/netinet/in_arp.c`) sets the other limits:

- It asks once in every second in which something is sent there, five times at most. Then every connection
  to it fails at once for 20 s. Silent addresses are forgotten after a few minutes, not with the app.
- It holds back the packets for such addresses, 1,024 in all, for up to 14 s. Each look sends four, so the
  interval must stay above 55 ms, whatever the router can do.
- A late answer is not lost: iOS keeps the address for 20 minutes, and the next look gets through.

`HomeRouterTests` plays a router with these numbers. The sweep of build 11 asked for every address up to
four times within 5 s, and never found the 63rd host there.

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
  are probed again. Where no check can tell, the first answer or Bonjour service starts them again, once,
  if sending a search or every connection to a host failed before it. Silence starts nothing again.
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
| Sweep pace (`sweepHostInterval`) | one host every 65 ms |
| A look at a host (`sweepConnectTimeout`) | 850 ms for each connection |
| The same host again in a sweep (`sweepRepeatInterval`) | after 2 s at the earliest, which counts on small subnets |
| Targeted probe: a hint, an open port, a second look, a known TV (`targetedProbeTimeout`) | 3 s |
| Hold-back (`reprobeInterval`) | a host and brand that answered is not swept again for 15 s |
| Connection check (`connectionCheckTimeout`) | 400 ms; every 3 s until something answers, every 250 ms while blocked |
| Denied (`blockedAfter`) | once no connection check got out for 1 s |
| Start over | a new network, iOS letting the app into the local network, a return from a suspension: a search round and a sweep run at once, and both schedules start over |

After the active search the scan goes on at the last pace (searches every 45 s or 20 s, sweeps every
90 s) until the consumer stops it. Onboarding owns the list's 5-minute window of foreground time and
stops the scan while the app is in the background.

## Load

- A sweep holds one connection per brand to about 14 silent hosts at a time, and to 32 hosts at most (128
  connections). iOS lets an app have 256 files and sockets open. Targeted probes have their own limit (16
  jobs, up to 64 connections), so a sweep never holds back a hint.
- On a /24 a sweep takes about 38 s. In the first 5 minutes sweeps then start at about 0, 76, 152 and 228 s.
- On a /23 a sweep takes about 71 s, and everybody has been asked after 37 s. On a /22 that is 138 s and
  71 s, and the rest rule leaves two sweeps in the first 5 minutes.
- A unicast search round sends every search target (4) twice to the known TVs and the hosts that answered,
  up to 254 of them: a few dozen small datagrams in most homes.

## Why 3 s

The 2023 CU7100 answers `GET /api/v2/` within 30 ms, but not every set is that quick: references wait
1.5 s (homebridge), 3 s (samsung-tv-control) and 5 s (Home Assistant). Details:
`docs/protocols/samsung.md` §2.

## Tests

`swift test --package-path ios/Packages/Discovery` runs on Linux in CI. `macos-packages.yml` also runs
the Network.framework code and `SamsungMockDiscoveryTests` against `tools/mock-tvs/samsung`
(`TELEMOTE_INTEGRATION=1`). No test can take local network access away: the fakes play a block, and only
an iPhone shows the real one.
