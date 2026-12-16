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

## Store settings

- **App name and type.** App "Telemote - Universal TV Remote", free. Default language en-US.
- **Category.** Tools. Tags are chosen in Play Console from Google's list: remote control and smart-home
  related tags only.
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
  as for App Review (backend config `REVIEW_DEMO_*`). The owner types both into Play Console. They are never
  written here.
  - Instructions text: "Sign in with the email address below, then enter the 6-digit code below. The Demo TV
    on the first screen shows every remote feature without a TV."
- **Content rating.** Answered through the IARC questionnaire, category "Utility, Productivity,
  Communication or Other":
  - No violence, sexual content, profanity, drugs, gambling or user-generated content.
  - No sharing of location.
  - No user-to-user interaction.
  - Digital purchases: yes.
- **Target audience.** 18 and over. The app is not designed for children and does not appeal to them.
- **News app.** No.
- **Government app.** No.
- **Financial features.** None.
- **Health.** None.
- **Advertising ID.** Not used. The manifest has no `AD_ID` permission, and RevenueCat device
  identifier collection is off.

### Data safety (mirrors `store/app-privacy.md`)

These answers describe what the Android app does today. Consented analytics and diagnostics (#25) are
not built yet, so they are not declared. Add them here when they ship.

- **Collects or shares required user data types?** Yes.
- **Encrypted in transit?** Yes. Everything sent to our backend and to RevenueCat uses HTTPS. Commands go
  straight from the phone to the TV on the home network and are not collected.
- **Users can request deletion?** Yes: in the app (Settings > Delete account) and at the account deletion
  URL above.

| Data type | Collected | Shared | Required | Purposes |
| --- | --- | --- | --- | --- |
| Personal info > Email address | Yes | No | Required | App functionality, Account management |
| Personal info > User IDs | Yes | No | Required | App functionality, Account management |
| Financial info > Purchase history | Yes | No | Required | App functionality |

Not collected:

- name, phone number, address
- location
- contacts
- photos, files, messages
- app activity, web browsing
- device or other IDs
- health and fitness data
- crash logs

TV names, addresses and pairing keys stay on the device. Service providers (Railway hosting, Resend for
email, RevenueCat for purchases) process data for us, which Google Play does not count as sharing.

## Countries and regions

All countries and regions where Google Play distributes paid content.

## Monetization

- **Subscription.**
  - Product id `app.telemote.premium.annual`, name "Telemote Premium".
  - Base plan `annual`: auto-renewing, billing period 1 year.
  - No offers, no free trial. The 24 h free window is enforced by our server (ADR 0002).
- **Price.** 3.99 USD in the United States. Every other country gets Google Play's converted price at the
  current exchange rate, rounded to local price conventions. Changing these local prices later is a
  separate decision: change the base price and let Play convert again.
- **Grace period.** Off, per ADR 0002 decision 6. Account hold allows no access, so it may stay on.
  Resubscribe is allowed.
- **RevenueCat.**
  - The Play app `app.telemote` is in the same project as iOS.
  - Product `app.telemote.premium.annual:annual` is attached to entitlement `premium` and to package
    `$rc_annual` of offering `default`.
  - The Google Play service account credentials are uploaded by the owner. The `goog_` public SDK key is in
    the GitHub variable `REVENUECAT_ANDROID_KEY`, set by the owner.

## Testing tracks

- **Internal testing.** Email list `telemote`. Its only member is the owner's address, which is entered in
  Play Console and never written here.
- **Builds.** `tools/play/build-release.ps1 -VersionCode <n>` builds the signed bundle on the owner's machine,
  with the upload key from `tools/play/new-upload-key.ps1`.
  - The version code must grow with every upload. Record each one in `docs/PLAN.md`.
  - Every bundle is uploaded in Play Console. The first upload has to be done that way.
