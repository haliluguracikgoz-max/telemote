// Store badges: the official artwork for each language, App Store first, and two states driven by
// one config value per store: no URL -> "Coming soon" caption and no link; URL -> a plain link (and
// for the App Store, Apple's Smart App Banner and the install URL in structured data).

import assert from 'node:assert/strict';
import { after, describe, test } from 'node:test';

import { loadContent } from '../build/lib/i18n.mjs';
import { site } from '../site.config.mjs';
import { allPages, buildSite, fileOf, jsonLd, meta, plainText, readText, tags } from './helpers.mjs';

const STORE_URLS = {
  appStore: { url: `https://apps.apple.com/app/id${site.appStoreId}` },
  googlePlay: { url: 'https://play.google.com/store/apps/details?id=help.telemote.example' },
};

const content = await loadContent();
const soon = await buildSite();
const live = await buildSite({ stores: STORE_URLS });
after(() => Promise.all([soon.cleanup(), live.cleanup()]));

/** The badge lists of a page: [{ items: [{ link, img, soon, caption }] }]. */
function badgeLists(doc) {
  return [...doc.matchAll(/<ul class="badges[^"]*"[^>]*>([\s\S]*?)<\/ul>/g)].map((m) =>
    [...m[1].matchAll(/<li class="badge( is-soon)?">([\s\S]*?)<\/li>/g)].map((li) => ({
      soon: Boolean(li[1]),
      link: tags(li[2], 'a')[0]?.attrs.href ?? null,
      img: tags(li[2], 'img')[0].attrs,
      caption: plainText(li[2].match(/<span class="badge-caption">([\s\S]*?)<\/span>/)?.[1] ?? ''),
    })),
  );
}

for (const entry of allPages().filter((e) => ['home', 'support'].includes(e.page.id))) {
  describe(`${entry.urlPath} badges`, async () => {
    const before = await readText(fileOf(soon.outDir, entry.urlPath));
    const after_ = await readText(fileOf(live.outDir, entry.urlPath));
    const words = content[entry.lang].common.badges;

    test('use the official artwork of the language, App Store first', () => {
      const lists = badgeLists(before);
      assert.ok(lists.length >= 1);
      for (const items of lists) {
        assert.equal(items.length, 2);
        assert.ok(items[0].img.src.includes(`/badges/app-store-${entry.language.appleBadge}.`), items[0].img.src);
        assert.ok(items[1].img.src.includes(`/badges/google-play-${entry.language.googleBadge}.`), items[1].img.src);
        assert.equal(items[0].img.alt, words.appStore);
        assert.equal(items[1].img.alt, words.googlePlay);
      }
    });

    test('without store URLs: a caption, no link, no Smart App Banner', () => {
      for (const items of badgeLists(before)) {
        for (const item of items) {
          assert.ok(item.soon);
          assert.equal(item.link, null);
          assert.equal(item.caption, words.comingSoon);
        }
      }
      assert.equal(meta(before, 'apple-itunes-app').length, 0);
    });

    test('with store URLs: plain links to the listings and no caption', () => {
      for (const items of badgeLists(after_)) {
        assert.equal(items[0].link, STORE_URLS.appStore.url);
        assert.equal(items[1].link, STORE_URLS.googlePlay.url);
        for (const item of items) {
          assert.ok(!item.soon);
          assert.equal(item.caption, '');
        }
      }
      assert.ok(!after_.includes(words.comingSoon));
    });

    if (entry.page.id === 'home') {
      test('the App Store URL adds the Smart App Banner and the install URL', () => {
        assert.deepEqual(meta(after_, 'apple-itunes-app'), [`app-id=${site.appStoreId}`]);
        const app = (doc) => jsonLd(doc)[0]['@graph'].find((n) => n['@type'] === 'MobileApplication');
        assert.equal(app(before).installUrl, undefined);
        assert.equal(app(after_).installUrl, STORE_URLS.appStore.url);
      });
    }
  });
}
