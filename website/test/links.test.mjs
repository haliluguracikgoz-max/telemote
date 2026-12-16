// Every link, image, script and stylesheet reference resolves; nothing loads from another site;
// the only outside links go to a short list of official pages; the only email is the support one.

import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { after, test } from 'node:test';

import { site } from '../site.config.mjs';
import { ORIGIN, ROOT, buildSite, fileOf, ids, listFiles, meta, readText, tags, urlsOf } from './helpers.mjs';

const built = await buildSite();
after(() => built.cleanup());

const htmlFiles = (await listFiles(built.outDir)).filter((f) => f.endsWith('.html'));
const docs = new Map();
for (const rel of htmlFiles) docs.set(rel, await readText(path.join(built.outDir, rel)));

/** The served URL path of an output file: `fr/support/index.html` -> `/fr/support/`. */
const urlPathOf = (rel) => `/${rel.replace(/index\.html$/, '')}`;
const docOfUrl = (urlPath) => {
  const clean = urlPath.split('#')[0];
  const rel = (clean.endsWith('/') ? `${clean}index.html` : clean).replace(/^\//, '');
  return docs.get(rel);
};

/** Hosts the site may link to (never load from). */
const EXTERNAL_HOSTS = new Set([
  'www.apple.com',
  'reportaproblem.apple.com',
  'play.google.com',
  'support.google.com',
  'www.dataprotection.ie',
]);

test('every internal link, image and script resolves, fragments included', () => {
  const problems = [];
  for (const [rel, doc] of docs) {
    const here = urlPathOf(rel);
    const pageIds = new Set(ids(doc));
    for (const tag of tags(doc)) {
      for (let url of urlsOf(tag)) {
        if (url.startsWith(ORIGIN)) url = url.slice(ORIGIN.length) || '/';
        if (url.startsWith('#')) {
          if (url === '#' || !pageIds.has(url.slice(1))) problems.push(`${here}: <${tag.name}> ${url} has no target`);
        } else if (url.startsWith('/')) {
          if (!fileOf(built.outDir, url)) {
            problems.push(`${here}: <${tag.name}> ${url} does not exist`);
            continue;
          }
          const fragment = url.split('#')[1];
          if (fragment !== undefined) {
            const target = docOfUrl(url);
            if (!target || !new Set(ids(target)).has(fragment)) problems.push(`${here}: ${url} has no #${fragment}`);
          }
        }
      }
    }
  }
  assert.deepEqual(problems, []);
});

test('nothing is loaded from another origin', () => {
  const problems = [];
  for (const [rel, doc] of docs) {
    for (const tag of tags(doc)) {
      if (tag.name === 'a') continue;
      // Canonical and hreflang links name this site's own pages by their absolute URL.
      const own = tag.name === 'link' && ['canonical', 'alternate'].includes(tag.attrs.rel);
      for (const url of urlsOf(tag)) {
        if (/^[a-z]+:/i.test(url) && !(own && url.startsWith(`${ORIGIN}/`))) {
          problems.push(`${rel}: <${tag.name}> loads ${url}`);
        }
      }
    }
    for (const key of ['og:image', 'twitter:image']) {
      for (const value of meta(doc, key)) assert.ok(value.startsWith(`${ORIGIN}/`), `${rel} ${key}`);
    }
  }
  assert.deepEqual(problems, []);
});

test('outside links are https, official and few; email links go to support only', () => {
  const problems = [];
  for (const [rel, doc] of docs) {
    for (const a of tags(doc, 'a')) {
      const href = a.attrs.href;
      assert.ok(href, `${rel}: <a> without href`);
      if (href.startsWith('mailto:')) {
        if (href !== `mailto:${site.supportEmail}`) problems.push(`${rel}: ${href}`);
      } else if (/^[a-z]+:/i.test(href)) {
        const url = new URL(href);
        if (url.protocol !== 'https:' || !EXTERNAL_HOSTS.has(url.host)) problems.push(`${rel}: ${href}`);
        if (!(a.attrs.rel ?? '').split(' ').includes('noopener')) problems.push(`${rel}: ${href} without rel=noopener`);
      }
    }
  }
  assert.deepEqual(problems, []);
});

test('the stylesheet and the script load nothing and store nothing', async () => {
  const css = await readFile(path.join(ROOT, 'src', 'site.css'), 'utf8');
  assert.ok(!/@import/i.test(css), 'no @import');
  assert.ok(!/url\(\s*['"]?(https?:|\/\/)/i.test(css), 'no outside url()');
  const js = await readFile(path.join(ROOT, 'src', 'site.js'), 'utf8');
  for (const pattern of [/fetch\s*\(/, /XMLHttpRequest/, /sendBeacon/, /WebSocket/, /document\.cookie/, /localStorage/, /sessionStorage/, /indexedDB/, /innerHTML/, /outerHTML/, /insertAdjacentHTML/, /eval\s*\(/, /new Function/, /https?:\/\//]) {
    assert.ok(!pattern.test(js), `site.js must not use ${pattern}`);
  }
});

test('the deletion script talks only to the two deletion endpoints, sends no cookies and writes no HTML', async () => {
  const js = await readFile(path.join(ROOT, 'src', 'delete-account.js'), 'utf8');
  for (const pattern of [/XMLHttpRequest/, /sendBeacon/, /WebSocket/, /EventSource/, /document\.cookie/, /localStorage/, /sessionStorage/, /indexedDB/, /caches\./, /innerHTML/, /outerHTML/, /insertAdjacentHTML/, /document\.write/, /eval\s*\(/, /new Function/, /https?:\/\//, /console\./]) {
    assert.ok(!pattern.test(js), `delete-account.js must not use ${pattern}`);
  }
  assert.equal(js.match(/fetch\(/g)?.length, 1, 'one fetch call');
  assert.match(js, /fetch\(api \+ path, options\)/, 'only to the API origin of the page');
  assert.match(js, /credentials: 'omit'/);
  assert.deepEqual(
    [...js.matchAll(/'(\/v1\/[^']*)'/g)].map((m) => m[1]).sort(),
    ['/v1/account/deletion/confirm', '/v1/account/deletion/start'],
  );
});

test('pages name their outside links in an allowlist that the content really uses', () => {
  const used = new Set();
  for (const doc of docs.values()) {
    for (const a of tags(doc, 'a')) if (a.attrs.href?.startsWith('https://')) used.add(new URL(a.attrs.href).host);
  }
  assert.deepEqual([...EXTERNAL_HOSTS].filter((h) => !used.has(h)), [], 'remove hosts no page links to');
});
