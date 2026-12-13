// Structured data (JSON-LD, schema.org). One @graph per page: the website, the publisher, the page
// itself and, on the home page, the app and its questions. No ratings or reviews (there are none).

import { ORIGIN, languages, site } from '../../site.config.mjs';
import { absoluteUrl, pagePath, plain } from './i18n.mjs';

export const ids = {
  website: `${ORIGIN}/#website`,
  publisher: `${ORIGIN}/#publisher`,
  app: `${ORIGIN}/#app`,
};

export function websiteNode() {
  return {
    '@type': 'WebSite',
    '@id': ids.website,
    url: `${ORIGIN}/`,
    name: site.name,
    inLanguage: languages.map((l) => l.code),
    publisher: { '@id': ids.publisher },
  };
}

export function publisherNode() {
  return {
    '@type': 'Person',
    '@id': ids.publisher,
    name: site.publisher.name,
    url: `${ORIGIN}/`,
    address: { '@type': 'PostalAddress', addressCountry: site.publisher.country },
    contactPoint: { '@type': 'ContactPoint', contactType: 'customer support', email: site.supportEmail },
  };
}

export function appNode(ctx, env) {
  const home = ctx.content.pages.home;
  const node = {
    '@type': 'MobileApplication',
    '@id': ids.app,
    name: site.storeName,
    alternateName: site.name,
    description: plain(home.description, ctx),
    url: env.site.stores.appStore.url ?? absoluteUrl(pagePath('home', ctx.lang)),
    image: absoluteUrl(env.icons.large),
    operatingSystem: `iOS ${site.minimumOS} or later`,
    applicationCategory: 'UtilitiesApplication',
    inLanguage: languages.map((l) => l.code),
    offers: {
      '@type': 'Offer',
      price: site.pricing.amount,
      priceCurrency: site.pricing.currency,
      priceSpecification: {
        '@type': 'UnitPriceSpecification',
        price: site.pricing.amount,
        priceCurrency: site.pricing.currency,
        billingDuration: site.pricing.period,
      },
    },
    author: { '@id': ids.publisher },
    publisher: { '@id': ids.publisher },
  };
  if (env.site.stores.appStore.url) node.installUrl = env.site.stores.appStore.url;
  return node;
}

export function faqNode(items, { id, url, name, inLanguage, asPage = false }) {
  return {
    '@type': 'FAQPage',
    '@id': id,
    ...(asPage ? { url, name, isPartOf: { '@id': ids.website } } : { isPartOf: { '@id': `${url}#webpage` } }),
    inLanguage,
    mainEntity: items.map(({ q, a }) => ({
      '@type': 'Question',
      name: q,
      acceptedAnswer: { '@type': 'Answer', text: a },
    })),
  };
}

export function webPageNode({ url, name, description, inLanguage, about, breadcrumb, image, dates }) {
  return {
    '@type': 'WebPage',
    '@id': `${url}#webpage`,
    url,
    name,
    description,
    inLanguage,
    isPartOf: { '@id': ids.website },
    ...(about ? { about: { '@id': about } } : {}),
    ...(image ? { primaryImageOfPage: { '@type': 'ImageObject', url: image, width: 1200, height: 630 } } : {}),
    ...(dates ? { datePublished: dates, dateModified: dates } : {}),
    ...(breadcrumb ? { breadcrumb } : {}),
  };
}

export function breadcrumbNode(items) {
  return {
    '@type': 'BreadcrumbList',
    itemListElement: items.map(({ name, url }, i) => ({ '@type': 'ListItem', position: i + 1, name, item: url })),
  };
}

/** Serializes a graph for a <script type="application/ld+json"> element. */
export function jsonLd(nodes) {
  const json = JSON.stringify({ '@context': 'https://schema.org', '@graph': nodes });
  // Escaped, `<` cannot close the script element; JSON parsers read the escape as `<` again.
  return json
    .replace(/</g, '\\u003c')
    .replaceAll(String.fromCharCode(0x2028), '\\u2028')
    .replaceAll(String.fromCharCode(0x2029), '\\u2029');
}
