// The content files: every language has exactly the keys of English with the same placeholders,
// links and ids; translations are real; typography follows each language's rules; claims stay
// within what is true; the only email addresses anywhere are the project's role addresses.

import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { after, describe, test } from 'node:test';

import { loadContent } from '../build/lib/i18n.mjs';
import { ROOT, buildSite, languages, listFiles, markupOf, strings } from './helpers.mjs';

const content = await loadContent();
const en = content.en;
const enStrings = new Map(strings(en));

/** Structure without the text: keys, array lengths and value types. */
function shape(value) {
  if (Array.isArray(value)) return value.map(shape);
  if (value && typeof value === 'object') {
    return Object.fromEntries(Object.keys(value).sort().map((k) => [k, shape(value[k])]));
  }
  return typeof value;
}

/** Strings that may stay the same as in English: names, codes and a few universal labels. */
const SAME_EVERYWHERE = new Set(['Telemote', 'Samsung', 'LG', 'Roku', 'Android TV', 'Google TV', 'OK', 'CH']);
/** A bold label and a device menu path only ("**Roku:** Settings > Network > About."): a TV whose
 * menus are not available in a language keeps them in English there. */
const MENU_PATH = /^(\*\*[^*]+\*\*\s*)?[^>.]+( > [^>.]+)+\.?$/;
const words = (text) => text.replace(/\{[a-zA-Z]+\}|\]\([^)]*\)|[*[\]]/g, ' ').trim().split(/\s+/).filter(Boolean);

/** Removes link targets, URLs, placeholders and bold markers before checking punctuation. */
const prose = (text) =>
  text
    .replace(/\]\([^)]*\)/g, ']')
    .replace(/https?:\/\/\S+/g, ' ')
    .replace(/\{[a-zA-Z]+\}/g, 'X')
    .replace(/\*\*/g, '');

for (const { code } of languages) {
  describe(`content/${code}.mjs`, () => {
    const lang = content[code];
    const langStrings = new Map(strings(lang));

    test('has exactly the keys, arrays and types of the English content', () => {
      assert.deepEqual(shape(lang), shape(en));
    });

    test('keeps every placeholder, link target, bold span and id of the English text', () => {
      const problems = [];
      for (const [at, text] of enStrings) {
        const translated = langStrings.get(at);
        if (translated === undefined) continue;
        const a = markupOf(text);
        const b = markupOf(translated);
        if (JSON.stringify(a.placeholders) !== JSON.stringify(b.placeholders)) problems.push(`${at}: placeholders ${b.placeholders} != ${a.placeholders}`);
        if (JSON.stringify(a.links) !== JSON.stringify(b.links)) problems.push(`${at}: links ${b.links} != ${a.links}`);
        if (a.bold !== b.bold) problems.push(`${at}: ${b.bold} bold spans, English has ${a.bold}`);
        if (/(^|\.)id$/.test(at) && translated !== text) problems.push(`${at}: id "${translated}" != "${text}"`);
        if (!translated.trim()) problems.push(`${at}: empty`);
      }
      assert.deepEqual(problems, []);
    });

    test('uses typographic apostrophes and no stray whitespace', () => {
      const problems = [];
      for (const [at, text] of langStrings) {
        if (text.includes("'")) problems.push(`${at}: straight apostrophe in "${text}"`);
        if (text !== text.trim()) problems.push(`${at}: leading or trailing space`);
        if (/ {2,}/.test(text)) problems.push(`${at}: double space`);
        if (/\u2011/.test(text)) problems.push(`${at}: non-breaking hyphen (search engines and copy-paste dislike it)`);
      }
      assert.deepEqual(problems, []);
    });

    if (code !== 'en') {
      test('is translated', () => {
        const untranslated = [];
        for (const [at, text] of langStrings) {
          if (/(^|\.)id$/.test(at) || at.startsWith('meta.') || SAME_EVERYWHERE.has(text) || MENU_PATH.test(text)) continue;
          if (code === 'ar') {
            if (words(text).length >= 3 && !/[\u0600-\u06ff]/.test(text)) untranslated.push(`${at}: ${text}`);
          } else if (words(text).length >= 3 && text === enStrings.get(at)) {
            untranslated.push(`${at}: ${text}`);
          }
        }
        assert.deepEqual(untranslated, []);
      });
    }

    test('says "coming soon" only next to a store badge', () => {
      const phrase = lang.common.badges.comingSoon.toLowerCase();
      const uses = [...langStrings].filter(([, text]) => text.toLowerCase().includes(phrase)).map(([at]) => at);
      assert.deepEqual(uses, ['common.badges.comingSoon']);
    });

    if (code === 'fr') {
      test('follows French spacing: U+202F before ! ? ; and U+00A0 before : and inside guillemets', () => {
        const problems = [];
        for (const [at, text] of langStrings) {
          const t = prose(text);
          for (const m of t.matchAll(/([\s\S])([!?;])/g)) {
            if (m[1] !== '\u202f') problems.push(`${at}: "${m[2]}" not preceded by U+202F in "${text}"`);
          }
          for (const m of t.matchAll(/([\s\S]):(?!\d)/g)) {
            if (m[1] !== '\u00a0' && !/\d/.test(m[1])) problems.push(`${at}: ":" not preceded by U+00A0 in "${text}"`);
          }
          if (/«(?![\u00a0\u202f])/.test(t) || /(?<![\u00a0\u202f])»/.test(t)) problems.push(`${at}: guillemets without non-breaking spaces`);
          if (/ [!?;:»]/.test(t)) problems.push(`${at}: ordinary space before punctuation`);
        }
        assert.deepEqual(problems, []);
      });
    }

    if (code === 'es') {
      test('opens questions and exclamations with ¿ and ¡', () => {
        const problems = [];
        for (const [at, text] of langStrings) {
          const t = prose(text);
          if (t.includes('?') && !t.includes('¿')) problems.push(`${at}: ${text}`);
          if (t.includes('!') && !t.includes('¡')) problems.push(`${at}: ${text}`);
        }
        assert.deepEqual(problems, []);
      });
    }

    if (code === 'ar') {
      test('uses Arabic punctuation', () => {
        const problems = [];
        for (const [at, text] of langStrings) {
          const t = prose(text);
          if (/[\u0600-\u06ff][^\S\n]*\?/.test(t)) problems.push(`${at}: Latin "?" after Arabic text (use ؟)`);
          if (/[\u0600-\u06ff],/.test(t)) problems.push(`${at}: Latin "," after Arabic text (use ،)`);
        }
        assert.deepEqual(problems, []);
      });
    }
  });
}

