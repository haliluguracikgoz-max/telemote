// Illustrations drawn as SVG: line icons, the TV, a generic phone running the remote and two
// small feature drawings. They follow the app's design tokens ("Midnight Glow"). The logo is the
// app icon itself (PNG files made by build/render-images.mjs).
//
// Apple's marketing guidelines forbid simulations of Apple products and details unique to them
// (sensor housing, side buttons), so the phone is generic: uniform bezel, a round front camera,
// no buttons. TVs carry no brand marks.

import { html, raw } from '../lib/html.mjs';

/** Line icons (24 x 24, stroked with currentColor). */
const ICONS = {
  wifi: '<path d="M2.5 9a15 15 0 0 1 19 0"/><path d="M5.5 12.5a10.5 10.5 0 0 1 13 0"/><path d="M8.7 16a6 6 0 0 1 6.6 0"/><circle cx="12" cy="19.3" r="1.2" fill="currentColor" stroke="none"/>',
  radar: '<circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="5"/><path d="M12 12 18.4 5.6"/><circle cx="12" cy="12" r="1.3" fill="currentColor" stroke="none"/>',
  link: '<path d="M10 14a4.5 4.5 0 0 0 6.4 0l3-3a4.5 4.5 0 0 0-6.4-6.4l-1.2 1.2"/><path d="M14 10a4.5 4.5 0 0 0-6.4 0l-3 3a4.5 4.5 0 0 0 6.4 6.4l1.2-1.2"/>',
  remote: '<rect x="7" y="2.5" width="10" height="19" rx="5"/><circle cx="12" cy="9" r="2.6"/><path d="M10 15.5h4M10 18h4"/>',
  dpad: '<circle cx="12" cy="12" r="9.5"/><circle cx="12" cy="12" r="3"/><path d="m12 3.8-1.6 1.7h3.2zM12 20.2l-1.6-1.7h3.2zM3.8 12l1.7-1.6v3.2zM20.2 12l-1.7-1.6v3.2z" fill="currentColor"/>',
  haptic: '<rect x="8" y="3" width="8" height="18" rx="2.5"/><path d="M4.5 8v8M2 10v4M19.5 8v8M22 10v4"/>',
  tv: '<rect x="2.5" y="4" width="19" height="12.5" rx="2"/><path d="M8.5 20h7M12 16.5V20"/>',
  play: '<rect x="2.5" y="4" width="19" height="12.5" rx="2"/><path d="m10.2 7.6 4.6 2.65-4.6 2.65z" fill="currentColor"/><path d="M8.5 20h7"/>',
  lifebuoy: '<circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="3.6"/><path d="m5.6 5.6 3.9 3.9M14.5 14.5l3.9 3.9M18.4 5.6l-3.9 3.9M9.5 14.5l-3.9 3.9"/>',
  stack: '<rect x="5.5" y="3" width="15" height="10" rx="1.8"/><path d="M3.5 7v8.2A1.8 1.8 0 0 0 5.3 17H16"/><path d="M11 17v3.5M8.5 21h5"/>',
  power: '<path d="M12 3v8"/><path d="M6.6 6.6a8 8 0 1 0 10.8 0"/>',
  globe: '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18"/>',
  moon: '<path d="M20 14.5A8 8 0 0 1 9.5 4a8 8 0 1 0 10.5 10.5z"/>',
  lock: '<rect x="4.5" y="10.5" width="15" height="10.5" rx="2.2"/><path d="M8 10.5V7.5a4 4 0 0 1 8 0v3"/><circle cx="12" cy="15.7" r="1.3" fill="currentColor" stroke="none"/>',
  shield: '<path d="M12 2.8 19.5 6v5.6c0 4.6-3.2 8.3-7.5 9.6-4.3-1.3-7.5-5-7.5-9.6V6z"/><path d="m8.6 12.2 2.4 2.4 4.4-4.6"/>',
  mail: '<rect x="2.8" y="5" width="18.4" height="14" rx="2.2"/><path d="m3.5 6.5 8.5 6.5 8.5-6.5"/>',
  check: '<path d="m4.5 12.5 5 5 10-11"/>',
  arrow: '<path d="M4.5 12h15M13.5 6l6 6-6 6"/>',
  chevronDown: '<path d="m6 9 6 6 6-6"/>',
  home: '<path d="M3.5 11 12 4l8.5 7"/><path d="M5.8 9.5V20h12.4V9.5"/>',
  calendar: '<rect x="3.5" y="5" width="17" height="15.5" rx="2.2"/><path d="M3.5 10h17M8 3v4M16 3v4"/>',
  user: '<circle cx="12" cy="8.2" r="4"/><path d="M4.5 20.5a7.5 7.5 0 0 1 15 0"/>',
  trash: '<path d="M4 6.5h16M9.5 6.5V4.2h5v2.3M6.2 6.5l1 13.3h9.6l1-13.3"/><path d="M10 10.5v6M14 10.5v6"/>',
  key: '<circle cx="8" cy="15" r="4.5"/><path d="m11.2 11.8 8.3-8.3M16.5 6.5l2.5 2.5M14.3 8.7l2 2"/>',
  phone: '<rect x="6.5" y="2.5" width="11" height="19" rx="2.6"/><path d="M10.5 18.5h3"/>',
  spark: '<path d="M12 3v4M12 17v4M3 12h4M17 12h4M5.6 5.6l2.8 2.8M15.6 15.6l2.8 2.8M18.4 5.6l-2.8 2.8M8.4 15.6l-2.8 2.8"/>',
  card: '<rect x="2.5" y="5" width="19" height="14" rx="2.2"/><path d="M2.5 9.5h19M6 15h4"/>',
  refresh: '<path d="M20 11a8 8 0 0 0-14.3-4.6L3.5 8.5"/><path d="M3.5 4v4.5H8M4 13a8 8 0 0 0 14.3 4.6l2.2-2.1"/><path d="M20.5 20v-4.5H16"/>',
  menu: '<path d="M4 7h16M4 12h16M4 17h16"/>',
  close: '<path d="M6 6l12 12M18 6 6 18"/>',
};

