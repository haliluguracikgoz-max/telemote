// Page bodies and their structured data: home, support, the legal pages and the 404 page.

import { site } from '../../site.config.mjs';
import { html, raw } from '../lib/html.mjs';
import { absoluteUrl, inline, languages, pagePath, plain, withValues } from '../lib/i18n.mjs';
import { appNode, breadcrumbNode, faqNode, ids, publisherNode, webPageNode, websiteNode } from '../lib/seo.mjs';
import { blocks, blocksText } from './blocks.mjs';
import { baseHead, page } from './layout.mjs';
import { badges, brand, logo, sectionHead } from './partials.mjs';
import { demoSvg, icon, keysSvg, stage } from './visuals.mjs';

/** Icons of the home page lists, by position (the content files hold only text). */
const STEP_ICONS = ['wifi', 'radar', 'link', 'remote'];
const FEATURE_ICONS = ['dpad', 'spark', 'radar', 'link', 'haptic', 'play', 'lifebuoy', 'stack', 'power', 'globe'];
const PRIVACY_ICONS = ['shield', 'mail', 'home', 'lock', 'trash'];
/** Features shown as wide cards with an illustration (index -> drawing). */
const FEATURE_ART = { 0: keysSvg, 5: demoSvg };

const tile = (name) => html`<span class="tile">${icon(name)}</span>`;

function faqList(items, ctx) {
  return html`<div class="faq-list">${items.map(
    (item) => html`<details class="faq-item">
<summary><span>${inline(item.q, ctx)}</span>${icon('chevronDown', { className: 'icon chevron' })}</summary>
<div class="faq-answer">${blocks(item.a, ctx)}</div>
</details>`,
  )}</div>`;
}

const faqData = (items, ctx) => items.map((item) => ({ q: plain(item.q, ctx), a: blocksText(item.a, ctx) }));

function downloadSection(ctx, env, { title, body, id = 'download' }) {
  return html`<section id="${id}" class="section download" aria-labelledby="${id}-title">
<div class="container">
<div class="download-panel on-dark" data-reveal>
${logo(env, { size: 88, lazy: true })}
<h2 id="${id}-title">${inline(title, ctx)}</h2>
<p>${inline(body, ctx)}</p>
${badges(ctx, env, { lazy: true, align: 'center' })}
</div>
</div>
</section>`;
}

