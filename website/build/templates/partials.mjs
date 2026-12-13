// Parts shared by every page: header, language menu, footer and the store badges.

import { site } from '../../site.config.mjs';
import { html, raw } from '../lib/html.mjs';
import { inline, languages, pagePath } from '../lib/i18n.mjs';
import { icon } from './visuals.mjs';

const homeAnchor = (ctx, fragment) => `${pagePath('home', ctx.lang)}#${fragment}`;

/** The app icon (decorative: it always sits next to the name or a heading). */
export function logo(env, { size = 34, lazy = false } = {}) {
  const src = (n) => env.assets.url(`icons/logo-${n}.png`);
  return html`<img class="logo-mark" src="${src(68)}" srcset="${src(68)} 68w, ${src(102)} 102w, ${src(176)} 176w, ${src(264)} 264w" sizes="${size}px" width="${size}" height="${size}" alt=""${lazy ? raw(' loading="lazy"') : ''} decoding="async">`;
}

/** The logo and name, linking to the home page of the language. */
export function brand(ctx, env) {
  return html`<a class="brand" href="${pagePath('home', ctx.lang)}" aria-label="${ctx.content.common.homeLabel}">${logo(env)}<span class="brand-name">${site.name}</span></a>`;
}

/** Plain links to the same page in every language (no automatic redirects). */
export function languageLinks(ctx, pageId, { className = 'menu-list' } = {}) {
  return html`<ul class="${className}">${languages.map(
    (l) => html`<li><a href="${pagePath(pageId, l.code)}" hreflang="${l.code}" lang="${l.code}"${l.code === ctx.lang ? raw(' aria-current="true"') : ''}>${l.name}${l.code === ctx.lang ? icon('check') : ''}</a></li>`,
  )}</ul>`;
}

export function languageMenu(ctx, pageId) {
  const c = ctx.content.common.language;
  return html`<details class="menu lang-menu" data-menu>
<summary class="menu-button">${icon('globe')}<span class="sr-only">${c.label}: </span><span class="lang-current">${ctx.language.name}</span>${icon('chevronDown', { className: 'icon chevron' })}</summary>
<div class="menu-panel">
<p class="menu-title" aria-hidden="true">${c.choose}</p>
${languageLinks(ctx, pageId)}
</div>
</details>`;
}

export function header(ctx, env, { pageId }) {
  const n = ctx.content.common.nav;
  const links = [
    ['features', homeAnchor(ctx, 'features'), n.features],
    ['how', homeAnchor(ctx, 'how'), n.how],
    ['pricing', homeAnchor(ctx, 'pricing'), n.pricing],
    ['support', pagePath('support', ctx.lang), n.support],
  ];
  const list = (className) =>
    html`<ul class="${className}">${links.map(
      ([id, href, label]) => html`<li><a href="${href}"${id === 'support' && pageId === 'support' ? raw(' aria-current="page"') : ''}>${label}</a></li>`,
    )}</ul>`;
  return html`<header class="site-header" data-header>
<div class="container header-inner">
${brand(ctx, env)}
<nav class="nav-desktop" aria-label="${n.label}">${list('nav-list')}</nav>
<div class="header-actions">
${languageMenu(ctx, pageId)}
<a class="button button-small header-cta" href="${homeAnchor(ctx, 'download')}">${n.getApp}</a>
<details class="menu nav-mobile" data-menu>
<summary class="menu-button icon-button"><span class="sr-only">${n.menu}</span>${icon('menu', { className: 'icon icon-open' })}${icon('close', { className: 'icon icon-close' })}</summary>
<nav class="menu-panel" aria-label="${n.label}">${list('menu-list')}<a class="button menu-cta" href="${homeAnchor(ctx, 'download')}">${n.getApp}</a></nav>
</details>
</div>
</div>
</header>`;
}