export const ICON_NAMES = Object.keys(ICONS);

/** An inline icon. Decorative unless a label is given. */
export function icon(name, { label, className = 'icon' } = {}) {
  const body = ICONS[name];
  if (!body) throw new Error(`Unknown icon "${name}"`);
  return html`<svg class="${className}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" ${label ? raw(`role="img"`) : raw('aria-hidden="true"')} focusable="false">${label ? html`<title>${label}</title>` : ''}${raw(body)}</svg>`;
}

/**
 * The TV: a slim panel on a pedestal, its screen showing a home screen with a featured banner,
 * a row of app tiles (the first one focused) and a volume indicator.
 */
export function tvSvg({ id = 'tv' } = {}) {
  return html`<svg class="tv-art" viewBox="0 0 800 520" aria-hidden="true" focusable="false">
<defs>
<linearGradient id="${id}-bezel" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#232B4A"/><stop offset="1" stop-color="#0B0F1C"/></linearGradient>
<linearGradient id="${id}-sky" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#0B1440"/><stop offset="0.5" stop-color="#173C8C"/><stop offset="0.8" stop-color="#1C8FC9"/><stop offset="1" stop-color="#3FD9E6"/></linearGradient>
<radialGradient id="${id}-sun" cx="0.42" cy="0.58" r="0.4"><stop offset="0" stop-color="#FFE6B8"/><stop offset="0.18" stop-color="#FFB36B" stop-opacity="0.9"/><stop offset="0.5" stop-color="#FF7A7A" stop-opacity="0.25"/><stop offset="1" stop-color="#FF7A7A" stop-opacity="0"/></radialGradient>
<linearGradient id="${id}-hill1" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#1E3A86"/><stop offset="1" stop-color="#0E1A4A"/></linearGradient>
<linearGradient id="${id}-hill2" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#132661"/><stop offset="1" stop-color="#070D2B"/></linearGradient>
<linearGradient id="${id}-shade" x1="0" y1="0" x2="0" y2="1"><stop offset="0.55" stop-color="#060A1E" stop-opacity="0"/><stop offset="1" stop-color="#060A1E" stop-opacity="0.78"/></linearGradient>
<linearGradient id="${id}-glare" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#fff" stop-opacity="0.16"/><stop offset="0.5" stop-color="#fff" stop-opacity="0"/></linearGradient>
<linearGradient id="${id}-t1" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#23CEE1"/><stop offset="1" stop-color="#1F5FD6"/></linearGradient>
<linearGradient id="${id}-t2" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#FF8A6B"/><stop offset="1" stop-color="#C2366B"/></linearGradient>
<linearGradient id="${id}-t3" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#7C8CFF"/><stop offset="1" stop-color="#3B2FA8"/></linearGradient>
<linearGradient id="${id}-t4" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#3DD68C"/><stop offset="1" stop-color="#0F7A6E"/></linearGradient>
<linearGradient id="${id}-t5" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#FFC857"/><stop offset="1" stop-color="#E27A1F"/></linearGradient>
<linearGradient id="${id}-stand" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#1A2140"/><stop offset="1" stop-color="#0B0F1C"/></linearGradient>
<clipPath id="${id}-screen"><rect x="14" y="14" width="772" height="434" rx="5"/></clipPath>
</defs>
<path d="M352 462h96l16 40H336z" fill="url(#${id}-stand)"/>
<rect x="276" y="498" width="248" height="10" rx="5" fill="#0B0F1C"/>
<rect x="276" y="498" width="248" height="2" rx="1" fill="#fff" opacity="0.08"/>
<rect width="800" height="462" rx="16" fill="url(#${id}-bezel)"/>
<rect x="0.75" y="0.75" width="798.5" height="460.5" rx="15.25" fill="none" stroke="#fff" stroke-opacity="0.1" stroke-width="1.5"/>
<g clip-path="url(#${id}-screen)">
<rect x="14" y="14" width="772" height="434" fill="url(#${id}-sky)"/>
<rect x="14" y="14" width="772" height="434" fill="url(#${id}-sun)"/>
<circle cx="338" cy="246" r="34" fill="#FFF1D6" opacity="0.95"/>
<path d="M14 300 C120 250 210 262 300 238 C390 214 452 262 540 246 C626 230 700 196 786 214 V448 H14Z" fill="url(#${id}-hill1)"/>
<path d="M14 352 C110 318 200 330 290 306 C380 284 470 330 560 318 C650 306 720 284 786 292 V448 H14Z" fill="url(#${id}-hill2)"/>
<path d="M14 330 C160 300 300 336 430 318" fill="none" stroke="#3FD9E6" stroke-opacity="0.25" stroke-width="2"/>
<rect x="14" y="14" width="772" height="434" fill="url(#${id}-shade)"/>
<rect x="52" y="64" width="196" height="16" rx="8" fill="#fff" opacity="0.92"/>
<rect x="52" y="92" width="132" height="10" rx="5" fill="#fff" opacity="0.55"/>
<rect x="52" y="118" width="92" height="30" rx="15" fill="#fff" opacity="0.95"/>
<path d="m90 126.5 11 6.5-11 6.5z" fill="#0A102E"/>
<g>
<rect x="46" y="330" width="120" height="78" rx="12" fill="url(#${id}-t1)"/>
<rect x="40" y="324" width="132" height="90" rx="16" fill="none" stroke="#fff" stroke-width="4"/>
<path d="m97 356 18 13-18 13z" fill="#fff" opacity="0.95"/>
<rect x="186" y="336" width="112" height="72" rx="12" fill="url(#${id}-t2)"/>
<path d="M232 380v-22l18-5v22" fill="none" stroke="#fff" stroke-width="5" stroke-linecap="round" stroke-linejoin="round" opacity="0.95"/>
<circle cx="227" cy="381" r="6" fill="#fff" opacity="0.95"/><circle cx="245" cy="376" r="6" fill="#fff" opacity="0.95"/>
<rect x="312" y="336" width="112" height="72" rx="12" fill="url(#${id}-t3)"/>
<rect x="346" y="356" width="44" height="32" rx="5" fill="none" stroke="#fff" stroke-width="4" opacity="0.95"/>
<path d="m352 382 11-11 8 8 6-5 9 8" fill="none" stroke="#fff" stroke-width="3.5" stroke-linejoin="round" opacity="0.95"/>
<rect x="438" y="336" width="112" height="72" rx="12" fill="url(#${id}-t4)"/>
<circle cx="494" cy="372" r="15" fill="none" stroke="#fff" stroke-width="4" opacity="0.95"/>
<path d="m489 364 13 8-13 8z" fill="#fff" opacity="0.95"/>
<rect x="564" y="336" width="112" height="72" rx="12" fill="url(#${id}-t5)"/>
<path d="M600 364h40M600 374h40M600 384h26" stroke="#fff" stroke-width="4" stroke-linecap="round" opacity="0.95"/>
<rect x="690" y="336" width="112" height="72" rx="12" fill="#fff" opacity="0.14"/>
</g>
<g class="tv-volume">
<rect x="604" y="40" width="152" height="44" rx="22" fill="#0A102E" opacity="0.55"/>
<rect x="604.75" y="40.75" width="150.5" height="42.5" rx="21.25" fill="none" stroke="#fff" stroke-opacity="0.22" stroke-width="1.5"/>
<path d="M624 56h6l8-6v24l-8-6h-6z" fill="#fff"/>
<path d="M643 55.5a8 8 0 0 1 0 13" fill="none" stroke="#fff" stroke-width="2.4" stroke-linecap="round"/>
<rect x="656" y="59" width="84" height="6" rx="3" fill="#fff" opacity="0.28"/>
<rect x="656" y="59" width="52" height="6" rx="3" fill="#23CEE1"/>
</g>
</g>
<path d="M14 14H470L246 448H14Z" fill="url(#${id}-glare)" clip-path="url(#${id}-screen)"/>
<circle cx="400" cy="455" r="2.2" fill="#3DD68C" opacity="0.9"/>
</svg>`;
}

