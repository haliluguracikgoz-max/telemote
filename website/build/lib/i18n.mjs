// Languages, URLs and the small inline markup used in the content files.
//
// Content strings are plain text with four kinds of markup:
//   **bold**                     -> <strong>
//   [label](target)              -> a link; target is `page:<id>[#fragment]`, `#fragment`,
//                                   `mailto:...` or an `https://` URL
//   {name}                       -> a value from the placeholder table (escaped), or
//   {email}                      -> the support address as a mailto link
// Everything else is escaped, so content cannot inject HTML. A hyphenated word with a short part
// ("Wi-Fi", "e-mail", "6-digit") is kept on one line, so it never breaks after "Wi-" or "e-".

import { ORIGIN, defaultLanguage, languages, pages, site } from '../../site.config.mjs';
import { Raw, esc, raw } from './html.mjs';

export const langByCode = Object.fromEntries(languages.map((l) => [l.code, l]));
export const pageById = Object.fromEntries(pages.map((p) => [p.id, p]));

/** Site-relative URL of a page in a language: `/`, `/fr/`, `/support/`, `/fr/support/`. */
export function pagePath(pageId, lang) {
  const page = pageById[pageId];
  if (!page) throw new Error(`Unknown page "${pageId}"`);
  const language = langByCode[lang];
  if (!language) throw new Error(`Unknown language "${lang}"`);
  return language.prefix + page.path;
}

export const absoluteUrl = (path) => ORIGIN + path;

/** Loads the content of every language. */
export async function loadContent() {
  const entries = await Promise.all(
    languages.map(async ({ code }) => [code, (await import(`../../content/${code}.mjs`)).default]),
  );
  return Object.fromEntries(entries);
}

/** Placeholder values shared by every language (language-specific ones come from `meta`). */
export function placeholders(content) {
  return {
    appName: site.name,
    storeName: site.storeName,
    publisher: site.publisher.name,
    emailAddress: site.supportEmail,
    hours: String(site.pricing.freeHours),
    price: content.meta.price,
    minimumOS: site.minimumOS,
  };
}

const PLACEHOLDER = /\{([a-zA-Z]+)\}/g;

function fillPlaceholders(text, ctx) {
  return text.replace(PLACEHOLDER, (match, name) => {
    if (name === 'email') {
      return `<a href="mailto:${esc(site.supportEmail)}">${esc(site.supportEmail)}</a>`;
    }
    const value = ctx.values[name];
    if (value === undefined) throw new Error(`Unknown placeholder {${name}} in "${text}"`);
    // Trusted markup (for example a <time> element) is inserted as is; everything else is escaped.
    return value instanceof Raw ? value.value : esc(value);
  });
}

/** The context with extra placeholder values, for strings such as "Effective {date}". */
export const withValues = (ctx, values) => ({ ...ctx, values: { ...ctx.values, ...values } });

/** Resolves a link target from content into an href. */
export function resolveHref(target, ctx) {
  if (target.startsWith('page:')) {
    const [pageId, fragment] = target.slice(5).split('#');
    return pagePath(pageId, ctx.lang) + (fragment ? `#${fragment}` : '');
  }
  if (target.startsWith('#') || target.startsWith('mailto:') || target.startsWith('https://')) return target;
  throw new Error(`Unsupported link target "${target}"`);
}

/** Renders one content string to trusted inline HTML. */
export function inline(text, ctx) {
  if (typeof text !== 'string') throw new Error(`Expected a string, got ${JSON.stringify(text)}`);
  let out = esc(text);
  out = out.replace(/\*\*(.+?)\*\*/g, '<strong>$1</strong>');
  out = out.replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, (match, label, target) => {
    // The target was escaped with the rest; undo the escaping of `&` before resolving it.
    const href = resolveHref(target.replaceAll('&amp;', '&'), ctx);
    const external = href.startsWith('https://');
    return `<a href="${esc(href)}"${external ? ' rel="noopener"' : ''}>${label}</a>`;
  });
  out = fillPlaceholders(out, ctx);
  return raw(keepShortHyphenatedWords(out));
}

const HYPHENATED = /(?<![\p{L}\p{N}-])[\p{L}\p{N}]+(?:-[\p{L}\p{N}]+)+(?![\p{L}\p{N}-])/gu;

/** Wraps hyphenated words with a part of at most three characters in a no-break span (text only, not tags). */
function keepShortHyphenatedWords(htmlText) {
  return htmlText
    .split(/(<[^>]*>)/)
    .map((part, i) =>
      i % 2 === 1
        ? part
        : part.replace(HYPHENATED, (word) =>
            word.split('-').some((piece) => piece.length <= 3) ? `<span class="nobr">${word}</span>` : word,
          ),
    )
    .join('');
}

/** Plain text of a content string (for meta tags and JSON-LD). */
export function plain(text, ctx) {
  return text
    .replace(/\*\*(.+?)\*\*/g, '$1')
    .replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, '$1')
    .replace(PLACEHOLDER, (match, name) => {
      if (name === 'email') return site.supportEmail;
      const value = ctx.values[name];
      if (value === undefined) throw new Error(`Unknown placeholder {${name}} in "${text}"`);
      return String(value);
    });
}

/** The rendering context for one language. */
export function context(lang, content, extra = {}) {
  return { lang, content, language: langByCode[lang], values: placeholders(content), ...extra };
}

export { defaultLanguage, languages, pages };
