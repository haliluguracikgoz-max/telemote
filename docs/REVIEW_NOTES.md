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

## App Review access (filled in Phase 10)

- Login: required. Demo account email: value of `REVIEW_DEMO_EMAIL`; code: value of
  `REVIEW_DEMO_CODE` (both in Railway, project `telemote`, service `api`). No email is sent for it.
- Reviewers have no TV: after login, open Demo TV mode to use every remote feature.
- Guideline 4.3 differentiation statement, screen-recording script and the path to every premium
  screen: Phase 10.