/**
 * A generic phone showing Telemote's remote (dark appearance): TV menu, connection chip, power,
 * D-pad with OK, back/home/menu, volume and channel rockers, mute. `labels` holds the localized
 * TV name, status and OK texts.
 */
export function phoneSvg({ id = 'ph', tvName, status, ok = 'OK', ch = 'CH' }) {
  return html`<svg class="phone-art" viewBox="0 0 300 620" aria-hidden="true" focusable="false">
<defs>
<linearGradient id="${id}-body" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#3A4366"/><stop offset="0.45" stop-color="#1B2138"/><stop offset="1" stop-color="#0A0D18"/></linearGradient>
<linearGradient id="${id}-edge" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#fff" stop-opacity="0.5"/><stop offset="0.35" stop-color="#fff" stop-opacity="0.06"/><stop offset="1" stop-color="#fff" stop-opacity="0.18"/></linearGradient>
<radialGradient id="${id}-screen" cx="0.5" cy="0.18" r="0.9"><stop offset="0" stop-color="#11204F"/><stop offset="0.55" stop-color="#070C24"/><stop offset="1" stop-color="#060A1E"/></radialGradient>
<radialGradient id="${id}-ring" cx="0.5" cy="0.5" r="0.5"><stop offset="0.78" stop-color="#23CEE1" stop-opacity="0"/><stop offset="0.9" stop-color="#23CEE1" stop-opacity="0.22"/><stop offset="1" stop-color="#23CEE1" stop-opacity="0"/></radialGradient>
<linearGradient id="${id}-key" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#1A2456"/><stop offset="1" stop-color="#111841"/></linearGradient>
<linearGradient id="${id}-ok" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#21306E"/><stop offset="1" stop-color="#162052"/></linearGradient>
<linearGradient id="${id}-glass" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#fff" stop-opacity="0.16"/><stop offset="1" stop-color="#fff" stop-opacity="0.06"/></linearGradient>
<clipPath id="${id}-clip"><rect x="11" y="11" width="278" height="598" rx="37"/></clipPath>
</defs>
<rect width="300" height="620" rx="47" fill="url(#${id}-body)"/>
<rect x="0.8" y="0.8" width="298.4" height="618.4" rx="46.2" fill="none" stroke="url(#${id}-edge)" stroke-width="1.6"/>
<rect x="6" y="6" width="288" height="608" rx="42" fill="#05070F"/>
<g clip-path="url(#${id}-clip)">
<rect x="11" y="11" width="278" height="598" fill="url(#${id}-screen)"/>
<circle cx="150" cy="30" r="5.5" fill="#03050B"/>
<circle cx="148.6" cy="28.6" r="1.4" fill="#2A3B6E"/>
<text x="150" y="72" text-anchor="middle" fill="#EDF0F7" font-size="15" font-weight="600" class="ph-text">${tvName}</text>
<path d="M150 81.5l-4-4M150 81.5l4-4" stroke="#A8B0C7" stroke-width="1.6" stroke-linecap="round" transform="translate(0 2)"/>
<circle cx="258" cy="67" r="14" fill="url(#${id}-glass)"/>
<circle cx="258" cy="67" r="4.2" fill="none" stroke="#EDF0F7" stroke-width="1.8"/>
<path d="M258 58.5v2.4M258 73.1v2.4M249.5 67h2.4M264.1 67h2.4M252 61l1.7 1.7M262.3 71.3l1.7 1.7M264 61l-1.7 1.7M253.7 71.3 252 73" stroke="#EDF0F7" stroke-width="1.8" stroke-linecap="round"/>
<rect x="88" y="98" width="124" height="30" rx="15" fill="url(#${id}-glass)"/>
<rect x="88.5" y="98.5" width="123" height="29" rx="14.5" fill="none" stroke="#fff" stroke-opacity="0.18"/>
<circle cx="106" cy="113" r="4.5" fill="#3DD68C"/>
<circle cx="106" cy="113" r="8" fill="#3DD68C" opacity="0.18"/>
<text x="158" y="117.5" text-anchor="middle" fill="#EDF0F7" font-size="12.5" font-weight="600" class="ph-text">${status}</text>
<circle cx="42" cy="113" r="17" fill="url(#${id}-key)"/>
<path d="M42 104.5v7" stroke="#FF6B6B" stroke-width="2.4" stroke-linecap="round"/>
<path d="M36.6 107.8a7.6 7.6 0 1 0 10.8 0" fill="none" stroke="#FF6B6B" stroke-width="2.4" stroke-linecap="round"/>
<circle cx="150" cy="262" r="112" fill="url(#${id}-ring)"/>
<circle cx="150" cy="262" r="96" fill="url(#${id}-key)"/>
<circle cx="150" cy="262" r="96" fill="none" stroke="#23CEE1" stroke-width="2.2"/>
<circle cx="150" cy="262" r="94" fill="none" stroke="#fff" stroke-opacity="0.06" stroke-width="2"/>
<path d="M141 206l9-9 9 9M141 318l9 9 9-9M94 253l-9 9 9 9M206 253l9 9-9 9" fill="none" stroke="#23CEE1" stroke-width="3.6" stroke-linecap="round" stroke-linejoin="round"/>
<circle cx="150" cy="262" r="44" fill="#23CEE1" opacity="0.16"/>
<circle cx="150" cy="262" r="40" fill="url(#${id}-ok)"/>
<circle cx="150" cy="262" r="40" fill="none" stroke="#fff" stroke-opacity="0.12" stroke-width="1.5"/>
<text x="150" y="268.5" text-anchor="middle" fill="#EDF0F7" font-size="18" font-weight="700" class="ph-text">${ok}</text>
<circle cx="80" cy="408" r="25" fill="url(#${id}-key)"/>
<path d="M74 401l-5 5 5 5M69 406h11a6.5 6.5 0 0 1 0 13h-3" fill="none" stroke="#EDF0F7" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/>
<circle cx="150" cy="408" r="25" fill="url(#${id}-key)"/>
<path d="M140 408.5l10-8.5 10 8.5M143 406v11h14v-11" fill="none" stroke="#EDF0F7" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/>
<circle cx="220" cy="408" r="25" fill="url(#${id}-key)"/>
<path d="M211 401h18M211 408h18M211 415h18" stroke="#EDF0F7" stroke-width="2.2" stroke-linecap="round"/>
<rect x="56" y="456" width="50" height="124" rx="25" fill="url(#${id}-key)"/>
<path d="M81 471v14M74 478h14M74 562h14" stroke="#EDF0F7" stroke-width="2.4" stroke-linecap="round"/>
<path d="M75.5 513h4l5.5-4.5v15L79.5 519h-4z" fill="#A8B0C7"/>
<rect x="194" y="456" width="50" height="124" rx="25" fill="url(#${id}-key)"/>
<path d="M212 482l7-7 7 7M212 554l7 7 7-7" fill="none" stroke="#EDF0F7" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"/>
<text x="219" y="523" text-anchor="middle" fill="#A8B0C7" font-size="12" font-weight="700" class="ph-text">${ch}</text>
<circle cx="150" cy="518" r="25" fill="url(#${id}-key)"/>
<path d="M139.5 513h4l5.5-4.5v19l-5.5-4.5h-4z" fill="#EDF0F7"/>
<path d="M154 513.5l8 9M162 513.5l-8 9" stroke="#EDF0F7" stroke-width="2.2" stroke-linecap="round"/>
<rect x="112" y="596" width="76" height="5" rx="2.5" fill="#fff" opacity="0.4"/>
</g>
</svg>`;
}

