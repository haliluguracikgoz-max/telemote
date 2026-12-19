# Discovery (Android)

Finds TVs on the local network and identifies a TV at a typed address (spec §5). It is the port of
`ios/Packages/Discovery` (issues #35 and #48); `ios/Packages/Discovery/README.md` explains the
strategies, and this page records what differs on Android.

Entry points:

- `DiscoveryService`: `discover(knownDevices)` (a `Flow<DiscoverySnapshot>`) and `identify(host, ...)`.
- `LocalNetworkDiscovery`: the implementation. Its defaults live in `LocalNetworkDiscovery.Configuration`;
  this page records them, so change both together.
- `LocalNetworkDiscovery.live(context, http, webSockets, streams, socketBinding, dispatcher)`: the service
  on a device. Pass the Wi-Fi `SocketBinding` of `:transport-android` and `Dispatchers.IO`.
- `AnnouncementPresence.live(context, socketBinding, dispatcher)`: tells the session manager whether a saved
  TV that does not answer is on (`TVPresence` in `:core`). Pass the same `SocketBinding`.
- `ManualAddress.parse(input, allowsLoopback)`: the typed-address check, without traffic.

The app declares `INTERNET`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE` and (Android 17)
`ACCESS_LOCAL_NETWORK`. Onboarding asks for the last one; discovery only reads it.

## How a scan finds a TV

Each collection of `discover` runs its own scan, confined to one coroutine at a time on
`dispatcher.limitedParallelism(1)`. Collecting starts it; cancelling the collector stops it, closes
its sockets and releases its multicast lock.

- **Local network permission.** On Android 17 and later, with targetSdk 37, the scan reads
  `ACCESS_LOCAL_NETWORK` at the start and on every interface check (2 s). While it is missing, the
  snapshot says `Access.PermissionNeeded`, `isSearching` stays true and **nothing** is sent: no NSD
  browse, no SSDP, no sweep, no known-TV probe, and nobody listens for announcements. Once it is granted,
  the scan starts at the next check (within 2 s), and the 5-minute window starts then. Android 16 and
  earlier need no runtime permission.
- **NSD** (`NsdBrowser`) browses `MdnsServiceType.ALL` (`_androidtvremote2._tcp`, `_samsungmsf._tcp`,
  `_airplay._tcp`, `_googlecast._tcp`) for the whole scan, one discovery per type, started again after
  a failed start (2, 4, 8, 16, then 30 s apart). Android gives the TXT record only with the
  resolution, so every service is resolved before it is classified: Android 14 and later through
  `registerServiceInfoCallback` (it waits for an IPv4 address; at the timeout the latest update still
  counts, because its TXT record can lead to the TV); earlier versions through `resolveService`, one
  at a time. A resolution is tried 3 times, `resolveTimeout` apart.
- **SSDP** (`UdpDatagramChannel` on an ephemeral port). Every search round sends multicast M-SEARCH,
  **and** unicast M-SEARCH to the known TVs and the hosts that answered anything so far (an access point
  may drop multicast). Every search goes out twice, 150 ms apart.
- **Announcements** (`UdpDatagramChannel` on the group 224.0.0.7, port 8001): Samsung TVs tell everyone on
  the network every 2 s that they are there (`docs/protocols/samsung.md` §2). The scan probes such a TV at
  once and at every further announcement, until it answers.
- **The subnet sweep** asks every host of the subnet, one after the other: the whole /24, /23 or /22, and
  the /22 around the phone for a wider mask. See below.
- **Known TVs** are probed at the start, on every new network and when the permission is granted.

TVs that a strategy finds are identified over their brand's API. The scan also says which TVs are on but
cannot be reached (`DiscoverySnapshot.unreachableTVs`, below).

The scan holds the Wi-Fi multicast lock from the grant to its end, because the Wi-Fi chip drops what is
sent to a group otherwise. Each scan has a lock of its own, so the end of one takes it from no other.
Another network, and the way back from a freeze, get new sockets: Android ties a socket to the network it
was opened on (`SocketBinding`).

## The subnet sweep (issues #28 and #48)

A look at a host is the same as on iOS: one TCP connection to the first port of every brand, all at the
same time. A port that opens gets its brand's probe, with 3 s for the answer; a port that refuses shows
that the host exists, so Samsung's and LG's second port are tried as well; and a host that answers, is no
TV, and stays silent on another brand's port gets a second look at the silent ones. The likely addresses
come first (`SweepPlan`).

**The pace differs,** because the two systems look up an address that they do not know yet (ARP) in
different ways. Both have to ask the whole network, and a home router hands such broadcasts on slowly: 22
to 35 per second in one home. When more arrive, they pile up in the router, and some get lost.

| | iOS | Android |
| --- | --- | --- |
| Broadcasts for one look | one, as long as it takes less than 1 s | three, 0.75 s apart on Wi-Fi, whatever the app does (Linux, `mcast_solicit`) |
| When nobody answers | after five, every connection there fails for 20 s | 0.75 s after the third, the waiting connections fail; the next one starts over |
| The sweep asks one host every | 65 ms: 15 broadcasts per second | 150 ms: 20 broadcasts per second |
| A connection waits | 850 ms | 2 s, so that the answer to any of the three counts |
| Turns in one sweep | two for every host, three for the 64 likeliest | one |
| A whole /24 is asked | within 21 s, and everybody again until 37 s | within 38 s, its 64 likeliest hosts within 10 s |

With the numbers of iOS, Android would send 46 broadcasts per second. `HomeRouterTest` plays routers that
hand on 22 or 33 per second, hold 128 or 512, and drop the oldest or the newest one when they are full. At
150 ms every host is reached in time behind all eight, and nothing gets lost. At 65 ms, everybody twice, six
of them lose 260 to 650 requests, and the other two hand them on up to 12 s late. A second turn would double
the time of a sweep and find nothing that three broadcasts did not. The next sweep asks everybody again, in
another order, the likely hosts first.

The first Android version (0.1.0) sent every search to the nearest 254 hosts, in every round. On a /24 that
alone made about 760 broadcasts within 1.5 s, and every router in the test loses a quarter of them or more.

## TVs that are on but cannot be reached (issues #28 and #48)

A TV's Wi-Fi can stop receiving what is sent to everyone, while the TV works as usual and goes on announcing
itself. No phone can look up its hardware address then, so no connection gets through, not even to a typed
address; a restart of the TV cures it. The rules are those of iOS, whose README tells the whole story:

- **`DiscoverySnapshot.unreachableTVs`** lists a TV once it has announced itself for 6 s without answering
  anything, with the known device that it is. It leaves the list when it answers, when it says that it goes
  off, after 8 s without an announcement, and on another network.
- **`AnnouncementPresence`** listens for up to 4.5 s and answers at the first announcement of the saved TV:
  yes, or no when the TV says goodbye. It holds a multicast lock of its own only meanwhile.
- **The scan goes on asking,** at every announcement. Linux takes a hardware address that it asked for from
  any ARP packet of the TV, so a connection that waits for it gets through at that moment.
- **A TV that refuses connections is starting up.** The scan asks again every 2.5 s at the address of a known
  TV, and where a TV announced itself. Such a TV is not listed as unreachable: it did answer.

Anybody on the network can send an announcement. The scan reads only one from the phone's own subnet that
points at its sender, asks and remembers 32 such addresses at most, and learns from the TV's own API what it
is. A known TV counts as announced when its UUID matches, or by its address when it was saved without one.

The group socket is bound to the group, so it takes nothing that is sent to the phone itself from another
app on port 8001, and it shares the port (`SO_REUSEADDR`): Samsung's own apps listen there too. It is bound
to the Wi-Fi network and joins the group on the scanned interface. While another app keeps the port for
itself, the scan goes on without announcements and tries again every 2 s.

## Timings

| What | Default |
| --- | --- |
| Active search (`DiscoverySnapshot.isSearching`) | the first 5 minutes of running time after the scan may reach the network; time frozen in the background does not count |
| NSD | continuously |
| SSDP search rounds (`searchSchedule`) | start at 0, 10, 30 and 60 s, then every 20 s (`multicastSearchInterval`), or every 45 s while multicast does not get out (`unicastSearchInterval`) |
| Sweeps (`sweepSchedule`) | start at 0, 20, 45 and 90 s, then every 90 s |
| Sweep rest | a sweep never starts sooner after the last one ended than that one took |
| Sweep pace (`sweepHostInterval`) | one host every 150 ms |
| A look at a host (`sweepConnectTimeout`) | 2 s for each connection |
| Targeted probe: a hint, an open port, a second look, a known TV, a typed address (`targetedProbeTimeout`) | 3 s |
| mDNS resolution (`resolveTimeout`) | 2 s, 3 attempts |
| Hold-back (`reprobeInterval`) | a host and brand that answered is not swept again for 15 s; a silent host waits for the next sweep |
| A TV that announces itself | probed at every announcement (every 2 s) until it answers, one attempt at a time |
| A TV that is starting up (`startupRetryInterval`) | asked again every 2.5 s |
| Unreachable (`unreachableAfter`) | once a TV has announced itself for 6 s without any answer |
| Gone (`announcementLifetime`) | after 8 s without an announcement, as the TV itself says |
| Presence of a saved TV (`AnnouncementPresence`) | listens for up to 4.5 s, so one of two announcements may get lost |
| Interface and permission check | every 2 s; a new network is searched and swept at once |
| Start over | a new network, the grant, a return from a freeze: a search round and a sweep run at once, and both schedules start over |

After the active search the scan goes on at the last pace until the collector stops it.

## Load

- A sweep holds one connection per brand to about 14 silent hosts at a time, and to 16 hosts at most. Each
  of these 64 connections blocks a thread, so `live` gives them threads of their own. Targeted probes have
  their own limit (16 jobs), so a sweep never holds back a hint.
- On a /24 a sweep takes about 38 s. In the first 5 minutes sweeps then start at about 0, 76, 152 and 228 s.
- On a /23 a sweep takes about 76 s, and two start in the first 5 minutes. On a /22 it takes 153 s, its 64
  likeliest hosts have their turn within 10 s as well, and the next one starts after 5 minutes.
- A unicast search round sends every search target (4) twice to the known TVs and the hosts that answered,
  up to 254 of them: a few dozen small datagrams in most homes.
- Listening for announcements sends nothing but the request to join the group. It takes a socket, and a
  thread of `dispatcher` that waits for datagrams, like the searches.

## iOS and Android names

| iOS (`ios/Packages/Discovery`) | Android (`app.telemote.discovery`) |
| --- | --- |
| `DiscoveryService` (struct) | `DiscoveryService` (interface), `LocalNetworkDiscovery` |
| `DiscoveryService.Configuration`, `Dependencies` | `LocalNetworkDiscovery.Configuration`, `Dependencies` |
| `BonjourBrowsing`, `NetworkBonjourBrowser` | `MdnsBrowsing`, `NsdBrowser` |
| `BonjourService`, `BonjourServiceType`, `BonjourClue`, `TXTRecord` | `MdnsService`, `MdnsServiceType`, `MdnsClue`, `TxtRecord` |
| `POSIXDatagramChannel` | `UdpDatagramChannel` |
| `SamsungAnnouncement`, `AnnouncedTVs`, `AnnouncementPresence` | `SamsungAnnouncement`, `AnnouncedTvs`, `AnnouncementPresence` |
| `SystemNetworkInterfaces` | `SystemNetworkInterfaces` |
| the multicast entitlement | `WifiMulticastLock` (`MulticastLockHolding`) |
| local network access, inferred from failures | `AndroidLocalNetworkPermission` (`LocalNetworkPermission`) |
| `identify` throws `ManualAddressError` | `identify` returns `IdentificationResult.Refused(error)` |
| `SSDP`, `XMLTree`, `JSONValue`, `LGHandshake` | `Ssdp`, `XmlTree`, `JsonValue`, `LgHandshake` |

## Differences from iOS

- The permission is read, not inferred. iOS has no API for it, so there the scan learns about it from its own
  traffic (`AccessTracker`, the connection checks) and searches again once connections get out. None of that
  exists here: Android sends nothing before the grant, the scan and the 5-minute window start with it, and a
  TV that does not answer is never the fault of a missing permission.
- The sweep's pace, as above.
- SSDP searches by multicast and by unicast in every round. iOS searches by unicast only in a round whose
  multicast fails.
- The SSDP socket is opened again on every network, and the scan and the presence hold a multicast lock. iOS
  needs neither: its sockets belong to no network, and its counterpart of the lock is an entitlement.
- The group socket is bound to the Wi-Fi network too. On Windows, where the tests run as well, no socket can
  be bound to a group, so there it is bound to the port alone.
- NSD classifies a service after resolving it (TXT record), iOS when it finds it.
- A known TV keeps its `supportedKeys` too.
- Time and threads are injected (`dispatcher`, `timeSource`, `wallClock`), so the scan tests run on
  virtual time.

## Tests

`& android/gw.ps1 -Tag discovery :discovery:testDebugUnitTest :discovery:lintDebug` runs the parser,
fuzz and engine tests on the JVM, the NSD, Wi-Fi lock and permission tests on Robolectric, and the
UDP sockets over loopback. With `TELEMOTE_INTEGRATION=1` (as in `android.yml`, with Node 22),
`SamsungMockDiscoveryTest` also runs against `tools/mock-tvs/samsung` through the real
`OkHttpHttpClient` and `SocketStreamConnector`.
