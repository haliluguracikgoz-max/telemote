// The files around the pages: sitemap, robots.txt, security.txt, the web app manifest, the host's
// _headers and _redirects, the icons and the social preview images.

import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { after, describe, test } from 'node:test';

import { assetHeaders, securityHeaders, securityTxtWarning } from '../build/build.mjs';
import { decodePng } from '../build/lib/png.mjs';
import { site } from '../site.config.mjs';
import { ORIGIN, allPages, buildSite, fileOf, languages, listFiles, pagePath, readText } from './helpers.mjs';

const built = await buildSite();
after(() => built.cleanup());
const out = (rel) => path.join(built.outDir, ...rel.split('/'));
const files = await listFiles(built.outDir);

test('the root files exist', () => {
  for (const rel of [
    'index.html',
    '404.html',
    'robots.txt',
    'sitemap.xml',
    'site.webmanifest',
    'favicon.ico',
    'apple-touch-icon.png',
    '.well-known/security.txt',
    '_headers',
    '_redirects',
  ]) {
    assert.ok(files.includes(rel), rel);
  }
});

test('every asset name carries a content fingerprint', () => {
  const assets = files.filter((f) => f.startsWith('assets/'));
  assert.ok(assets.length > 0);
  for (const f of assets) assert.match(f, /\.[0-9a-f]{10}\.[a-z0-9]+$/, f);
});

describe('sitemap.xml', async () => {
  const xml = await readText(out('sitemap.xml'));
  const urls = [...xml.matchAll(/<url>([\s\S]*?)<\/url>/g)].map((m) => m[1]);

  test('lists every page of every language once, with its alternates', () => {
    const expected = allPages();
    assert.equal(urls.length, expected.length);
    const locs = urls.map((u) => u.match(/<loc>([^<]+)<\/loc>/)[1]);
    assert.deepEqual([...locs].sort(), expected.map((e) => e.url).sort());
    for (const u of urls) {
      const loc = u.match(/<loc>([^<]+)<\/loc>/)[1];
      const entry = expected.find((e) => e.url === loc);
      assert.match(u, /<lastmod>\d{4}-\d{2}-\d{2}<\/lastmod>/);
      const alternates = [...u.matchAll(/<xhtml:link rel="alternate" hreflang="([^"]+)" href="([^"]+)"\/>/g)].map((m) => [m[1], m[2]]);
      const want = languages.map((l) => [l.code, ORIGIN + pagePath(entry.page.id, l.code)]);
      want.push(['x-default', ORIGIN + pagePath(entry.page.id, 'en')]);
      assert.deepEqual(alternates.sort(), want.sort(), loc);
    }
  });

  test('is well-formed enough for crawlers', () => {
    assert.ok(xml.startsWith('<?xml version="1.0" encoding="UTF-8"?>'));
    assert.ok(xml.includes('xmlns="http://www.sitemaps.org/schemas/sitemap/0.9"'));
    assert.ok(xml.includes('xmlns:xhtml="http://www.w3.org/1999/xhtml"'));
    assert.ok(!/&(?!amp;|lt;|gt;|quot;|apos;)/.test(xml), 'escaped ampersands');
  });
});

test('robots.txt allows everything and names the sitemap', async () => {
  const robots = await readText(out('robots.txt'));
  assert.match(robots, /^User-agent: \*$/m);
  assert.match(robots, /^Allow: \/$/m);
  assert.ok(!/^Disallow: \/\s*$/m.test(robots));
  assert.match(robots, new RegExp(`^Sitemap: ${ORIGIN}/sitemap.xml$`, 'm'));
});

test('security.txt follows RFC 9116 and expires less than a year ahead', async (t) => {
  const text = await readText(out('.well-known/security.txt'));
  assert.match(text, new RegExp(`^Contact: mailto:${site.supportEmail}$`, 'm'));
  assert.match(text, new RegExp(`^Canonical: ${ORIGIN}/.well-known/security.txt$`, 'm'));
  const expires = text.match(/^Expires: (.+)$/m)[1];
  assert.equal(new Date(expires).toISOString(), expires, 'Expires is an ISO 8601 date and time in UTC');
  assert.ok(new Date(expires) - Date.now() <= 366 * 86400000, 'Expires should be less than a year away');
  // Close to the date (or past it) this warns instead of failing.
  const warning = securityTxtWarning(expires);
  if (warning) t.diagnostic(`Warning: ${warning}`);
});

test('the web app manifest is valid and its icons exist at their sizes', async () => {
  const manifest = JSON.parse(await readText(out('site.webmanifest')));
  assert.equal(manifest.name, site.storeName);
  assert.equal(manifest.short_name, site.name);
  assert.equal(manifest.start_url, '/');
  assert.ok(manifest.description.length > 20);
  assert.ok(manifest.icons.some((i) => i.purpose === 'maskable'));
  for (const icon of manifest.icons) {
    const file = fileOf(built.outDir, icon.src);
    assert.ok(file, icon.src);
    const { width, height } = decodePng(await readFile(file));
    assert.equal(`${width}x${height}`, icon.sizes, icon.src);
  }
});

/** Parses Netlify-style `_headers`: { pattern: { name: value } }. */
function parseHeaders(text) {
  const rules = {};
  let current = null;
  for (const line of text.split('\n')) {
    if (!line.trim()) continue;
    if (!/^\s/.test(line)) rules[(current = line.trim())] = {};
    else {
      const at = line.indexOf(':');
      rules[current][line.slice(0, at).trim()] = line.slice(at + 1).trim();
    }
  }
  return rules;
}