export function footer(ctx, env, { pageId }) {
  const c = ctx.content.common;
  const f = c.footer;
  const n = c.nav;
  const p = c.pageNames;
  const col = (title, items) =>
    html`<div class="footer-col"><h2>${title}</h2><ul>${items.map(([href, label]) => html`<li><a href="${href}">${label}</a></li>`)}</ul></div>`;
  return html`<footer class="site-footer">
<div class="container">
<div class="footer-grid">
<div class="footer-brand">${brand(ctx, env)}<p>${f.tagline}</p></div>
${col(f.product, [
  [homeAnchor(ctx, 'features'), n.features],
  [homeAnchor(ctx, 'how'), n.how],
  [homeAnchor(ctx, 'pricing'), n.pricing],
  [homeAnchor(ctx, 'download'), n.getApp],
])}
${col(f.help, [
  [pagePath('support', ctx.lang), p.support],
  [homeAnchor(ctx, 'faq'), f.faq],
  [`mailto:${site.supportEmail}`, f.contact],
])}
${col(f.legal, [
  [pagePath('privacy', ctx.lang), p.privacy],
  [pagePath('terms', ctx.lang), p.terms],
  [pagePath('deleteAccount', ctx.lang), p.deleteAccount],
])}
<div class="footer-col"><h2>${f.languages}</h2>${languageLinks(ctx, pageId, { className: 'footer-languages' })}</div>
</div>
<div class="footer-legal">
<p>${f.disclaimer}</p>
<p>${f.apple} ${f.google}</p>
<p>${inline(f.copyright, { ...ctx, values: { ...ctx.values, year: String(site.copyrightYear) } })}</p>
</div>
</div>
</footer>`;
}

const fixed = (n) => Number(n.toFixed(4));

/**
 * The official store badges. Apple's badge has no padding; Google's file carries transparent
 * padding, so its visible artwork is cropped to the same height as Apple's (both guides ask for
 * badges of equal size and clear space of a quarter of the badge height around them; the CSS
 * keeps that space). While a store has no URL in site.config.mjs, its badge shows a "Coming soon"
 * caption and no link.
 */
export function badges(ctx, env, { lazy = false, align = 'start', size = 'large' } = {}) {
  const b = ctx.content.common.badges;
  const apple = env.badges.apple[ctx.language.appleBadge];
  const google = env.badges.google[ctx.language.googleBadge];
  const loading = lazy ? raw(' loading="lazy"') : '';
  const box = google.box;
  const googleVars = `--vw:${fixed(box.width / box.height)};--fw:${fixed(google.width / box.height)};--fx:${fixed(-box.x / box.height)};--fy:${fixed(-box.y / box.height)}`;
  const items = [
    {
      key: 'apple',
      url: env.site.stores.appStore.url,
      art: html`<span class="badge-art badge-apple"><img src="${apple.url}" width="${Math.round(apple.width)}" height="${Math.round(apple.height)}" alt="${b.appStore}"${loading} decoding="async"></span>`,
    },
    {
      key: 'google',
      url: env.site.stores.googlePlay.url,
      art: html`<span class="badge-art badge-google" style="${googleVars}"><img src="${google.url}" width="${google.width}" height="${google.height}" alt="${b.googlePlay}"${loading} decoding="async"></span>`,
    },
  ];
  return html`<ul class="badges badges-${size} badges-${align}" aria-label="${b.label}">${items.map((item) =>
    item.url
      ? html`<li class="badge"><a class="badge-link" href="${item.url}">${item.art}</a></li>`
      : html`<li class="badge is-soon">${item.art}<span class="badge-caption">${b.comingSoon}</span></li>`,
  )}</ul>`;
}

/** A section heading with an optional introduction. */
export function sectionHead(ctx, { id, title, intro, align = 'center' }) {
  return html`<div class="section-head section-head-${align}" data-reveal>
<h2 id="${id}">${inline(title, ctx)}</h2>
${intro ? html`<p class="section-intro">${inline(intro, ctx)}</p>` : ''}
</div>`;
}
