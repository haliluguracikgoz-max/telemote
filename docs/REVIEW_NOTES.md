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
- Build 12 was rejected on 2026-12-20 by an automated message about VPN (next section), answered and resubmitted the
  same day. App Review's messages and our replies exist only on the App Review page in App Store Connect (the owner
  signs in); the App Store Connect API has neither.
- App Review opens the app on two devices at once, with the one demo account. On 2026-12-20, four minutes after the
  resubmission, the iOS 27.3 device asked for a code three times and never entered one, and the iOS 26.5 device got
  `429` for the 60-second wait between codes, so neither signed in. Since daba59c (live at 06:00 UTC that day) a
  second device shares the pending code, and the code works on several devices until it expires (`docs/API.md`).
  Why the iOS 27.3 device never enters a code is not known. The code screen works there: an iPhone 18 Pro and an
  iPad Air simulator with iOS 27.3 signed in key by key and by pasting (run 50588060057).
- After a submission, look at what Apple's devices do: `http{service=api client_ua=Telemote*}` in Railway's logs. The
  log line `review demo login` means that a reviewer is in.
- A rejected submission, step by step (done on 2026-12-20): write the metadata (`app-store.yml`, mode sync), send the
  reply with Reply to App Review (up to 4,000 characters, files possible), open Edit next to the rejected version,
  press Update Review there, then Resubmit to App Review on the submission page, which is grey until then. The same
  build may go again when only metadata changed. A rejected item can be edited once before the resubmission, so finish
  every change before Update Review. Cancelling the submission starts the review over (App Store Connect Help).

## Reply about VPN (build 12, 2026-12-20)

App Review's message of 2026-12-20, 01:55 UTC is automated and names no guideline: an analysis found VPN functionality
in the app. It asks what user information the app collects using VPN, for what purposes, and whether it is shared or
stored; an app without VPN features confirms that in a reply and in the App Review notes. The message does not say what
the analysis found.

Checked in build 12: the signed App Store package has no Personal VPN or Network Extensions entitlement; its debug
symbols (our code and RevenueCat) contain no NetworkExtension class or framework; `VPNStatus` (the troubleshooting
step "Turn off VPN") is the only code about VPN, and its answer goes to the screen only: no usage event, no log, no
file. The multicast entitlement is the only networking entitlement.

The reply, sent on 2026-12-20 at 05:25 UTC with the owner's OK (the notes' section "No VPN features" says the same):

> Hello,
>
> Thank you for your message. We confirm that Telemote does not have VPN features.
>
> Telemote is a remote control for smart TVs on the user's own Wi-Fi network. It is not a VPN app and does not provide a VPN service:
> - It does not use the NetworkExtension framework (no NEVPNManager, packet tunnel, app proxy, DNS proxy or content filter), and it has no Personal VPN or Network Extensions entitlement.
> - It does not create or install any VPN configuration or profile, and it does not route, filter or inspect the device's network traffic.
> - Its only networking entitlement is Multicast Networking (com.apple.developer.networking.multicast), which Apple granted to us. It is used only to find TVs on the local network and to wake them.
>
> Where the app mentions VPN:
> A VPN from another app can make a TV on the home network unreachable. For that reason, our help texts and the App Store description mention VPN, and the troubleshooting guide has a step called "Turn off VPN". When that step is tested, the app reads the names of the device's network interfaces from the system proxy settings (CFNetworkCopySystemProxySettings) to see whether a VPN is on. The result is only shown on the screen. It is not stored, and it is not sent to us or to anyone else.
>
> Answers to your questions:
> 1. What user information is the app collecting using VPN? None.
> 2. For what purposes? None, because no information is collected using VPN.
> 3. Will the data be shared with any third parties, and where will it be stored? There is no such data, so nothing is shared or stored.
>
> We have also added this clarification to the App Review Information section (Notes). The build is unchanged: version 0.1.0 (12).
>
> Please let us know if you need any other information.
>
> Best regards,
> Telemote
> support@telemote.help