/**
 * The hero scene: a TV glowing in a dark room with the phone in front of it. It shows physical
 * things, so it keeps its left-to-right layout on right-to-left pages (`physical`).
 */
export function stage({ id = 'hero', tvName, status, ok, ch, label, className = 'stage' }) {
  return html`<div class="${className} physical" role="img" aria-label="${label}">
<div class="stage-glow" aria-hidden="true"></div>
<div class="stage-tv">${tvSvg({ id: `${id}-tv` })}</div>
<div class="stage-floor" aria-hidden="true"></div>
<div class="stage-phone">${phoneSvg({ id: `${id}-ph`, tvName, status, ok, ch })}</div>
</div>`;
}

/** Remote keys for the "full remote" feature: D-pad, back/home/menu, mute, play/pause, power, volume. */
export function keysSvg({ id = 'keys' } = {}) {
  const key = (cx, cy, glyph, extra = '') =>
    `<circle cx="${cx}" cy="${cy}" r="21" fill="url(#${id}-key)"/><circle cx="${cx}" cy="${cy}" r="20.5" fill="none" stroke="#fff" stroke-opacity="0.1"/>${glyph}${extra}`;
  return html`<svg class="feature-svg" viewBox="0 0 360 160" aria-hidden="true" focusable="false">
<defs>
<linearGradient id="${id}-key" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#1F2C66"/><stop offset="1" stop-color="#111841"/></linearGradient>
<radialGradient id="${id}-ring" cx="0.5" cy="0.5" r="0.5"><stop offset="0.8" stop-color="#23CEE1" stop-opacity="0"/><stop offset="0.92" stop-color="#23CEE1" stop-opacity="0.3"/><stop offset="1" stop-color="#23CEE1" stop-opacity="0"/></radialGradient>
</defs>
<circle cx="80" cy="80" r="76" fill="url(#${id}-ring)"/>
<circle cx="80" cy="80" r="64" fill="url(#${id}-key)"/>
<circle cx="80" cy="80" r="64" fill="none" stroke="#23CEE1" stroke-width="2"/>
<path d="M73 36l7-7 7 7M73 124l7 7 7-7M36 73l-7 7 7 7M124 73l7 7-7 7" fill="none" stroke="#23CEE1" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"/>
<circle cx="80" cy="80" r="27" fill="#21306E"/>
<circle cx="80" cy="80" r="27" fill="none" stroke="#fff" stroke-opacity="0.14"/>
<circle cx="80" cy="80" r="5" fill="#23CEE1"/>
${raw(key(184, 44, '<path d="M179 38l-5 5 5 5M174 43h10a5.5 5.5 0 0 1 0 11h-2" fill="none" stroke="#EDF0F7" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>'))}
${raw(key(238, 44, '<path d="M229 44.5l9-7.5 9 7.5M232 42.5v9.5h12v-9.5" fill="none" stroke="#EDF0F7" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>'))}
${raw(key(292, 44, '<path d="M284 38h16M284 44h16M284 50h16" stroke="#EDF0F7" stroke-width="2" stroke-linecap="round"/>'))}
${raw(key(184, 116, '<path d="M175 111.5h3.5l5-4v17l-5-4H175z" fill="#EDF0F7"/><path d="M188 111.5l7 8M195 111.5l-7 8" stroke="#EDF0F7" stroke-width="2" stroke-linecap="round"/>'))}
${raw(key(238, 116, '<path d="M231 108.5v15l11-7.5z" fill="#EDF0F7"/><path d="M244.5 109v14" stroke="#EDF0F7" stroke-width="2.6" stroke-linecap="round"/>'))}
${raw(key(292, 116, '<path d="M292 107v8" stroke="#FF6B6B" stroke-width="2.4" stroke-linecap="round"/><path d="M286.5 110.5a7.8 7.8 0 1 0 11 0" fill="none" stroke="#FF6B6B" stroke-width="2.4" stroke-linecap="round"/>'))}
<rect x="326" y="22" width="30" height="116" rx="15" fill="url(#${id}-key)"/>
<rect x="326.5" y="22.5" width="29" height="115" rx="14.5" fill="none" stroke="#fff" stroke-opacity="0.1"/>
<path d="M341 37v12M335 43h12M335 117h12" stroke="#EDF0F7" stroke-width="2.2" stroke-linecap="round"/>
<path d="M336.5 77h3l4-3.5v13l-4-3.5h-3z" fill="#A8B0C7"/>
</svg>`;
}

