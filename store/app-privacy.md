# App Privacy answers (App Store Connect)

Published in App Store Connect > App Privacy on 2026-12-16 (#30). The App Store Connect API cannot
write these answers, so they are kept here: change them in App Store Connect, then here, whenever
the app's data practices, the privacy policy (https://www.telemote.help/privacy/) or a dependency's
privacy manifest change.

"Do you or your third-party partners collect data from this app?" Yes.

| Data type | Purposes | Linked to the user | Tracking | Source |
| --- | --- | --- | --- | --- |
| Contact Info > Email Address | App Functionality | Yes | No | Sign-in with a 6-digit code (backend) |
| Identifiers > User ID | App Functionality | Yes | No | Backend account id, also the RevenueCat app user id |
| Purchases > Purchase History | App Functionality | Yes | No | RevenueCat and the backend's entitlement copy |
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
