# App Privacy answers (App Store Connect)

Published in App Store Connect > App Privacy on 2026-12-16 (#30); Purchase History also lists Analytics
since a second publish on 2026-12-16 (see below). The App Store Connect API cannot
write these answers, so they are kept here: change them in App Store Connect, then here, whenever
the app's data practices, the privacy policy (https://www.telemote.help/privacy/) or a dependency's
privacy manifest change.

"Do you or your third-party partners collect data from this app?" Yes.

| Data type | Purposes | Linked to the user | Tracking | Source |
| --- | --- | --- | --- | --- |
| Contact Info > Email Address | App Functionality | Yes | No | Sign-in with a 6-digit code (backend) |
| Identifiers > User ID | App Functionality | Yes | No | Backend account id, also the RevenueCat app user id |
| Purchases > Purchase History | App Functionality, Analytics | Yes | No | RevenueCat (receipt validation, entitlements, its dashboard's customer history and charts) and the backend's entitlement copy |
| Usage Data > Product Interaction | App Functionality, Analytics | No | No | Usage events, only with consent (ADR 0004) |
| Usage Data > Advertising Data | Developer's Advertising or Marketing, Analytics | Yes | No | Apple Ads attribution through AdServices and RevenueCat (#23) |
| Diagnostics > Crash Data | App Functionality, Analytics | No | No | MetricKit reports, only with consent |
| Diagnostics > Performance Data | App Functionality, Analytics | No | No | MetricKit reports, only with consent |
| Diagnostics > Other Diagnostic Data | App Functionality, Analytics | No | No | MetricKit reports, only with consent |

Not collected: name, phone, physical address, location, contacts, user content, browsing or search
history, device ID (no IDFA), health, financial info, sensitive info. TV names, addresses and
pairing keys stay on the device. No data is used for tracking, so the app shows no App Tracking
Transparency prompt.

The product page therefore shows "Data Linked to You": Contact Info, Identifiers, Purchases, Usage
Data; and "Data Not Linked to You": Usage Data, Diagnostics.

## RevenueCat

RevenueCat's Apple guidance
(https://www.revenuecat.com/docs/platform-resources/apple-platform-resources/apple-app-privacy, read on
2026-12-16) asks every app that uses it to select both App Functionality and Analytics for Purchase History:
App Functionality for receipt validation and entitlements, Analytics for its dashboard's customer history,
charts and experiments. Purchase History is linked to the user here, because the RevenueCat app user id is
the backend account id. The guidance asks for no location ("only locale and currency code"). The Play Data
safety answers follow RevenueCat's Google guidance (`store/play/README.md`).

## Changing an answer

- Data type answers could be published while 0.1.0 was in review, although the page's banner says that
  app information in review cannot change.
- After adding a purpose to a data type, answer the linkage and tracking questions again on purpose: pick
  the other answer, then the right one. On 2026-12-16 the form showed "linked" for Purchase History, yet
  the added purpose was stored as not linked, and the product page preview listed Purchases under both
  headings until the answers were set again and published.
- After publishing, open the product page preview's "See Details" and compare it with the table above.
