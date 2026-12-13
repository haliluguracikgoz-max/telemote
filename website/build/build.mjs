// Builds https://www.telemote.help into website/dist with Node's standard library only:
// one page per language and page, the 404 page, sitemap, robots.txt, security.txt, the web app
// manifest and the host's _headers and _redirects files. Run: npm run build

import { copyFile, mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

import { ORIGIN, aliases, languages, pages, site } from '../site.config.mjs';
import { AssetRegistry } from './lib/assets.mjs';
import { absoluteUrl, context, loadContent, pagePath } from './lib/i18n.mjs';
import { visibleBox } from './lib/png.mjs';
import { homePage, legalPage, notFoundPage, supportPage } from './templates/pages.mjs';
import { cssVariables, theme } from './theme.mjs';

export const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
export const DIST = path.join(ROOT, 'dist');

/** Response headers for every file (the host reads `_headers` from the output directory). */
export const securityHeaders = {
  'Strict-Transport-Security': 'max-age=31536000; includeSubDomains',
  'Content-Security-Policy': [
    "default-src 'none'",
    "script-src 'self'",
    // The page styles are inlined (no render-blocking request) and the badge SVGs use style
    // attributes; scripts stay strict.
    "style-src 'self' 'unsafe-inline'",
    "img-src 'self'",
    "manifest-src 'self'",
    // The account deletion form posts to our API. It is allowed site-wide: a second policy for
    // that page alone would be combined with this one, and the stricter would win.
    `connect-src ${site.apiOrigin}`,
    "base-uri 'none'",
    "form-action 'none'",
    "frame-ancestors 'none'",
    "object-src 'none'",
    'upgrade-insecure-requests',
    "require-trusted-types-for 'script'",
  ].join('; '),
  'X-Content-Type-Options': 'nosniff',
  'X-Frame-Options': 'DENY',
  'Referrer-Policy': 'strict-origin-when-cross-origin',
  'Permissions-Policy': 'accelerometer=(), camera=(), geolocation=(), gyroscope=(), magnetometer=(), microphone=(), payment=(), usb=()',
  'Cross-Origin-Opener-Policy': 'same-origin',
};

/** Fingerprinted files never change, so browsers may keep them for a year. */
export const assetHeaders = { 'Cache-Control': 'public, max-age=31536000, immutable' };

const write = async (outDir, rel, data) => {
  const file = path.join(outDir, ...rel.split('/'));
  await mkdir(path.dirname(file), { recursive: true });
  await writeFile(file, data);
};

/** Output file of a site path: `/` -> index.html, `/fr/support/` -> fr/support/index.html. */
export const fileForPath = (urlPath) => `${urlPath.replace(/^\//, '')}index.html`;

/** Removes comments and needless whitespace (keeps every token, so the CSS means the same). */
export function minifyCss(css) {
  return css
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/\s+/g, ' ')
    .replace(/\s*([{};,>])\s*/g, '$1')
    .replace(/;}/g, '}')
    .trim();
}

export function themeCss() {
  return `:root{${cssVariables('light')}}@media (prefers-color-scheme:dark){:root{${cssVariables('dark')}}}`;
}

function sitemap() {
  const urls = pages.flatMap((p) =>
    languages.map((lang) => {
      const lastmod = site.dates[p.id] ?? site.dates.site;
      const alternates = languages
        .map((l) => `    <xhtml:link rel="alternate" hreflang="${l.code}" href="${absoluteUrl(pagePath(p.id, l.code))}"/>`)
        .concat(`    <xhtml:link rel="alternate" hreflang="x-default" href="${absoluteUrl(pagePath(p.id, 'en'))}"/>`)
        .join('\n');
      return `  <url>\n    <loc>${absoluteUrl(pagePath(p.id, lang.code))}</loc>\n    <lastmod>${lastmod}</lastmod>\n    <priority>${p.priority}</priority>\n${alternates}\n  </url>`;
    }),
  );
  return `<?xml version="1.0" encoding="UTF-8"?>
<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9" xmlns:xhtml="http://www.w3.org/1999/xhtml">
${urls.join('\n')}
</urlset>
`;
}

const robots = () => `User-agent: *\nAllow: /\n\nSitemap: ${ORIGIN}/sitemap.xml\n`;

/** How many days before security.txt expires the build and the tests start to warn. */
export const SECURITY_TXT_WARN_DAYS = 60;
const DAY = 86_400_000;

/**
 * The warning to print when security.txt expires within SECURITY_TXT_WARN_DAYS days of `now`
 * or has expired; null otherwise. A warning, not a failure: CI keeps working while someone
 * moves the date forward.
 */
export function securityTxtWarning(expires = site.securityTxtExpires, now = Date.now()) {
  const left = new Date(expires).getTime() - now;
  if (left > SECURITY_TXT_WARN_DAYS * DAY) return null;
  const date = new Date(expires).toISOString().slice(0, 10);
  const days = Math.ceil(left / DAY);
  const when = left <= 0 ? `expired on ${date}` : `expires in ${days} day${days === 1 ? '' : 's'}, on ${date}`;
  return `security.txt ${when}: move site.securityTxtExpires in site.config.mjs forward (less than a year ahead).`;
}

const securityTxt = () =>
  [
    `Contact: mailto:${site.supportEmail}`,
    `Expires: ${site.securityTxtExpires}`,
    'Preferred-Languages: en, tr',
    `Canonical: ${ORIGIN}/.well-known/security.txt`,
    '',
  ].join('\n');

