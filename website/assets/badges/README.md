# Store badges (official artwork, unaltered)

Downloaded on 2026-12-13 with the product owner's approval. Never edit these files: replace them
with newer official downloads. Each file was checked: the SVGs contain only `svg`, `g`, `path` and
`title` elements (no scripts, links, images or external references).

| File | Source |
| --- | --- |
| `app-store-<locale>.svg` | Apple "Download on the App Store", black (preferred) badge: `https://toolbox.marketingtools.apple.com/api/v2/badges/download-on-the-app-store/black/<locale>` (`en-us`, `fr-fr`, `es-mx`, `tr-tr`, `ar-ar`) |
| `google-play-<lang>.png` | Google "Get it on Google Play" badge: `https://play.google.com/intl/en_us/badges/static/images/badges/<lang>_badge_web_generic.png` (`en`, `fr`, `es`, `tr`) |

Spanish uses Apple's `es-mx` artwork ("Descárgalo en el App Store"), the wording that reads
naturally in every Spanish-speaking country. Google's public Arabic badge still shows the old
Google Play logo, so the Arabic pages use the current English badge until the owner downloads the
current Arabic one from Google's Partner Marketing Hub (account required).

Rules the site follows (Apple: https://developer.apple.com/app-store/marketing/guidelines/,
Google: https://partnermarketinghub.withgoogle.com/brands/google-play/google-play/lockups-icons-badges/):

- Apple badge first, black version (another store's badge is next to it), at least 40 px high on
  screen; the Google Play badge is the same height or taller, at least 28 px.
- Clear space of at least a quarter of the badge height on every side (captions included).
- Localized badges per page language; never modified, angled or animated.
- While a store URL is not set in `site.config.mjs`, the badge has no link and a "Coming soon"
  caption. The footer carries the Apple and Google trademark notices.