describe('_headers', async () => {
  const rules = parseHeaders(await readText(out('_headers')));

  test('sends the security headers with every response', () => {
    assert.deepEqual(rules['/*'], securityHeaders);
  });

  test('has a strict content security policy', () => {
    const csp = Object.fromEntries(
      rules['/*']['Content-Security-Policy'].split(';').map((d) => {
        const [name, ...values] = d.trim().split(/\s+/);
        return [name, values.join(' ')];
      }),
    );
    assert.equal(csp['default-src'], "'none'");
    assert.equal(csp['script-src'], "'self'", 'no inline or eval scripts');
    assert.equal(csp['frame-ancestors'], "'none'");
    assert.equal(csp['object-src'], "'none'");
    assert.equal(csp['base-uri'], "'none'");
    assert.equal(csp['form-action'], "'none'");
    assert.equal(csp['connect-src'], site.apiOrigin, 'only the deletion form connects, to our API');
    assert.ok(!/unsafe-eval/.test(rules['/*']['Content-Security-Policy']));
    assert.ok('upgrade-insecure-requests' in csp);
  });

  test('pins HTTPS for a year and blocks framing and sniffing', () => {
    const headers = rules['/*'];
    const maxAge = Number(headers['Strict-Transport-Security'].match(/max-age=(\d+)/)[1]);
    assert.ok(maxAge >= 31536000);
    assert.equal(headers['X-Content-Type-Options'], 'nosniff');
    assert.equal(headers['X-Frame-Options'], 'DENY');
    assert.ok(headers['Referrer-Policy']);
    assert.ok(headers['Permissions-Policy'].includes('camera=()'));
  });

  test('lets browsers keep fingerprinted assets for a year', () => {
    assert.deepEqual(rules['/assets/*'], assetHeaders);
    assert.match(assetHeaders['Cache-Control'], /max-age=31536000/);
    assert.match(assetHeaders['Cache-Control'], /immutable/);
  });
});

describe('_redirects', async () => {
  const rules = (await readText(out('_redirects')))
    .split('\n')
    .filter(Boolean)
    .map((line) => line.split(/\s+/));

  test('every rule is a permanent redirect to a page that exists', () => {
    for (const [from, to, status] of rules) {
      assert.equal(status, '301', from);
      assert.ok(fileOf(built.outDir, to), `${from} -> ${to}`);
    }
  });

  test('no rule hides a real file, repeats, or chains to another rule', () => {
    const froms = rules.map(([from]) => from);
    assert.deepEqual(froms.filter((f, i) => froms.indexOf(f) !== i), [], 'duplicates');
    for (const [from, to] of rules) {
      assert.equal(fileOf(built.outDir, from), null, `${from} is a real file`);
      assert.ok(!froms.includes(to), `${from} -> ${to} chains`);
    }
  });

  test('short paths of every language reach their page', () => {
    for (const l of languages.filter((x) => x.prefix)) {
      assert.ok(rules.some(([from, to]) => from === l.prefix && to === `${l.prefix}/`), l.code);
      assert.ok(rules.some(([from, to]) => from === `${l.prefix}/privacy` && to === pagePath('privacy', l.code)), l.code);
    }
    assert.ok(rules.some(([from, to]) => from === '/security.txt' && to === '/.well-known/security.txt'));
  });
});

describe('images', () => {
  const png = async (rel) => decodePng(await readFile(out(rel)));
  const asset = (name) => {
    const [base, ext] = name.split('.');
    const found = files.find((f) => f.startsWith(`assets/${base}.`) && f.endsWith(`.${ext}`));
    assert.ok(found, name);
    return found;
  };

  test('social preview images are 1200x630 for every language', async () => {
    for (const l of languages) {
      const { width, height } = await png(asset(`og/og-${l.code}.png`));
      assert.equal(`${width}x${height}`, '1200x630', l.code);
    }
  });

  test('app icons have their sizes; the Apple and maskable icons are opaque squares', async () => {
    const sizes = {
      'icons/apple-touch-icon.png': 180,
      'icons/icon-192.png': 192,
      'icons/icon-512.png': 512,
      'icons/icon-maskable-512.png': 512,
      'icons/logo-68.png': 68,
      'icons/logo-102.png': 102,
      'icons/logo-176.png': 176,
      'icons/logo-264.png': 264,
    };
    for (const [name, size] of Object.entries(sizes)) {
      const image = await png(asset(name));
      assert.equal(image.width, size, name);
      assert.equal(image.height, size, name);
    }
    for (const name of ['icons/apple-touch-icon.png', 'icons/icon-maskable-512.png']) {
      const image = await png(asset(name));
      assert.equal(image.alpha(0, 0), 255, `${name} corner`);
    }
    const rounded = await png(asset('icons/logo-68.png'));
    assert.equal(rounded.alpha(0, 0), 0, 'the logo has rounded corners');
    const touch = await png('apple-touch-icon.png');
    assert.equal(touch.width, 180);
  });

  test('favicon.ico holds 16, 32 and 48 pixel PNG images', async () => {
    const ico = await readFile(out('favicon.ico'));
    assert.equal(ico.readUInt16LE(0), 0);
    assert.equal(ico.readUInt16LE(2), 1);
    const count = ico.readUInt16LE(4);
    const sizes = [];
    for (let i = 0; i < count; i++) {
      const entry = 6 + i * 16;
      const size = ico[entry] || 256;
      const length = ico.readUInt32LE(entry + 8);
      const offset = ico.readUInt32LE(entry + 12);
      const image = decodePng(ico.subarray(offset, offset + length));
      assert.equal(image.width, size);
      sizes.push(size);
    }
    assert.deepEqual(sizes.sort((a, b) => a - b), [16, 32, 48]);
  });
});
