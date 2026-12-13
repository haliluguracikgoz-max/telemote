// Shared test helpers: a fresh build in a temporary folder and a small reader for the HTML we
// generate (our own markup, so a few regular expressions are enough; no parser dependency).

import { mkdtemp, readFile, readdir, rm } from 'node:fs/promises';
import { statSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';

import { build, ROOT } from '../build/build.mjs';
import { ORIGIN, languages, pages } from '../site.config.mjs';
import { pagePath } from '../build/lib/i18n.mjs';

export { ROOT, ORIGIN, languages, pages, pagePath };

/** Builds the site into a new temporary folder. Call `cleanup()` when done. */
export async function buildSite(siteOverrides = {}) {
  const outDir = await mkdtemp(path.join(os.tmpdir(), 'telemote-site-'));
  const result = await build({ outDir, siteOverrides, quiet: true });
  return { ...result, cleanup: () => rm(outDir, { recursive: true, force: true }) };
}

/** Every page of every language: { lang, page, urlPath, url, file }. */
export function allPages() {
  return languages.flatMap((language) =>
    pages.map((page) => {
      const urlPath = pagePath(page.id, language.code);
      return { lang: language.code, language, page, urlPath, url: ORIGIN + urlPath };
    }),
  );
}

/** The output file of a site-relative URL path, or null when nothing would be served. */
export function fileOf(outDir, urlPath) {
  const clean = decodeURI(urlPath.split('#')[0].split('?')[0]);
  const rel = clean.endsWith('/') ? `${clean}index.html` : clean;
  const file = path.join(outDir, ...rel.split('/').filter(Boolean));
  return statSync(file, { throwIfNoEntry: false })?.isFile() ? file : null;
}

export const readText = (file) => readFile(file, 'utf8');

/** Every file below a folder (relative paths with forward slashes). */
export async function listFiles(dir, base = dir) {
  const out = [];
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) out.push(...(await listFiles(full, base)));
    else out.push(path.relative(base, full).split(path.sep).join('/'));
  }
  return out;
}

const ENTITIES = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", nbsp: '\u00a0' };

export function decodeEntities(text) {
  return text.replace(/&(#x[0-9a-f]+|#[0-9]+|[a-z]+);/gi, (match, name) => {
    if (name[0] === '#') {
      const code = name[1].toLowerCase() === 'x' ? parseInt(name.slice(2), 16) : parseInt(name.slice(1), 10);
      return String.fromCodePoint(code);
    }
    return ENTITIES[name.toLowerCase()] ?? match;
  });
}

function parseAttributes(source) {
  const attributes = {};
  const re = /([^\s"'=<>/]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?/g;
  for (const m of source.matchAll(re)) {
    attributes[m[1].toLowerCase()] = decodeEntities(m[2] ?? m[3] ?? m[4] ?? '');
  }
  return attributes;
}

/** Start tags in document order: [{ name, attrs, index }]. `<script>`/`<style>` bodies are skipped. */
export function tags(source, name) {
  const body = source.replace(/<(script|style)\b([^>]*)>[\s\S]*?<\/\1>/gi, (m, tag, attributes) => `<${tag}${attributes}>`);
  const re = name ? new RegExp(`<(${name})(?=[\\s>/])([^>]*)>`, 'gi') : /<([a-zA-Z][a-zA-Z0-9-]*)(?=[\s>/])([^>]*)>/g;
  return [...body.matchAll(re)].map((m) => ({ name: m[1].toLowerCase(), attrs: parseAttributes(m[2]), index: m.index }));
}

/** `<meta>` content by name or property. */
export function meta(source, key) {
  const found = tags(source, 'meta').filter((t) => t.attrs.name === key || t.attrs.property === key);
  return found.map((t) => t.attrs.content);
}

/** `<link>` tags with a given rel. */
export const links = (source, rel) => tags(source, 'link').filter((t) => (t.attrs.rel ?? '').split(/\s+/).includes(rel));

/** Text content of the first element of a kind. */
export function textOf(source, name) {
  const m = source.match(new RegExp(`<${name}\\b[^>]*>([\\s\\S]*?)</${name}>`, 'i'));
  return m ? plainText(m[1]) : null;
}

/** Markup to plain text. */
export const plainText = (markup) =>
  decodeEntities(markup.replace(/<(script|style)\b[\s\S]*?<\/\1>/gi, ' ').replace(/<[^>]+>/g, ' '))
    .replace(/\s+/g, ' ')
    .trim();

/** Parsed JSON-LD blocks. */
export function jsonLd(source) {
  return [...source.matchAll(/<script type="application\/ld\+json">([\s\S]*?)<\/script>/g)].map((m) => JSON.parse(m[1]));
}

/** Every value of `id` attributes on the page. */
export const ids = (source) => tags(source).map((t) => t.attrs.id).filter((id) => id !== undefined);

/** URLs a tag points at (href, src and every srcset candidate). */
export function urlsOf(tag) {
  const urls = [];
  if (tag.attrs.href !== undefined) urls.push(tag.attrs.href);
  if (tag.attrs.src !== undefined) urls.push(tag.attrs.src);
  if (tag.attrs.srcset) urls.push(...tag.attrs.srcset.split(',').map((c) => c.trim().split(/\s+/)[0]));
  return urls;
}

/** Walks a content object and yields [path, string] for every string. */
export function* strings(value, at = []) {
  if (typeof value === 'string') yield [at.join('.'), value];
  else if (Array.isArray(value)) for (const [i, v] of value.entries()) yield* strings(v, [...at, i]);
  else if (value && typeof value === 'object') for (const [k, v] of Object.entries(value)) yield* strings(v, [...at, k]);
}

/** Placeholders, link targets and bold spans of a content string (sorted, for comparison). */
export function markupOf(text) {
  return {
    placeholders: [...text.matchAll(/\{([a-zA-Z]+)\}/g)].map((m) => m[1]).sort(),
    links: [...text.matchAll(/\]\(([^)\s]+)\)/g)].map((m) => m[1]).sort(),
    bold: [...text.matchAll(/\*\*(.+?)\*\*/g)].length,
  };
}