export function homePage(ctx, env) {
  const h = ctx.content.pages.home;
  const c = ctx.content.common;
  const t = (text) => inline(text, ctx);
  const url = absoluteUrl(pagePath('home', ctx.lang));
  // A price written out in words ("3,99 ABD doları") gets a smaller size, so it stays on one line on a phone.
  const priceClass = plain(h.pricing.price, ctx).length > 10 ? 'price-amount price-amount-long' : 'price-amount';

  const body = html`<section class="hero" aria-labelledby="hero-title">
<div class="container hero-grid">
<div class="hero-copy">
<p class="eyebrow">${t(h.hero.eyebrow)}</p>
<h1 id="hero-title" class="hero-title">${t(h.hero.title)}</h1>
<p class="lead">${t(h.hero.lead)}</p>
<div class="hero-actions">${badges(ctx, env)}</div>
<p class="hero-note">${icon('calendar')}<span>${t(h.hero.note)}</span></p>
<a class="text-link" href="#how">${h.hero.secondary}${icon('arrow', { className: 'icon icon-arrow' })}</a>
</div>
<div class="hero-visual">${stage({ id: 'hero', tvName: c.stage.tvName, status: c.stage.status, ok: c.stage.ok, ch: c.stage.ch, label: c.stage.label })}</div>
</div>
</section>

<section class="brands" aria-labelledby="brands-title">
<div class="container brands-inner" data-reveal>
<h2 id="brands-title" class="brands-title">${t(h.brands.title)}</h2>
<ul class="brand-list">${h.brands.list.map((name) => html`<li>${name}</li>`)}</ul>
<p class="brands-note">${t(h.brands.note)}</p>
</div>
</section>

<section id="how" class="section" aria-labelledby="how-title">
<div class="container">
${sectionHead(ctx, { id: 'how-title', title: h.how.title, intro: h.how.intro })}
<ol class="steps-grid" role="list">${h.how.steps.map(
    (step, i) => html`<li class="step card" data-reveal>${tile(STEP_ICONS[i])}<h3>${t(step.title)}</h3><p>${t(step.body)}</p></li>`,
  )}</ol>
</div>
</section>

<section id="features" class="section section-alt" aria-labelledby="features-title">
<div class="container">
${sectionHead(ctx, { id: 'features-title', title: h.features.title, intro: h.features.intro })}
<ul class="feature-grid" role="list">${h.features.items.map((item, i) => {
    const art = FEATURE_ART[i];
    return html`<li class="feature card${art ? ' feature-wide' : ''}" data-reveal>
<div class="feature-text">${tile(FEATURE_ICONS[i])}<h3>${t(item.title)}</h3><p>${t(item.body)}</p></div>
${art ? html`<div class="feature-art physical">${art({ id: `art-${i}` })}</div>` : ''}
</li>`;
  })}</ul>
</div>
</section>

<section id="privacy" class="section" aria-labelledby="privacy-title">
<div class="container privacy-grid">
<div class="privacy-intro" data-reveal>
<span class="tile tile-large">${icon('shield')}</span>
<h2 id="privacy-title">${t(h.privacy.title)}</h2>
<p class="section-intro">${t(h.privacy.intro)}</p>
<a class="text-link" href="${pagePath('privacy', ctx.lang)}">${h.privacy.link}${icon('arrow', { className: 'icon icon-arrow' })}</a>
</div>
<ul class="point-list" role="list">${h.privacy.points.map(
    (point, i) => html`<li class="point card" data-reveal>${tile(PRIVACY_ICONS[i])}<div><h3>${t(point.title)}</h3><p>${t(point.body)}</p></div></li>`,
  )}</ul>
</div>
</section>

<section id="pricing" class="section section-alt" aria-labelledby="pricing-title">
<div class="container">
${sectionHead(ctx, { id: 'pricing-title', title: h.pricing.title, intro: h.pricing.intro })}
<div class="price-card" data-reveal>
<p class="price-plan">${t(h.pricing.plan)}</p>
<p class="price-free"><span class="free-chip">${icon('spark')}${t(h.pricing.free)}</span><span>${t(h.pricing.freeDetail)}</span></p>
<p class="price"><span class="${priceClass}">${t(h.pricing.price)}</span><span class="price-per">${t(h.pricing.per)}</span></p>
<p class="price-note">${t(h.pricing.priceNote)}</p>
<ul class="checks" role="list">${h.pricing.points.map((point) => html`<li>${icon('check')}<span>${t(point)}</span></li>`)}</ul>
<a class="button button-block" href="#download">${c.nav.getApp}</a>
</div>
</div>
</section>

<section id="faq" class="section" aria-labelledby="faq-title">
<div class="container faq-layout">
<div class="section-head section-head-start" data-reveal>
<h2 id="faq-title">${t(h.faq.title)}</h2>
<p class="section-intro">${t(h.faq.more)}</p>
</div>
${faqList(h.faq.items, ctx)}
</div>
</section>

${downloadSection(ctx, env, { title: h.download.title, body: h.download.body })}`;

  const title = plain(h.title, ctx);
  const description = plain(h.description, ctx);
  const graph = [
    websiteNode(),
    publisherNode(),
    webPageNode({ url, name: title, description, inLanguage: ctx.lang, about: ids.app, image: absoluteUrl(env.og[ctx.lang]) }),
    appNode(ctx, env),
    faqNode(faqData(h.faq.items, ctx), { id: `${url}#faq`, url, inLanguage: ctx.lang }),
  ];
  return page({ ctx, env, pageId: 'home', title, description, body, graph });
}

function breadcrumbs(ctx, pageId) {
  const names = ctx.content.common.pageNames;
  return breadcrumbNode([
    { name: names.home, url: absoluteUrl(pagePath('home', ctx.lang)) },
    { name: names[pageId], url: absoluteUrl(pagePath(pageId, ctx.lang)) },
  ]);
}

export function supportPage(ctx, env) {
  const s = ctx.content.pages.support;
  const h = ctx.content.pages.home;
  const t = (text) => inline(text, ctx);
  const url = absoluteUrl(pagePath('support', ctx.lang));

  const body = html`<section class="page-hero" aria-labelledby="support-title">
<div class="container support-grid">
<div>
<h1 id="support-title" class="page-title">${t(s.h1)}</h1>
<p class="lead">${t(s.intro)}</p>
<nav class="topic-nav" aria-label="${s.sectionsLabel}"><ul>${s.sections.map(
    (section) => html`<li><a href="#${section.id}">${t(section.title)}</a></li>`,
  )}</ul></nav>
</div>
<aside class="contact-card card" aria-labelledby="contact-title">
${tile('mail')}
<h2 id="contact-title">${t(s.contact.title)}</h2>
<p>${t(s.contact.body)}</p>
<p class="muted">${t(s.contact.tips)}</p>
</aside>
</div>
</section>
<div class="container support-body">
${s.sections.map(
    (section) => html`<section id="${section.id}" class="support-section" aria-labelledby="${section.id}-title">
<h2 id="${section.id}-title">${t(section.title)}</h2>
${faqList(section.items, ctx)}
</section>`,
  )}
</div>
${downloadSection(ctx, env, { title: h.download.title, body: h.download.body })}`;

  const title = plain(s.title, ctx);
  const description = plain(s.description, ctx);
  const items = s.sections.flatMap((section) => section.items);
  const graph = [
    websiteNode(),
    publisherNode(),
    {
      ...faqNode(faqData(items, ctx), { id: `${url}#webpage`, url, name: title, inLanguage: ctx.lang, asPage: true }),
      description,
      breadcrumb: breadcrumbs(ctx, 'support'),
    },
  ];
  return page({ ctx, env, pageId: 'support', title, description, body, graph });
}

