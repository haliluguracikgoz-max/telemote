// Site-wide settings for https://www.telemote.help. Every page, the sitemap, the headers and the
// tests read them from here, so a change in one place reaches the whole site.

/** The canonical origin. The bare domain (telemote.help) 301-forwards here at the DNS provider. */
export const ORIGIN = 'https://www.telemote.help';

export const site = {
  origin: ORIGIN,
  /** Product name used in copy. */
  name: 'Telemote',
  /** Name of the listing in App Store Connect (the colon variant was taken). */
  storeName: 'Telemote - Universal TV Remote',
  /** App Store Connect Apple ID of the app (public once the listing is live). */
  appStoreId: '6846630111',
  supportEmail: 'support@telemote.help',
  /**
   * Origin of our API (backend/, docs/API.md). Only the account deletion form talks to it, and the
   * API accepts its requests from ORIGIN only (CORS).
   */
  apiOrigin: 'https://api.telemote.help',
  /** Publisher and data controller (approved by the product owner). */
  publisher: {
    name: 'Halil Ugur Acikgoz',
    country: 'IE',
  },

  /**
   * Store listings. While a URL is null the badge shows with a "Coming soon" caption and no link;
   * once it is set, the badge links to the listing (and the App Store one adds Apple's Smart App
   * Banner). Example: 'https://apps.apple.com/app/id6846630111'.
   */
  stores: {
    appStore: { url: null },
    googlePlay: { url: null },
  },

  /** ADR 0002: one annual subscription; the first 24 hours after the first sign-in are free. */
  pricing: { amount: '3.99', currency: 'USD', period: 'P1Y', freeHours: 24 },

  /** iOS deployment target (CLAUDE.md, toolchain). */
  minimumOS: '18.0',

  /** The year in the copyright line: the year of the build (every deploy builds the site again). */
  copyrightYear: new Date().getUTCFullYear(),

  /** Dates shown on the legal pages and used as `lastmod` in the sitemap (ISO 8601). */
  dates: {
    site: '2026-12-13',
    support: '2026-12-19',
    privacy: '2026-12-16',
    terms: '2026-12-16',
    deleteAccount: '2026-12-16',
  },

  /**
   * RFC 9116: security.txt must expire less than a year ahead, so move this forward once a year.
   * From 60 days before the date, the build and the tests print a warning (nothing fails).
   */
  securityTxtExpires: '2027-12-01T00:00:00.000Z',
};

/**
 * Languages: English is the default at `/`, the others live under `/<code>/`. The order is the order
 * of the language switcher.
 */
export const languages = [
  { code: 'en', name: 'English', dir: 'ltr', ogLocale: 'en_US', prefix: '', appleBadge: 'en-us', googleBadge: 'en' },
  { code: 'fr', name: 'Français', dir: 'ltr', ogLocale: 'fr_FR', prefix: '/fr', appleBadge: 'fr-fr', googleBadge: 'fr' },
  { code: 'es', name: 'Español', dir: 'ltr', ogLocale: 'es_ES', prefix: '/es', appleBadge: 'es-mx', googleBadge: 'es' },
  { code: 'tr', name: 'Türkçe', dir: 'ltr', ogLocale: 'tr_TR', prefix: '/tr', appleBadge: 'tr-tr', googleBadge: 'tr' },
  // Google's public Arabic badge is an outdated design; the current one needs a Partner Marketing
  // Hub account. Until the owner supplies it, the Arabic pages use the current English badge.
  { code: 'ar', name: 'العربية', dir: 'rtl', ogLocale: 'ar_AR', prefix: '/ar', appleBadge: 'ar-ar', googleBadge: 'en' },
];

export const defaultLanguage = 'en';

/** Pages generated for every language. `path` is relative to the language prefix. */
export const pages = [
  { id: 'home', path: '/', priority: '1.0' },
  { id: 'support', path: '/support/', priority: '0.8' },
  { id: 'privacy', path: '/privacy/', priority: '0.5', legal: true },
  { id: 'terms', path: '/terms/', priority: '0.5', legal: true },
  { id: 'deleteAccount', path: '/delete-account/', priority: '0.5', legal: true },
];

/**
 * Alternative paths that 301-redirect to a page (per language prefix). Clean URLs end in a slash;
 * the server serves `<page>/index.html` for them. A rule only applies when no file matches the
 * path, so real files (such as /index.html) cannot be listed; their canonical link names the URL.
 */
export const aliases = {
  support: ['/support', '/support.html', '/help', '/help/', '/contact', '/contact/', '/faq', '/faq/'],
  privacy: ['/privacy', '/privacy.html', '/privacy-policy', '/privacy-policy/', '/privacy-policy.html'],
  terms: ['/terms', '/terms.html', '/terms-of-use', '/terms-of-use/', '/terms-of-service', '/terms-of-service/', '/tos', '/eula'],
  deleteAccount: ['/delete-account', '/delete-account.html', '/account-deletion', '/account-deletion/', '/delete', '/delete/', '/deletion'],
  home: ['/home', '/home/'],
};
