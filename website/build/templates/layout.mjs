// The document shell: <head> with every SEO tag, then skip link, header, main and footer.

import { site } from '../../site.config.mjs';
import { theme } from '../theme.mjs';
import { html, raw } from '../lib/html.mjs';
import { absoluteUrl, languages, pagePath } from '../lib/i18n.mjs';
import { jsonLd } from '../lib/seo.mjs';
import { footer, header } from './partials.mjs';

/** Tags every page carries: viewport, colors, icons, manifest, inline styles and the script. */
export function baseHead(env) {
  return html`<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="light dark">
<meta name="theme-color" content="${theme.light.bg}" media="(prefers-color-scheme: light)">
<meta name="theme-color" content="${theme.dark.bg}" media="(prefers-color-scheme: dark)">
<meta name="format-detection" content="telephone=no">
<link rel="icon" href="/favicon.ico" sizes="16x16 32x32 48x48">
<link rel="icon" href="${env.icons.small}" type="image/png" sizes="192x192">
<link rel="apple-touch-icon" href="${env.icons.apple}">
<link rel="manifest" href="/site.webmanifest">
<style>${raw(env.css)}</style>
<script src="${env.script}" defer></script>`;
}

/**
 * A full page. `graph` is the JSON-LD graph; `scripts` lists the URLs of scripts that only this
 * page needs.
 */
export function page({ ctx, env, pageId, title, description, body, graph, scripts = [] }) {
  const { language, lang } = ctx;
  const url = absoluteUrl(pagePath(pageId, lang));
  const ogImage = absoluteUrl(env.og[lang]);
  const imageAlt = ctx.content.common.stage.label;
  const appStoreUrl = env.site.stores.appStore.url;
  return `<!DOCTYPE html>
${html`<html lang="${lang}" dir="${language.dir}">
<head>
<meta charset="utf-8">
<title>${title}</title>
<meta name="description" content="${description}">
<link rel="canonical" href="${url}">
${languages.map((l) => html`<link rel="alternate" hreflang="${l.code}" href="${absoluteUrl(pagePath(pageId, l.code))}">\n`)}<link rel="alternate" hreflang="x-default" href="${absoluteUrl(pagePath(pageId, 'en'))}">
<meta name="robots" content="index, follow, max-image-preview:large">
${baseHead(env)}
${scripts.map((src) => html`<script src="${src}" defer></script>\n`)}<meta property="og:type" content="website">
<meta property="og:site_name" content="${site.name}">
<meta property="og:title" content="${title}">
<meta property="og:description" content="${description}">
<meta property="og:url" content="${url}">
<meta property="og:locale" content="${language.ogLocale}">
${languages.filter((l) => l.code !== lang).map((l) => html`<meta property="og:locale:alternate" content="${l.ogLocale}">\n`)}<meta property="og:image" content="${ogImage}">
<meta property="og:image:type" content="image/png">
<meta property="og:image:width" content="1200">
<meta property="og:image:height" content="630">
<meta property="og:image:alt" content="${imageAlt}">
<meta name="twitter:card" content="summary_large_image">
<meta name="twitter:title" content="${title}">
<meta name="twitter:description" content="${description}">
<meta name="twitter:image" content="${ogImage}">
<meta name="twitter:image:alt" content="${imageAlt}">
${appStoreUrl ? html`<meta name="apple-itunes-app" content="app-id=${site.appStoreId}">\n` : ''}<script type="application/ld+json">${raw(jsonLd(graph))}</script>
</head>
<body class="page-${pageId}">
<a class="skip-link" href="#main">${ctx.content.common.skipLink}</a>
${header(ctx, env, { pageId })}
<main id="main" tabindex="-1">
${body}
</main>
${footer(ctx, env, { pageId })}
</body>
</html>
`}`;
}