function formatDate(iso, ctx) {
  return new Intl.DateTimeFormat(ctx.content.meta.dateLocale, { dateStyle: 'long', timeZone: 'UTC' }).format(new Date(`${iso}T00:00:00Z`));
}

/** Privacy policy, terms of use and account deletion share one layout. */
export function legalPage(ctx, env, pageId) {
  const p = ctx.content.pages[pageId];
  const l = ctx.content.common.legal;
  const t = (text) => inline(text, ctx);
  const url = absoluteUrl(pagePath(pageId, ctx.lang));
  const iso = site.dates[pageId];
  const date = html`<time datetime="${iso}">${formatDate(iso, ctx)}</time>`;

  const body = html`<div class="container legal-layout">
<header class="legal-head">
<h1 class="page-title">${t(p.h1)}</h1>
<p class="legal-meta">${icon('calendar')}<span>${inline(l.effective, withValues(ctx, { date }))}</span></p>
<p class="legal-notice">${t(l.translationNotice)}${ctx.lang === 'en' ? '' : html` <a href="${pagePath(pageId, 'en')}" hreflang="en">${l.englishVersion}</a>`}</p>
<p class="lead">${t(p.intro)}</p>
</header>
<nav class="toc" aria-labelledby="toc-title">
<h2 id="toc-title" class="toc-title">${l.onThisPage}</h2>
<ol role="list">${p.sections.map((section) => html`<li><a href="#${section.id}">${t(section.title)}</a></li>`)}</ol>
</nav>
<article class="legal-body">
${p.sections.map(
    (section) => html`<section id="${section.id}" aria-labelledby="${section.id}-title">
<h2 id="${section.id}-title">${t(section.title)}</h2>
${blocks(section.blocks, ctx, { label: plain(section.title, ctx) })}
</section>`,
  )}
<p class="legal-contact">${icon('mail')}<span>${t(l.questions)}</span></p>
<p class="back-to-top"><a href="#main">${l.backToTop}</a></p>
</article>
</div>`;

  const title = plain(p.title, ctx);
  const description = plain(p.description, ctx);
  const graph = [
    websiteNode(),
    publisherNode(),
    webPageNode({ url, name: title, description, inLanguage: ctx.lang, breadcrumb: breadcrumbs(ctx, pageId), dates: iso }),
  ];
  const hasDeletionForm = p.sections.some((section) => section.blocks.some((item) => item?.form === 'deletion'));
  const scripts = hasDeletionForm ? [env.deletionScript] : [];
  return page({ ctx, env, pageId, title, description, body, graph, scripts });
}

/**
 * One 404 page for every path. It holds the message in every language; English shows by default
 * and the script shows the language of the requested path (/fr/..., /ar/...).
 */
export function notFoundPage(contexts, env) {
  const en = contexts.find((ctx) => ctx.lang === 'en');
  const variants = contexts.map((ctx) => {
    const n = ctx.content.pages.notFound;
    const f = ctx.content.common.footer;
    const p = ctx.content.common.pageNames;
    return html`<div class="nf-variant" lang="${ctx.lang}" dir="${ctx.language.dir}" data-nf-lang="${ctx.lang}" data-dir="${ctx.language.dir}" data-title="${plain(n.title, ctx)}"${ctx.lang === 'en' ? '' : raw(' hidden')}>
<h1 class="page-title">${inline(n.h1, ctx)}</h1>
<p class="lead">${inline(n.body, ctx)}</p>
<p class="nf-actions"><a class="button" href="${pagePath('home', ctx.lang)}">${icon('home')}${n.home}</a><a class="button button-quiet" href="${pagePath('support', ctx.lang)}">${icon('lifebuoy')}${n.support}</a></p>
<p class="nf-legal"><a href="${pagePath('privacy', ctx.lang)}">${p.privacy}</a><a href="${pagePath('terms', ctx.lang)}">${p.terms}</a><a href="${pagePath('deleteAccount', ctx.lang)}">${p.deleteAccount}</a></p>
<p class="nf-footnote">${f.disclaimer} ${inline(f.copyright, withValues(ctx, { year: String(site.copyrightYear) }))}</p>
</div>`;
  });
  return `<!DOCTYPE html>
${html`<html lang="en" dir="ltr">
<head>
<meta charset="utf-8">
<title>${plain(en.content.pages.notFound.title, en)}</title>
<meta name="robots" content="noindex">
${baseHead(env)}
</head>
<body class="page-not-found">
<a class="skip-link" href="#main">${en.content.common.skipLink}</a>
<header class="site-header">
<div class="container header-inner">
${brand(en, env)}
</div>
</header>
<main id="main" tabindex="-1" class="nf">
<div class="container nf-inner">
<p class="nf-code" aria-hidden="true">404</p>
${variants}
<nav class="nf-languages" aria-label="${en.content.common.language.label}"><ul>${languages.map(
    (l) => html`<li><a href="${pagePath('home', l.code)}" hreflang="${l.code}" lang="${l.code}">${l.name}</a></li>`,
  )}</ul></nav>
</div>
</main>
</body>
</html>
`}`;
}
