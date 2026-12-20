# Google Play listing and settings

Source of truth for everything set in Google Play Console for `app.telemote` (#46, ADR 0005).
The Play Console UI is the only writer of most of these settings, so this file records them. When a
setting changes in Play Console, change it here too. When the app's data practices change, update
this file, `store/app-privacy.md` and the privacy policy (https://www.telemote.help/privacy/) together.

Check the texts with `python tools/play/play_store.py check` (CI runs it with the tool tests).

## Listing texts (`listings/<locale>/`)

| File | Limit | Notes |
| --- | --- | --- |
| `title.txt` | 30 | Same names as the App Store (`store/fastlane/metadata/*/name.txt`) |
| `short_description.txt` | 80 | Search-relevant summary, no brand names, no claims like "best" or "#1" |
| `full_description.txt` | 4000 | The App Store description with Android wording and Google Play billing terms |

| Locale | Source |
| --- | --- |
| en-US (default) | en-US |
| en-GB, en-AU, en-CA | the same locale on the App Store |
| fr-FR, fr-CA | the same locale on the App Store |
| es-ES | es-ES |
| es-419 | es-MX |
| tr-TR | tr |
| ar | ar-SA |

The listing texts follow these rules:

- **No Apple wording.** Never use "iPhone", "iPad", "Apple", "App Store" or "iOS" (the checker fails on them).
- **Brand names.** Brand names appear only as plain text: in the compatibility section, and once in the first
  sentence of the full description. The non-affiliation disclaimer stays at the end (spec §12).
- **French spacing.** French uses U+00A0 before `:` and U+202F before `! ? ;`.

## Graphics (`graphics/`, rendered by `tools/play/render_play_art.py`)

| File | Use |
| --- | --- |
| `icon-512.png` | App icon, 512 x 512 |
| `feature-graphic-1024x500.png` | Feature graphic, 1024 x 500, no alpha |
| `../play/screenshots/<locale>/<device>/` | Screenshots from the app's Roborazzi tests (app session, #45): phone, 7-inch and 10-inch tablet |

AI-generated asset declaration (the review step of the store listing editor): "Don't label assets", chosen on
2026-12-16. Play asks to label the images and videos the developer deems in scope of AI content regulations
(https://support.google.com/googleplay/android-developer/answer/17262077), and a label is shown publicly. No
generative image model made or edited any of ours: the icon and the feature graphic are drawn from geometric shapes
by `design/icon/render_icon.py` and `tools/play/render_play_art.py`, and the screenshots are renders of the real app.
A label can still be set per asset in Play Console's asset library.

The pictures `07_troubleshooting` on Google Play are those of version code 3, without the step "Restart the TV". The new
ones are here since b0f6929 and go up with the next change of the listing.

## Store settings

- **App name and type.** App "Telemote - Universal TV Remote", free. Default language en-US.
- **Category.** Tools. Tags (Play Console offers a fixed list): Tools, Home automation, Wireless, TV and
  Remote control.
- **Contact details.**
  - Email: support@telemote.help
  - Website: https://www.telemote.help/
  - No phone number.
- **Privacy policy.** https://www.telemote.help/privacy/
- **Account deletion URL.** https://www.telemote.help/delete-account/ (web form). In-app deletion is in
  Settings.

## App content

- **Ads.** The app contains no ads.
- **App access.** Every feature needs sign-in. Reviewers use the demo address and its fixed code, the same
  as for App Review (backend config `REVIEW_DEMO_*`). The owner types both into Play Console (done on
  2026-12-16). They are never written here.
  - Entry name: "Telemote review account". The box "these credentials give full access" is ticked, and
    Android may use them for performance and compatibility testing.
  - Instructions text: "Enter the email address above on the sign-in screen, then type the 6-digit code
    above. No email is sent for this address and the code is fixed. Every sign-in with this account opens a
    fresh 24-hour free window, so every feature is unlocked without a purchase. No TV is needed: the Demo TV
    on the first screen shows every remote feature."
- **Content rating.** Answered through the IARC questionnaire on 2026-12-16 (the owner approved accepting
  the IARC terms of use). Category "All other app types". The contact address for the rating certificate
  is support@telemote.help. Answers:
  - No ratings-relevant content (sexuality, violence, language) in the app package.
  - No user-to-user interaction or content sharing.
  - No featured or promoted online content (no streaming, shopping, news or generated content).
  - No promotion or sale of age-restricted products (tobacco, alcohol, firearms, gambling).
  - No sharing of the user's location with other users.
  - Digital purchases: yes. No randomized items (loot boxes).
  - No cash prizes, gift cards, play-to-earn, crypto rewards or NFTs.
  - Not a web browser or search engine. Not primarily news or education.
  - Ratings: ESRB Everyone, PEGI 3, USK 0, IARC generic 3+, Russia 3+, South Korea 3+, all with the
    interactive element "In-app purchases". Brazil (ClassInd): 14+, from the digital purchases.
  - Answer a new questionnaire when the app changes in a way that changes an answer, such as adding
    the AI assistant (generated content) or casting.
- **Target audience.** 18 and over. The app is not designed for children and does not appeal to them.
- **News app.** No.
- **Government app.** No.
- **Financial features.** None.
- **Health.** None.
- **Advertising ID.** Not used. The manifest has no `AD_ID` permission, and RevenueCat device
  identifier collection is off.
- **Trader status.** Trader, inherited from the developer account (EU and UK consumer law applies).
  Terms of Service: https://www.telemote.help/terms/
- **Local network permission (to do in 2027).** The app targets Android 17 and asks for `ACCESS_LOCAL_NETWORK`, so
  Google's Local Network Permission policy of 2026-10-29 applies
  (https://support.google.com/googleplay/android-developer/answer/16935362, read on 2026-12-19). Play Console
  prompts for a declaration in June 2027; it is mandatory from 2027-08-25, with one automatic extension of 30 days.
  - Feature to choose: "Smart device and IoT control" (discover and control smart devices on the local network).
  - Why a device picker is not enough: the `NsdManager` picker lists only services offered over mDNS. LG and Roku
    TVs are found over SSDP, and Samsung TVs do not always offer an mDNS service: the app finds them over SSDP, by
    asking single addresses and through their own multicast announcements. The app also reconnects to a saved TV
    by itself, without a picker.

### Product requirements with a date

Seen in Google's deadline list (https://support.google.com/googleplay/android-developer/table/12921780) on
2026-12-19:

- **2027-02-15, memory.** Apps must stay below Play's limits for memory use (90th percentile, shown in Android
  vitals). Check Telemote's numbers there once enough people use it. The rule for more than 10 MB of DEX code
  does not concern us: the whole app is about 4.4 MB.
- **2027-08-25, local network declaration.** See above.

### Data safety (mirrors `store/app-privacy.md`)

The Android app works like iOS (ADR 0005). Usage events go to our backend only after the user agrees
(ADR 0004, #25), so they are declared as optional. Android sends no diagnostics: the backend accepts
only MetricKit (iOS) reports. Declare crash logs and diagnostics here before Android sends any.

- **Collects or shares required user data types?** Yes.
- **Encrypted in transit?** Yes. Everything sent to our backend and to RevenueCat uses HTTPS. Commands go
  straight from the phone to the TV on the home network and are not collected.
- **Account creation.** "Username and other authentication": the email address, then a one-time code.
- **Account deletion.** Users can delete the account in the app (Settings > Delete account) and at the
  account deletion URL above.
- **Deleting some data without deleting the account?** No.

| Data type | Collected | Shared | Ephemeral | Required | Purposes |
| --- | --- | --- | --- | --- | --- |
| Personal info > Email address | Yes | No | No | Required | App functionality, Account management, Fraud prevention, security and compliance |
| Personal info > User IDs | Yes | No | No | Required | App functionality, Account management |
| Financial info > Purchase history | Yes | No | No | Required | App functionality, Analytics |
| Location > Approximate location | Yes | No | No | Required | Analytics |
| App activity > App interactions | Yes | No | No | Optional (consent) | Analytics |

The email address also protects sign-in: the code request is rate-limited per address, and the free
window is given once per address (ADR 0003).

Purchase history and approximate location follow RevenueCat's own Data safety guidance
(https://www.revenuecat.com/docs/platform-resources/google-platform-resources/google-plays-data-safety,
read on 2026-12-16): its SDK needs purchase history for app functionality and analytics, and it derives
the country from the IP address, which Google counts as approximate location. The app itself asks for
no location permission. Changed in Play Console on 2026-12-16. RevenueCat's Apple guidance
(https://www.revenuecat.com/docs/platform-resources/apple-platform-resources/apple-app-privacy, read on 2026-12-16)
asks for no location there ("only locale and currency code") but for both App Functionality and Analytics on
Purchase History; the iOS answers (`store/app-privacy.md`) list both since 2026-12-16.

Not collected:

- name, phone number, address
- precise location
- contacts
- photos, files, messages
- in-app search history, installed apps, other user-generated content, other actions
- web browsing
- device or other IDs
- health and fitness data
- crash logs, diagnostics

TV names, addresses and pairing keys stay on the device. Service providers (Railway hosting, Resend for
email, RevenueCat for purchases) process data for us, which Google Play does not count as sharing.

## Countries and regions

All countries and regions where Google Play distributes paid content.

## Monetization

- **Subscription** (created 2026-12-16).
  - Product id `app.telemote.premium.annual`, name "Telemote Premium" in every language. The icon is
    `graphics/icon-512.png`.
  - Benefits, the same as the paywall's four titles (`paywall.value.*.title`), at most 40 characters:
    en-US, ar, fr-FR, fr-CA, es-ES, es-419 and tr-TR. French and Spanish use shorter wording for the
    first benefit: "Toute la télécommande dans votre poche" and "Todo el control remoto en tu teléfono".
    Play shows English to every other language.
  - Tax category "Digital app sales". EU and UK classification: service.
  - Base plan `annual`: auto-renewing, billing period 1 year, active.
  - No offers, no free trial. The 24 h free window is enforced by our server (ADR 0002).
- **Price.** 3.99 USD in the United States. All 178 countries and regions get Google Play's converted
  price, rounded to local price conventions and including VAT where it applies. Examples: TRY 244.99,
  EUR 4.39 (Germany), GBP 3.69, JPY 720, INR 430, SAR 16.99. Changing these local prices later is a
  separate decision: change the base price and let Play convert again.
  - Play Console in Turkish reads "3.99" as 399: type the price as "3,99".
- **Grace period.** 0 days, per ADR 0002 decision 6. Account hold is computed automatically (60 days). It
  gives no access while Google retries the payment. Resubscribe is allowed.
- **Real-time developer notifications** (connected 2026-12-16).
  - RevenueCat created the Pub/Sub topic `projects/telemote-play/topics/Play-Store-Notifications` with the
    service account ("Connect to Google").
  - Play Console > Monetization setup has notifications turned on with that topic. Content: "Only
    subscriptions and voided purchases", because Telemote sells no one-time products.
  - Play's test notification reached RevenueCat at 07:54 UTC.
- **RevenueCat.**
  - The Play app `app.telemote` is in the same project as iOS.
  - Product `app.telemote.premium.annual:annual` is attached to entitlement `premium` and to package
    `$rc_annual` of offering `default`.
  - The Google Play service account credentials are uploaded by the owner (see "Service account" below).
    The `goog_` public SDK key is in the GitHub variable `REVENUECAT_ANDROID_KEY`, which the owner set on
    2026-12-16.
- **Service account** (2026-12-16). This follows the owner's other apps: one Google Cloud project per app.
  - Google Cloud project `telemote-play`, with no organization and the owner's default billing account. Its
    APIs cost nothing at this volume.
  - APIs enabled: Google Play Android Developer API, Google Play Developer Reporting API and Cloud Pub/Sub
    API (for real-time developer notifications).
  - Service account `revenuecat-play@telemote-play.iam.gserviceaccount.com`, with the roles Pub/Sub Admin
    and Monitoring Viewer, as RevenueCat's setup guide asks.
  - In Play Console > Users and permissions, the service account has access to Telemote only and no
    account-wide permissions. The owner approved the invitation, and it is active since 2026-12-16. It has four
    app permissions: view app information, view app quality information, view financial data, and manage
    orders and subscriptions. These are the same as Miraya's RevenueCat service account.
  - The JSON key is created by the owner (Google Cloud > IAM > Service accounts > `revenuecat-play` > Keys
    > Add key > JSON) and uploaded to the RevenueCat app "Telemote (Play Store)". Delete the downloaded
    file after the upload. The key is never committed or sent anywhere else.
  - The owner uploaded it on 2026-12-16, and RevenueCat keeps it ("File saved"). Two of RevenueCat's checks
    pass: it can read the in-app product catalog and the subscription catalog with base plans. The
    purchases check fails with "Google Play package name was not found". Both sides use exactly
    `app.telemote`, and the catalog checks find the app by that name. So the cause is on Google's side.
    RevenueCat's [troubleshooting page](https://www.revenuecat.com/docs/service-credentials/creating-play-service-credentials/troubleshooting)
    names two causes:
    - The Play Developer API returns no details for a new package until its first build is uploaded and
      the store listing is finished. Our listing still lacks screenshots, and no release is rolled out yet.
    - New credentials can take up to 36 hours to work.
  - The page's shortcut, editing a product description and saving, was tried on 2026-12-16 with no
    immediate effect. A period was added to the subscription description and then removed, so the text
    is unchanged.
  - Resolved on 2026-12-16, after the internal release of version code 2 was rolled out: RevenueCat shows
    "Valid credentials" for the service account, and the product `app.telemote.premium.annual:annual` as
    "Published". No account-wide permission was needed.

## Testing tracks

- **Internal testing.** Email list `telemote` (created 2026-12-16), the only list selected for the track.
  Its only member is the owner's address, which is entered in Play Console and never written here. The
  opt-in link is on the track's Testers tab ("Join on the web").
- **Closed testing.** Track "Closed testing - Alpha", set up on 2026-12-16 at the owner's request (#47).
  - Testers: the Google Group `testers-community@googlegroups.com`, a public group whose members test one
    another's apps. Members opt in with the links on the track's Testers tab.
  - Feedback: https://www.telemote.help/support/.
  - Countries: all 178, the same as the subscription's prices. Choosing them ended the track's sync with
    production's countries.
  - Release "3 (0.1.0)" (version code 3) carries version code 2's first-build notes, because these testers
    start with this build. Release "4 (0.1.0)" (version code 4) replaced it on 2026-12-19 at 21:55 UTC.
- **Release notes.** In all 10 listing languages; en-AU, en-CA and en-GB repeat en-US. fr-CA and es-419 use
  their listings' words ("courriel", "control remoto").
- **Checks before an upload.** Build with `-UniversalApk` and install that APK on the emulator: a fresh
  install through the first screens, with `adb logcat -b crash` empty. A release build cannot sign in
  without a real address, so the TV list path is checked on a minified debug build in a private clone at
  the same commit (`android/README.md`, "Checking a release build before a Play upload").
- **Builds.** `tools/play/build-release.ps1 -VersionCode <n>` builds the signed bundle on the owner's machine,
  with the upload key from `tools/play/new-upload-key.ps1`.
  - The version code must grow with every upload. Record each one in `docs/PLAN.md`.
  - Every bundle is uploaded in Play Console. The first upload has to be done that way.
  - Build from a clean snapshot (`git archive`) of `main`: sessions share the checkout, and half-written
    files break the build.
  - Play App Signing is on (Google holds the app signing key; ours is the upload key). Automatic
    protection is on. Google's machine translation of app text stays off: the app ships its own
    translations.
- **Uploaded bundles.**
  - Version code 1 (0.1.0, `main` at 841154e), 2026-12-16. Uploaded to a draft internal release only so
    that Play would allow the subscription. Never rolled out; removed from that release for version code 2
    (it stays in the bundle library).
  - Version code 2 (0.1.0, `main` at 3286284), 2026-12-16. Rolled out to internal testing at 09:33 UTC as
    release "2 (0.1.0)". Before the upload: the minified first-launch check at 3286284 passed (7 fresh
    installs to the TV list, no crash), and the signed universal APK installed on the emulator opened
    to sign-in with no crash (cold start 791 ms on the first launch, 387 ms after). Play attached the
    R8 mapping file from the bundle.
  - Version code 3 (0.1.0, `main` at 38899b9), 2026-12-16. Rolled out to internal testing at 10:17 UTC as
    release "3 (0.1.0)", replacing version code 2. It adds the number pad fade fix (#43); its release notes
    in the 10 languages say only that. Before the upload: the minified first-launch check at 38899b9
    passed: 3 fresh installs, the number pad shown and hidden 6 times, and the fade to the "TV is off"
    panel and back with the pad open, using the Samsung mock TV, all without a crash. The signed universal
    APK opened to sign-in on the emulator with no crash (cold start 738 ms, then 387 ms). Play reported no
    device lost or gained, and a 1.29 MB update.
  - Version code 4 (0.1.0, `main` at c579395), 2026-12-19. Sent to the closed test at 21:35 UTC as release "4
    (0.1.0)" and with the testers since 21:55 UTC; internal testing keeps version code 3. It carries #48: a TV
    that is on but out of reach is listed with the steps to restart it, a TV that is starting up appears by
    itself, and a TV that vanished is noticed within about 25 s. Its release notes in the 10 languages say so.
    Before the upload the minified check passed, 10 fresh installs at 31be057 and 3 at c579395, with a stand-in
    for the TV that was out of reach, starting up, switched off, and vanished without a word, and with one that
    nobody touched for 3 minutes; no crash. The signed universal APK opened to sign-in with no crash (cold start
    1643 ms, then about 770 ms). That is the emulator, not the version: side by side, version codes 3 and 4
    started equally fast (medians of 10 cold starts: 975 and 948 ms). Play reported no device lost or gained,
    and 25 KB more to download.
- **Review.** The listing, app content and store settings (18 changes) were sent for review on 2026-12-16.
  Later that morning the 7 closed testing changes were sent too. Play cancels a running review when new
  changes are sent, so the review restarted with all of them. Until it ended, testers saw the temporary name
  "app.telemote (unreviewed)". It has passed: release "3 (0.1.0)" is available to the closed test (seen on
  2026-12-19). A new closed test release goes through Play's quick checks (up to 14 minutes) and then a review
  of its own, which Play says usually ends within 7 days; until then the testers keep the release before it.
  Release "4 (0.1.0)" was through both 20 minutes after it was sent.
- **Production.** Not available yet. Production access is applied for from the Play Console dashboard, after
  a closed test with at least 12 testers opted in for at least 14 days (the dashboard's checklist on
  2026-12-16). Countries for production are set then.