test('the English copy makes no claims the brief rules out', () => {
  const banned = /\b(ratings?|rated|reviews?|testimonials?|stars?|trusted by|award|#1|number one|best|millions?|downloads)\b/i;
  const found = [...enStrings].filter(([, text]) => banned.test(text)).map(([at, text]) => `${at}: ${text}`);
  assert.deepEqual(found, []);
});

/** Role addresses of the project; no personal address may appear anywhere in the website. */
const ALLOWED_EMAILS = new Set(['support@telemote.help', 'login@telemote.help']);
const EMAIL = /[A-Z0-9._%+-]+@[A-Z0-9-]+(?:\.[A-Z0-9-]+)*\.[A-Z]{2,}/gi;
// Spelled out of pieces so this file does not contain it: a domain the project does not own.
const FOREIGN_DOMAIN = ['telemote', 'app'].join('.');
const TEXT_FILE = /\.(mjs|js|css|json|md|html|txt|svg|xml|yml|yaml|webmanifest)$|(^|\/)(_headers|_redirects|\.nvmrc|\.gitattributes)$/;

const built = await buildSite();
after(() => built.cleanup());
const sources = (await listFiles(ROOT))
  .filter((f) => !f.startsWith('dist/') && !f.startsWith('node_modules/') && TEXT_FILE.test(f))
  .map((f) => path.join(ROOT, f));
const outputs = (await listFiles(built.outDir)).filter((f) => TEXT_FILE.test(f)).map((f) => path.join(built.outDir, f));

describe('email addresses and domains', () => {
  test('only the project role addresses appear in sources and built files', async () => {
    const found = [];
    for (const file of [...sources, ...outputs]) {
      const text = await readFile(file, 'utf8');
      for (const m of text.matchAll(EMAIL)) {
        if (!ALLOWED_EMAILS.has(m[0].toLowerCase())) found.push(`${path.basename(file)}: ${m[0]}`);
      }
      if (text.includes(FOREIGN_DOMAIN)) found.push(`${path.basename(file)}: ${FOREIGN_DOMAIN}`);
    }
    assert.deepEqual(found, []);
  });

  test('no source file contains invisible line or paragraph separators', async () => {
    const found = [];
    for (const file of sources) {
      const text = await readFile(file, 'utf8');
      if (/[\u2028\u2029\ufeff]/.test(text)) found.push(path.relative(ROOT, file));
    }
    assert.deepEqual(found, []);
  });
});
