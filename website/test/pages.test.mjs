// Every page in every language: language attributes, SEO tags, structured data, landmarks and
// the parts every page must carry (footer notices, language switcher).

import assert from 'node:assert/strict';
import path from 'node:path';
import { after, describe, test } from 'node:test';

import { context, loadContent, plain, withValues } from '../build/lib/i18n.mjs';
import { DELETION_MESSAGES } from '../build/templates/deletion.mjs';
import { site } from '../site.config.mjs';
import {
  ORIGIN,
  ROOT,
  allPages,
  buildSite,
  fileOf,
  ids,
  jsonLd,
  languages,
  links,
  meta,
  pagePath,
  plainText,
  readText,
  tags,
  textOf,
} from './helpers.mjs';

const built = await buildSite();
after(() => built.cleanup());

const content = await loadContent();
const entries = allPages();
const docs = new Map();
for (const entry of entries) {
  const file = fileOf(built.outDir, entry.urlPath);
  assert.ok(file, `${entry.urlPath} was not built`);
  docs.set(entry.urlPath, await readText(file));
}

/** Every key anywhere in a JSON-LD value. */
function keysDeep(value, out = new Set()) {
  if (Array.isArray(value)) value.forEach((v) => keysDeep(v, out));
  else if (value && typeof value === 'object') {
    for (const [k, v] of Object.entries(value)) {
      out.add(k);
      keysDeep(v, out);
    }
  }
  return out;
}

/** Classes that make an element a flex or grid container in site.css (one-class rules only). */
const LAYOUT_CLASSES = new Set(
  [...(await readText(path.join(ROOT, 'src', 'site.css'))).matchAll(/^\.([a-z][a-z0-9-]*)\s*\{[^}]*display:\s*(?:inline-)?(?:flex|grid)/gm)].map((m) => m[1]),
);

/** Tag and classes of the element around each `<span class="nobr">` of a page. */
function nobrParents(doc) {
  const VOID = new Set(['area', 'br', 'col', 'embed', 'hr', 'img', 'input', 'link', 'meta', 'source', 'track', 'wbr', 'path', 'circle', 'rect']);
  const stack = [];
  const parents = [];
  const body = doc.replace(/<(script|style)\b[^>]*>[\s\S]*?<\/\1>/gi, '');
  for (const [, close, name, attrs, selfClosing] of body.matchAll(/<(\/?)([a-zA-Z][a-zA-Z0-9-]*)([^>]*?)(\/?)>/g)) {
    const tag = name.toLowerCase();
    if (close) {
      while (stack.length && stack.pop().tag !== tag);
      continue;
    }
    const classes = (attrs.match(/class="([^"]*)"/)?.[1] ?? '').split(/\s+/).filter(Boolean);
    if (tag === 'span' && classes.includes('nobr')) parents.push(stack.at(-1));
    if (!VOID.has(tag) && !selfClosing) stack.push({ tag, classes });
  }
  return parents;
}

test('keeps no-break words inside text, never directly in a flex or grid box (its spaces would collapse)', () => {
  assert.ok(['button', 'link-button', 'text-link'].every((c) => LAYOUT_CLASSES.has(c)), 'reads the flex classes of site.css');
  const problems = [];
  for (const [urlPath, doc] of docs) {
    for (const parent of nobrParents(doc)) {
      const flex = parent.classes.filter((c) => LAYOUT_CLASSES.has(c));
      if (parent.tag === 'button' || flex.length) problems.push(`${urlPath}: <${parent.tag} class="${parent.classes.join(' ')}">`);
    }
  }
  assert.deepEqual(problems, []);
});

/** Whitespace as `plainText` leaves it (non-breaking spaces become plain spaces). */
const norm = (text) => text.replace(/\s+/g, ' ').trim();

const graphOf = (doc) => {
  const blocks = jsonLd(doc);
  assert.equal(blocks.length, 1, 'one JSON-LD block');
  assert.equal(blocks[0]['@context'], 'https://schema.org');
  return blocks[0]['@graph'];
};

