# Discovery (Android)

Finds TVs on the local network and identifies a TV at a typed address (spec §5). It is the port of
`ios/Packages/Discovery` (issue #35); `ios/Packages/Discovery/README.md` explains the strategies, and
this page records what differs on Android.

Entry points:

- `DiscoveryService`: `discover(knownDevices)` (a `Flow<DiscoverySnapshot>`) and `identify(host, ...)`.
- `LocalNetworkDiscovery`: the implementation. Its defaults live in `LocalNetworkDiscovery.Configuration`;
  this page records them, so change both together.
- `LocalNetworkDiscovery.live(context, http, webSockets, streams, socketBinding, dispatcher)`: the service
  on a device. Pass the Wi-Fi `SocketBinding` of `:transport-android` (`SocketBinding.SYSTEM` until it
  exists) and `Dispatchers.IO`.
- `ManualAddress.parse(input, allowsLoopback)`: the typed-address check, without traffic.

The app declares `INTERNET`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE` and (Android 17)
`ACCESS_LOCAL_NETWORK`. Onboarding asks for the last one; discovery only reads it.

## How a scan finds a TV

Each collection of `discover` runs its own scan, confined to one coroutine at a time on
`dispatcher.limitedParallelism(1)`. Collecting starts it; cancelling the collector stops it, closes
the UDP socket and releases the multicast lock.

- **Local network permission.** On Android 17 and later, with targetSdk 37, the scan reads
  `ACCESS_LOCAL_NETWORK` at the start and on every interface check (2 s). While it is missing, the
  snapshot says `Access.PermissionNeeded`, `isSearching` stays true and **nothing** is sent: no NSD
  browse, no SSDP, no sweep, no known-TV probe. Once it is granted, the scan starts at the next check
  (within 2 s), and the 5-minute window starts then. Android 16 and earlier need no runtime permission.
- **NSD** (`NsdBrowser`) browses `MdnsServiceType.ALL` (`_androidtvremote2._tcp`, `_samsungmsf._tcp`,
  `_airplay._tcp`, `_googlecast._tcp`) for the whole scan, one discovery per type, started again after
  a failed start (2, 4, 8, 16, then 30 s apart). Android gives the TXT record only with the
  resolution, so every service is resolved before it is classified: Android 14 and later through
  `registerServiceInfoCallback` (it waits for an IPv4 address; at the timeout the latest update still
  counts, because its TXT record can lead to the TV); earlier versions through `resolveService`, one
  at a time. A resolution is tried 3 times, `resolveTimeout` apart.
- **SSDP** (`UdpDatagramChannel`, one socket per scan on an ephemeral port). Every search round sends
  multicast M-SEARCH while sending to the group works, with the Wi-Fi multicast lock held, **and**
  unicast M-SEARCH to the known TVs and the nearest 254 hosts (an access point may drop multicast).
  Every search goes out twice, 150 ms apart. A failed multicast send stops multicast until the next
  network.
- **The subnet sweep** probes every host of the subnet, nearest first, as on iOS: the whole /24, /23 or
  /22, and the /22 around the phone for a wider mask. 16 hosts at once, every brand's probe at once:
  Samsung `GET /api/v2/` on 8001 (8002 over TLS when 8001 refuses), LG wss 3001 (ws 3000 when 3001
  refuses), Roku `GET /query/device-info` on 8060, Android TV TCP 6466.
- **Known TVs** are probed at the start, on every new network and when the permission is granted.
- **A second look**: a host that answered one brand but stayed silent on another gets one longer probe
  of the silent ones, unless it turned out to be a TV.

## Timings

| What | Default |
| --- | --- |
| Active search (`DiscoverySnapshot.isSearching`) | the first 5 minutes of running time after the scan may reach the network; time frozen in the background does not count |
| NSD | continuously |
| SSDP search rounds (`searchSchedule`) | start at 0, 10, 30 and 60 s, then every 45 s (`searchInterval`), multicast or not |
| Sweeps (`sweepSchedule`) | after a 0.8 s head start: start at 0, 20, 45 and 90 s, then every 90 s |
| Sweep rest | a sweep never starts sooner after the last one ended than that one took |
| Sweep probe (`probeTimeout`) | 2.5 s per host, 16 hosts at once |
| Targeted probe: a hint, a second look, a known TV, a typed address | 3 s |
| mDNS resolution (`resolveTimeout`) | 2 s, 3 attempts |
| Hold-back (`reprobeInterval`) | a host and brand that answered is not swept again for 60 s; a silent host waits for the next sweep |
| Interface and permission check | every 2 s; a new network is searched and swept at once (the sweep after its head start) |

After the active search the scan goes on at the last pace until the collector stops it. The load and
the reasons for 2.5 s are the same as on iOS (`ios/Packages/Discovery/README.md`).

## iOS and Android names

| iOS (`ios/Packages/Discovery`) | Android (`app.telemote.discovery`) |
| --- | --- |
| `DiscoveryService` (struct) | `DiscoveryService` (interface), `LocalNetworkDiscovery` |
| `DiscoveryService.Configuration`, `Dependencies` | `LocalNetworkDiscovery.Configuration`, `Dependencies` |
| `BonjourBrowsing`, `NetworkBonjourBrowser` | `MdnsBrowsing`, `NsdBrowser` |
| `BonjourService`, `BonjourServiceType`, `BonjourClue`, `TXTRecord` | `MdnsService`, `MdnsServiceType`, `MdnsClue`, `TxtRecord` |
| `POSIXDatagramChannel` | `UdpDatagramChannel` |
| `SystemNetworkInterfaces` | `SystemNetworkInterfaces` |
| the multicast entitlement | `WifiMulticastLock` (`MulticastLockHolding`) |
| local network access, inferred from failures | `AndroidLocalNetworkPermission` (`LocalNetworkPermission`) |
| `identify` throws `ManualAddressError` | `identify` returns `IdentificationResult.Refused(error)` |
| `SSDP`, `XMLTree`, `JSONValue`, `LGHandshake` | `Ssdp`, `XmlTree`, `JsonValue`, `LgHandshake` |

## Differences from iOS

- The permission is read, not inferred: iOS learns about a denial from a policy-denied Bonjour browse
  and failed sends, and searches again after the first local answer. Android sends nothing before the
  grant, so there is nothing to repeat, and the 5-minute window starts at the grant.
- SSDP searches by multicast and by unicast in every round, at one interval (45 s). iOS switches
  between them (20 s with multicast, 45 s without) and gives the sweep a 6 s head start with multicast.
- NSD classifies a service after resolving it (TXT record), iOS when it finds it.
- A known TV keeps its `supportedKeys` too.
- Time and threads are injected (`dispatcher`, `timeSource`, `wallClock`), so the scan tests run on
  virtual time.

## Tests

`& android/gw.ps1 -Tag discovery :discovery:testDebugUnitTest :discovery:lintDebug` runs the parser,
fuzz and engine tests on the JVM, the NSD, Wi-Fi lock and permission tests on Robolectric, and the
UDP socket over loopback. With `TELEMOTE_INTEGRATION=1` (as in `android.yml`, with Node 22),
`SamsungMockDiscoveryTest` also runs against `tools/mock-tvs/samsung` through the real
`OkHttpHttpClient`.