function headersFile() {
  const block = (pattern, headers) => [pattern, ...Object.entries(headers).map(([k, v]) => `  ${k}: ${v}`)].join('\n');
  return `${block('/*', securityHeaders)}\n\n${block('/assets/*', assetHeaders)}\n`;
}

/** 301s from other spellings of a page to its one URL (only when no file matches the path). */
export function redirectRules() {
  const rules = [];
  for (const lang of languages) {
    if (lang.prefix) rules.push([lang.prefix, `${lang.prefix}/`]);
    for (const [pageId, list] of Object.entries(aliases)) {
      for (const alias of list) rules.push([`${lang.prefix}${alias}`, pagePath(pageId, lang.code)]);
    }
  }
  rules.push(['/security.txt', '/.well-known/security.txt']);
  return rules;
}

const redirectsFile = () => `${redirectRules().map(([from, to]) => `${from} ${to} 301`).join('\n')}\n`;

function manifest(env, content) {
  return `${JSON.stringify(
    {
      name: site.storeName,
      short_name: site.name,
      description: content.en.pages.home.description,
      lang: 'en',
      dir: 'ltr',
      start_url: '/',
      scope: '/',
      display: 'browser',
      background_color: theme.dark.bg,
      theme_color: theme.dark.bg,
      icons: [
        { src: env.icons.small, sizes: '192x192', type: 'image/png' },
        { src: env.icons.large, sizes: '512x512', type: 'image/png' },
        { src: env.icons.maskable, sizes: '512x512', type: 'image/png', purpose: 'maskable' },
      ],
    },
    null,
    2,
  )}\n`;
}

/**
 * Builds the site. `siteOverrides` replaces settings for tests (for example store URLs);
 * returns what was written.
 */
export async function build({ outDir = DIST, siteOverrides = {}, quiet = false } = {}) {
  const started = Date.now();
  const content = await loadContent();
  await rm(outDir, { recursive: true, force: true });
  await mkdir(outDir, { recursive: true });

  const assets = await new AssetRegistry().collect(path.join(ROOT, 'assets'), outDir);
  const otherCodes = languages.filter((l) => l.prefix).map((l) => l.code);
  const scriptSource = await readFile(path.join(ROOT, 'src', 'site.js'), 'utf8');
  if (!scriptSource.includes("['__LANGUAGES__']")) throw new Error('src/site.js lost its language placeholder');
  const script = scriptSource.replace("['__LANGUAGES__']", JSON.stringify(otherCodes));
  await assets.add('js/site.js', Buffer.from(script), outDir);
  await assets.add('js/delete-account.js', await readFile(path.join(ROOT, 'src', 'delete-account.js')), outDir);
  const css = minifyCss(themeCss() + (await readFile(path.join(ROOT, 'src', 'site.css'), 'utf8')));

  const badges = { apple: {}, google: {} };
  for (const l of languages) {
    badges.apple[l.appleBadge] = assets.get(`badges/app-store-${l.appleBadge}.svg`);
    const google = assets.get(`badges/google-play-${l.googleBadge}.png`);
    badges.google[l.googleBadge] = { ...google, box: visibleBox(google.bytes) };
  }

  const env = {
    site: { ...site, ...siteOverrides, stores: { ...site.stores, ...siteOverrides.stores } },
    assets,
    badges,
    css,
    script: assets.url('js/site.js'),
    deletionScript: assets.url('js/delete-account.js'),
    icons: {
      apple: assets.url('icons/apple-touch-icon.png'),
      small: assets.url('icons/icon-192.png'),
      large: assets.url('icons/icon-512.png'),
      maskable: assets.url('icons/icon-maskable-512.png'),
    },
    og: Object.fromEntries(languages.map((l) => [l.code, assets.url(`og/og-${l.code}.png`)])),
  };

  const written = [];
  const contexts = languages.map((l) => context(l.code, content[l.code]));
  for (const ctx of contexts) {
    for (const p of pages) {
      const htmlText =
        p.id === 'home' ? homePage(ctx, env) : p.id === 'support' ? supportPage(ctx, env) : legalPage(ctx, env, p.id);
      const rel = fileForPath(pagePath(p.id, ctx.lang));
      await write(outDir, rel, htmlText);
      written.push(rel);
    }
  }
  await write(outDir, '404.html', notFoundPage(contexts, env));
  await write(outDir, 'sitemap.xml', sitemap());
  await write(outDir, 'robots.txt', robots());
  await write(outDir, '.well-known/security.txt', securityTxt());
  await write(outDir, 'site.webmanifest', manifest(env, content));
  await write(outDir, '_headers', headersFile());
  await write(outDir, '_redirects', redirectsFile());
  // Browsers and crawlers ask for these at the root without reading the page.
  await copyFile(path.join(ROOT, 'assets', 'icons', 'favicon.ico'), path.join(outDir, 'favicon.ico'));
  await copyFile(path.join(ROOT, 'assets', 'icons', 'apple-touch-icon.png'), path.join(outDir, 'apple-touch-icon.png'));

  if (!quiet) {
    console.log(`Built ${written.length} pages and 404.html in ${Date.now() - started} ms -> ${path.relative(process.cwd(), outDir) || '.'}`);
    const warning = securityTxtWarning();
    // In GitHub Actions the warning becomes an annotation on the run.
    if (warning) console.log(process.env.GITHUB_ACTIONS === 'true' ? `::warning title=security.txt::${warning}` : `Warning: ${warning}`);
  }
  return { outDir, pages: written, env };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  await build();
}