for (const entry of entries) {
  const { lang, language, page, urlPath, url } = entry;
  const ctx = context(lang, content[lang]);

  describe(`${urlPath} (${page.id}, ${lang})`, () => {
    const doc = docs.get(urlPath);

    test('declares its language and direction', () => {
      const [root] = tags(doc, 'html');
      assert.equal(root.attrs.lang, lang);
      assert.equal(root.attrs.dir, language.dir);
      assert.match(doc, /^<!DOCTYPE html>/);
      assert.ok(doc.includes('<meta charset="utf-8">'));
    });

    test('has a title and a meta description of a useful length', () => {
      const title = textOf(doc, 'title');
      assert.ok(title && title.length >= 15 && title.length <= 65, `title length ${title?.length}: ${title}`);
      const [description] = meta(doc, 'description');
      assert.ok(
        description && description.length >= 70 && description.length <= 170,
        `description length ${description?.length}: ${description}`,
      );
      assert.equal(meta(doc, 'description').length, 1);
    });

    test('has a canonical URL and hreflang alternates for every language plus x-default', () => {
      const canonical = links(doc, 'canonical');
      assert.equal(canonical.length, 1);
      assert.equal(canonical[0].attrs.href, url);
      const alternates = links(doc, 'alternate').filter((l) => l.attrs.hreflang);
      const expected = languages.map((l) => [l.code, ORIGIN + pagePath(page.id, l.code)]);
      expected.push(['x-default', ORIGIN + pagePath(page.id, 'en')]);
      assert.deepEqual(
        alternates.map((l) => [l.attrs.hreflang, l.attrs.href]).sort(),
        expected.sort(),
      );
    });

    test('may be indexed', () => {
      const [robots] = meta(doc, 'robots');
      assert.ok(robots.includes('index') && !robots.includes('noindex'), robots);
    });

    test('has complete Open Graph and Twitter tags', () => {
      const one = (key) => {
        const values = meta(doc, key);
        assert.equal(values.length, 1, `${key} once`);
        assert.ok(values[0], `${key} has a value`);
        return values[0];
      };
      assert.equal(one('og:type'), 'website');
      assert.equal(one('og:site_name'), site.name);
      assert.equal(norm(one('og:title')), textOf(doc, 'title'));
      assert.equal(one('og:description'), meta(doc, 'description')[0]);
      assert.equal(one('og:url'), url);
      assert.equal(one('og:locale'), language.ogLocale);
      assert.deepEqual(
        meta(doc, 'og:locale:alternate').sort(),
        languages.filter((l) => l.code !== lang).map((l) => l.ogLocale).sort(),
      );
      const image = one('og:image');
      assert.ok(image.startsWith(`${ORIGIN}/assets/og/og-${lang}.`), image);
      assert.ok(fileOf(built.outDir, image.slice(ORIGIN.length)), `${image} exists`);
      assert.equal(one('og:image:type'), 'image/png');
      assert.equal(one('og:image:width'), '1200');
      assert.equal(one('og:image:height'), '630');
      one('og:image:alt');
      assert.equal(one('twitter:card'), 'summary_large_image');
      assert.equal(norm(one('twitter:title')), textOf(doc, 'title'));
      assert.equal(one('twitter:description'), meta(doc, 'description')[0]);
      assert.equal(one('twitter:image'), image);
      one('twitter:image:alt');
    });

    test('has icons, the manifest and theme colors', () => {
      assert.equal(links(doc, 'manifest')[0]?.attrs.href, '/site.webmanifest');
      assert.ok(links(doc, 'apple-touch-icon').length === 1);
      assert.ok(links(doc, 'icon').some((l) => l.attrs.href === '/favicon.ico'));
      assert.equal(meta(doc, 'theme-color').length, 2);
      assert.equal(meta(doc, 'viewport')[0], 'width=device-width, initial-scale=1');
    });

    test('has valid structured data without ratings or reviews', () => {
      const graph = graphOf(doc);
      const types = graph.map((n) => n['@type']);
      assert.ok(types.includes('WebSite'), 'WebSite');
      assert.ok(types.includes('Person'), 'Person (publisher)');
      const forbidden = ['aggregateRating', 'review', 'reviews', 'ratingValue'];
      const keys = keysDeep(graph);
      for (const key of forbidden) assert.ok(!keys.has(key), `no ${key}`);
      for (const node of graph) {
        for (const key of ['url', '@id']) {
          const value = node[key];
          if (typeof value === 'string' && value.startsWith(ORIGIN)) {
            assert.ok(fileOf(built.outDir, value.slice(ORIGIN.length)), `${value} resolves`);
          }
        }
      }
      if (page.id === 'home') {
        const app = graph.find((n) => n['@type'] === 'MobileApplication');
        assert.ok(app, 'MobileApplication');
        assert.equal(app.name, site.storeName);
        assert.equal(app.operatingSystem, `iOS ${site.minimumOS} or later`);
        assert.equal(app.applicationCategory, 'UtilitiesApplication');
        assert.equal(app.offers.price, site.pricing.amount);
        assert.equal(app.offers.priceCurrency, site.pricing.currency);
        // The app itself ships in every site language.
        assert.deepEqual(app.inLanguage, languages.map((l) => l.code));
      }
      if (page.id === 'home' || page.id === 'support') {
        const faq = graph.find((n) => n['@type'] === 'FAQPage');
        assert.ok(faq, 'FAQPage');
        const rendered = tags(doc, 'details').filter((t) => t.attrs.class === 'faq-item').length;
        assert.equal(faq.mainEntity.length, rendered, 'FAQ data matches the questions on the page');
        for (const q of faq.mainEntity) {
          assert.equal(q['@type'], 'Question');
          assert.ok(q.name && q.acceptedAnswer?.text, 'question and answer text');
        }
      }
      if (page.legal) {
        const webPage = graph.find((n) => n['@type'] === 'WebPage');
        assert.equal(webPage.datePublished ?? webPage.dateModified, site.dates[page.id]);
      }
    });

    test('has one h1, headings in order and unique ids', () => {
      const headings = [...doc.matchAll(/<h([1-6])\b/g)].map((m) => Number(m[1]));
      assert.equal(headings.filter((h) => h === 1).length, 1, 'one h1');
      assert.equal(headings[0], 1, 'the h1 comes first');
      for (let i = 1; i < headings.length; i++) {
        assert.ok(headings[i] <= headings[i - 1] + 1, `heading level jumps from h${headings[i - 1]} to h${headings[i]}`);
      }
      const all = ids(doc);
      assert.deepEqual(all.filter((id, i) => all.indexOf(id) !== i), [], 'duplicate ids');
    });

    test('has landmarks and a skip link to the main content', () => {
      assert.equal(tags(doc, 'main').length, 1);
      assert.equal(tags(doc, 'main')[0].attrs.id, 'main');
      assert.equal(tags(doc, 'header').filter((t) => t.attrs.class?.includes('site-header')).length, 1);
      assert.equal(tags(doc, 'footer').length, 1);
      const firstLink = tags(doc, 'a')[0];
      assert.equal(firstLink.attrs.href, '#main');
      assert.ok(firstLink.attrs.class.includes('skip-link'));
    });

    test('has the footer notices and copyright', () => {
      const text = plainText(doc);
      const footer = ctx.content.common.footer;
      const values = withValues(ctx, { year: String(site.copyrightYear) });
      for (const key of ['disclaimer', 'apple', 'google', 'copyright']) {
        assert.ok(text.includes(norm(plain(footer[key], values))), `footer ${key}`);
      }
    });

    test('links to the same page in every language', () => {
      const switcher = tags(doc, 'a').filter((t) => t.attrs.hreflang && t.attrs.lang);
      for (const l of languages) {
        const link = switcher.find((t) => t.attrs.hreflang === l.code);
        assert.ok(link, `link to ${l.code}`);
        assert.equal(link.attrs.href, pagePath(page.id, l.code));
      }
      const current = switcher.filter((t) => t.attrs['aria-current']);
      assert.ok(current.length >= 1 && current.every((t) => t.attrs.hreflang === lang), 'current language marked');
    });

    test('images have a size, alt text and load lazily below the fold', () => {
      const images = tags(doc, 'img');
      assert.ok(images.length > 0);
      for (const img of images) {
        assert.ok(img.attrs.width && img.attrs.height, `${img.attrs.src} has width and height`);
        assert.ok(img.attrs.alt !== undefined, `${img.attrs.src} has alt`);
      }
      const footerAt = doc.indexOf('<footer');
      const foldAt = page.id === 'home' ? doc.indexOf('id="how"') : footerAt;
      assert.ok(foldAt > 0);
      for (const img of images.filter((i) => i.index > foldAt)) {
        assert.equal(img.attrs.loading, 'lazy', `${img.attrs.src} below the fold is lazy`);
      }
    });

    test('runs no inline script and no inline event handlers', () => {
      const scripts = tags(doc, 'script');
      for (const s of scripts) {
        if (s.attrs.type === 'application/ld+json') continue;
        assert.ok(s.attrs.src?.startsWith('/assets/js/'), `script ${s.attrs.src}`);
        assert.ok('defer' in s.attrs, 'deferred');
      }
      assert.equal(scripts.filter((s) => s.attrs.src).length, page.id === 'deleteAccount' ? 2 : 1);
      for (const t of tags(doc)) {
        for (const name of Object.keys(t.attrs)) assert.ok(!name.startsWith('on'), `<${t.name} ${name}>`);
        for (const value of Object.values(t.attrs)) assert.ok(!/^\s*javascript:/i.test(value), `<${t.name}> javascript: URL`);
      }
      for (const name of ['iframe', 'object', 'embed', 'base']) assert.equal(tags(doc, name).length, 0, `no <${name}>`);
      if (page.id !== 'deleteAccount') assert.equal(tags(doc, 'form').length, 0, 'no <form>');
    });

    if (page.id === 'deleteAccount') {
      test('holds the deletion form, hidden until its script shows it and never submitted by the browser', () => {
        const [root] = tags(doc, 'div').filter((t) => 'data-deletion' in t.attrs);
        assert.ok(root, 'the form block');
        assert.equal(root.attrs['data-api'], site.apiOrigin);
        assert.match(site.apiOrigin, /^https:\/\/[a-z0-9.-]+$/);
        assert.equal(root.attrs['data-locale'], lang);
        assert.equal(root.attrs['data-date-locale'], content[lang].meta.dateLocale);
        const scripts = tags(doc, 'script').filter((s) => s.attrs.src);
        assert.ok(scripts.some((s) => /^\/assets\/js\/delete-account\.[0-9a-f]+\.js$/.test(s.attrs.src)), 'loads its script');

        const [fallback] = tags(doc, 'p').filter((t) => 'data-fallback' in t.attrs);
        assert.ok(fallback && !('hidden' in fallback.attrs), 'the no-script text shows by default');
        const forms = tags(doc, 'form');
        assert.deepEqual(forms.map((f) => f.attrs['data-step']), ['email', 'code']);
        for (const form of forms) {
          assert.ok('hidden' in form.attrs && 'novalidate' in form.attrs, `form ${form.attrs['data-step']} hidden, novalidate`);
          // Never a GET that would put the address in a URL; the CSP (form-action 'none') blocks it anyway.
          assert.equal(form.attrs.method, 'post');
          assert.equal(form.attrs.action, undefined);
        }
        const [done] = tags(doc, 'div').filter((t) => t.attrs['data-step'] === 'done');
        assert.ok(done && 'hidden' in done.attrs);

        const labels = new Set(tags(doc, 'label').map((l) => l.attrs.for));
        const inputs = tags(doc, 'input');
        assert.deepEqual(inputs.map((i) => i.attrs.name), ['email', 'code']);
        for (const input of inputs) {
          assert.ok(labels.has(input.attrs.id), `a label for #${input.attrs.id}`);
          assert.equal(input.attrs.dir, 'ltr', 'addresses and codes read left to right');
          for (const id of input.attrs['aria-describedby'].split(' ')) assert.ok(ids(doc).includes(id), `#${id} exists`);
        }
        assert.equal(inputs[0].attrs.type, 'email');
        assert.equal(inputs[0].attrs.autocomplete, 'email');
        assert.equal(inputs[1].attrs.autocomplete, 'one-time-code');
        assert.equal(inputs[1].attrs.inputmode, 'numeric');
      });

      test('has a message for every case the script handles, and no other', async () => {
        const script = await readText(path.join(ROOT, 'src', 'delete-account.js'));
        const used = new Set([...script.matchAll(/say\(\w+, '([a-zA-Z]+)'/g)].map((m) => m[1]));
        for (const m of script.matchAll(/'([a-zA-Z]+)' : '([a-zA-Z]+)'/g)) used.add(m[1]).add(m[2]);
        const shown = tags(doc, 'p').filter((t) => t.attrs['data-message']).map((t) => t.attrs['data-message']);
        assert.deepEqual([...shown].sort(), [...used].sort());
        assert.deepEqual(Object.keys(DELETION_MESSAGES).sort(), [...used].sort());
      });
    }

    if (page.id === 'home') {
      test('keeps the drawing of the TV and phone left-to-right', () => {
        const stage = tags(doc, 'div').find((t) => t.attrs.class?.split(' ').includes('stage'));
        assert.ok(stage.attrs.class.split(' ').includes('physical'));
        assert.equal(stage.attrs.role, 'img');
        assert.ok(stage.attrs['aria-label']);
      });

      test('states the price and the free hours', () => {
        const text = plainText(doc);
        assert.ok(text.includes(norm(content[lang].meta.price)), 'price');
        assert.ok(text.includes(String(site.pricing.freeHours)), 'free hours');
      });
    }
  });
}

test('titles and descriptions are unique across all pages and languages', () => {
  const titles = [...docs.values()].map((d) => textOf(d, 'title'));
  const descriptions = [...docs.values()].map((d) => meta(d, 'description')[0]);
  assert.deepEqual(titles.filter((t, i) => titles.indexOf(t) !== i), [], 'duplicate titles');
  assert.deepEqual(descriptions.filter((t, i) => descriptions.indexOf(t) !== i), [], 'duplicate descriptions');
});

const notFound = await readText(fileOf(built.outDir, '/404.html'));

describe('404 page', () => {
  const doc = notFound;

  test('is not indexed and has no canonical URL', () => {
    assert.equal(meta(doc, 'robots')[0], 'noindex');
    assert.equal(links(doc, 'canonical').length, 0);
  });

  test('has a variant for every language; only English is shown before the script runs', () => {
    const variants = tags(doc).filter((t) => t.attrs['data-nf-lang']);
    assert.deepEqual(variants.map((v) => v.attrs['data-nf-lang']).sort(), languages.map((l) => l.code).sort());
    for (const v of variants) {
      const language = languages.find((l) => l.code === v.attrs['data-nf-lang']);
      assert.equal(v.attrs.lang, language.code);
      assert.equal(v.attrs['data-dir'], language.dir);
      assert.ok(v.attrs['data-title']);
      assert.equal('hidden' in v.attrs, language.code !== 'en', `${language.code} hidden`);
    }
  });

  test('links to the home page of every language', () => {
    const hrefs = tags(doc, 'a').map((a) => a.attrs.href);
    for (const l of languages) assert.ok(hrefs.includes(pagePath('home', l.code)), l.code);
  });

  test('has one h1 per language variant and one main landmark', () => {
    assert.equal([...doc.matchAll(/<h1\b/g)].length, languages.length);
    assert.equal(tags(doc, 'main').length, 1);
  });
});
