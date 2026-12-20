# App Review notes and entitlement requests

## Multicast entitlement request (human action item, day 1)

Request `com.apple.developer.networking.multicast` at
https://developer.apple.com/contact/request/networking-multicast with this justification:

> Telemote is a universal remote control for smart TVs on the user's home Wi-Fi network. It needs to
> send and receive multicast/broadcast traffic for three standard local-network protocols:
> (1) SSDP/UPnP discovery (M-SEARCH to 239.255.255.250:1900) to find DLNA media renderers and Roku
> devices (Roku External Control Protocol answers only SSDP queries with `ST: roku:ecp`);
> (2) DIAL discovery to launch apps on TVs; and (3) Wake-on-LAN magic packets, which are UDP
> broadcasts, to power on TVs that support network standby. All traffic stays on the local network,
> only starts after the user asks to find or wake a TV, and carries no personal data. Without the
> entitlement the app falls back to Bonjour and unicast probing, which misses many TVs.

The app must keep working without the entitlement (degraded discovery), because Apple can deny it.

Granted on 2026-12-18 (request ID JMJ93244C6). The App ID `app.telemote` has the Multicast Networking capability
since 2026-12-19; the app declares the entitlement (9d7eec8) and uses it for multicast SSDP and the Wake-on-LAN
directed broadcast (b25c88b). TestFlight build 10 is the first build with it. Since build 12 the app also listens to
the multicast group 224.0.0.7 (UDP port 8001), where Samsung TVs announce themselves every 2 seconds: so it can tell a
TV that is on but does not respond from one that is off (#28). It sends nothing there, and what it hears stays on the
device. The fallbacks stay: when sending to
the multicast group fails, discovery uses unicast M-SEARCH and Bonjour. The unicast probe of the subnet always runs,
because some TVs answer no search at all (#28, build 11).

## App Review access (Phase 10, in App Store Connect since 2026-12-16)

- Sign-in: required. App Store Connect -> App Review Information -> Sign-In Information holds the
  value of `REVIEW_DEMO_EMAIL` (user name) and of `REVIEW_DEMO_CODE` (password), entered by the owner.
  Both live only in Railway (project `telemote`, service `api`) and App Store Connect. No email is sent
  for this account, and it gets a new 24-hour free window at every sign-in.
- Contact: the owner, support@telemote.help and the business phone of the EU trader details.
- Notes: `store/fastlane/metadata/review_information/notes.txt` (sign-in steps, the Demo TV for
  reviewers without a TV, the subscription and the way to every premium screen, account deletion and
  privacy, guideline 4.3 differentiation, trademarks), written by `app-store.yml` (mode sync).
- No screen recording: the Demo TV shows every remote feature without a TV.
- Submitted on 2026-12-16 (build 9) and again on 2026-12-19 (build 12, after we withdrew build 9), each time with the
  subscription and its group (`docs/PLAN.md` Phase 10). The notes' section "This build" says what changed: update or
  remove it before the next submission.
- Build 12 was rejected on 2026-12-20. App Review's message and our reply to it exist only on the App Review page in
  App Store Connect (the owner signs in); the App Store Connect API has neither.