/** The Demo TV feature: a small TV whose focus ring moves across a row of tiles. */
export function demoSvg({ id = 'demo' } = {}) {
  return html`<svg class="feature-svg" viewBox="0 0 360 160" aria-hidden="true" focusable="false">
<defs>
<linearGradient id="${id}-screen" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#0B1440"/><stop offset="0.6" stop-color="#173C8C"/><stop offset="1" stop-color="#1C8FC9"/></linearGradient>
<linearGradient id="${id}-t1" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#23CEE1"/><stop offset="1" stop-color="#1F5FD6"/></linearGradient>
<linearGradient id="${id}-t2" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#FF8A6B"/><stop offset="1" stop-color="#C2366B"/></linearGradient>
<linearGradient id="${id}-t3" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#7C8CFF"/><stop offset="1" stop-color="#3B2FA8"/></linearGradient>
<linearGradient id="${id}-t4" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#3DD68C"/><stop offset="1" stop-color="#0F7A6E"/></linearGradient>
</defs>
<rect x="164" y="138" width="32" height="10" rx="2" fill="#1A2140"/>
<rect x="132" y="146" width="96" height="6" rx="3" fill="#0B0F1C"/>
<rect x="44" y="6" width="272" height="136" rx="10" fill="#141B36"/>
<rect x="44.75" y="6.75" width="270.5" height="134.5" rx="9.25" fill="none" stroke="#fff" stroke-opacity="0.12" stroke-width="1.5"/>
<rect x="52" y="14" width="256" height="120" rx="5" fill="url(#${id}-screen)"/>
<rect x="68" y="30" width="96" height="9" rx="4.5" fill="#fff" opacity="0.9"/>
<rect x="68" y="45" width="62" height="6" rx="3" fill="#fff" opacity="0.5"/>
<rect x="72" y="80" width="46" height="34" rx="7" fill="url(#${id}-t1)"/>
<rect x="128" y="80" width="46" height="34" rx="7" fill="url(#${id}-t2)"/>
<rect x="184" y="80" width="46" height="34" rx="7" fill="url(#${id}-t3)"/>
<rect x="240" y="80" width="46" height="34" rx="7" fill="url(#${id}-t4)"/>
<rect class="demo-focus" x="67" y="75" width="56" height="44" rx="10" fill="none" stroke="#fff" stroke-width="3"/>
</svg>`;
}
