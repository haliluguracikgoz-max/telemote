// Reference client rules for Roku ECP, as runnable code: the parsing, classification and encoding
// that the Swift (and later Kotlin) adapter must reproduce. selftest.mjs checks every "expect"
// block in shared/protocol-fixtures/roku/manifest.json against these functions, so the fixtures
// and the rules cannot drift apart. The rules are explained in docs/protocols/roku.md.

export const MAX_XML_BYTES = 1024 * 1024;
export const MAX_XML_DEPTH = 64;
export const MAX_SSDP_BYTES = 8192;
export const LIMITED_MODE_MARKER = 'limited mode';

// ------------------------------------------------------------------ XML

const NAME_START = /[A-Za-z_:À-￿]/;
const NAME_CHAR = /[A-Za-z0-9_:.\-·À-￿]/;
const CONTROL_CHARS = /[\u0000-\u0008\u000B\u000C\u000E-\u001F￾￿]/;

function decodeEntities(text, where) {
  return text.replace(/&(?:([^;&\s<]{1,10});)?/g, (match, entity) => {
    if (entity === undefined) throw new Error(`bare & in ${where}`);
    if (entity === 'amp') return '&';
    if (entity === 'lt') return '<';
    if (entity === 'gt') return '>';
    if (entity === 'quot') return '"';
    if (entity === 'apos') return "'";
    let code = NaN;
    if (/^#x[0-9a-fA-F]{1,6}$/.test(entity)) code = parseInt(entity.slice(2), 16);
    else if (/^#[0-9]{1,7}$/.test(entity)) code = parseInt(entity.slice(1), 10);
    const allowed =
      code === 0x9 || code === 0xa || code === 0xd || (code >= 0x20 && code <= 0xd7ff) || (code >= 0xe000 && code <= 0xfffd) || (code >= 0x10000 && code <= 0x10ffff);
    if (!Number.isFinite(code) || !allowed) throw new Error(`bad entity &${entity}; in ${where}`);
    return String.fromCodePoint(code);
  });
}

/**
 * Small non-validating XML parser with the limits the app must enforce: UTF-8 only (invalid bytes
 * are fatal), a leading BOM is skipped, no DOCTYPE or other declarations (so no entity expansion
 * and no external entities), no control characters, depth <= 64, size <= 1 MiB, exactly one root
 * element. Returns { name, attrs, children, text }.
 */
export function parseXml(input) {
  const bytes = typeof input === 'string' ? Buffer.from(input, 'utf8') : Buffer.from(input);
  if (bytes.length > MAX_XML_BYTES) throw new Error('XML body larger than 1 MiB');
  let text;
  try {
    text = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(bytes);
  } catch {
    throw new Error('XML body is not valid UTF-8');
  }
  if (text.charCodeAt(0) === 0xfeff) text = text.slice(1);
  if (CONTROL_CHARS.test(text)) throw new Error('control character in XML body');
  let i = 0;
  const stack = [];
  let root = null;
  const fail = (message) => {
    throw new Error(`${message} at offset ${i}`);
  };
  const readName = () => {
    const start = i;
    if (!NAME_START.test(text[i] ?? '')) fail('expected a name');
    while (i < text.length && NAME_CHAR.test(text[i])) i++;
    return text.slice(start, i);
  };
  const skipSpace = () => {
    while (i < text.length && /\s/.test(text[i])) i++;
  };
  while (i < text.length) {
    if (text.startsWith('<?', i)) {
      const end = text.indexOf('?>', i + 2);
      if (end === -1) fail('unterminated processing instruction');
      i = end + 2;
    } else if (text.startsWith('<!--', i)) {
      const end = text.indexOf('-->', i + 4);
      if (end === -1) fail('unterminated comment');
      i = end + 3;
    } else if (text.startsWith('<![CDATA[', i)) {
      if (stack.length === 0) fail('CDATA outside the root element');
      const end = text.indexOf(']]>', i + 9);
      if (end === -1) fail('unterminated CDATA');
      stack[stack.length - 1].text += text.slice(i + 9, end);
      i = end + 3;
    } else if (text.startsWith('<!', i)) {
      fail('DOCTYPE and other declarations are refused');
    } else if (text.startsWith('</', i)) {
      i += 2;
      const name = readName();
      skipSpace();
      if (text[i] !== '>') fail('malformed end tag');
      i++;
      const open = stack.pop();
      if (!open || open.name !== name) fail(`mismatched end tag </${name}>`);
      if (stack.length === 0) root = open;
    } else if (text[i] === '<') {
      i++;
      if (root) fail('content after the root element');
      const node = { name: readName(), attrs: {}, children: [], text: '' };
      for (;;) {
        const before = i;
        skipSpace();
        if (text.startsWith('/>', i)) {
          i += 2;
          if (stack.length === 0) root = node;
          else stack[stack.length - 1].children.push(node);
          break;
        }
        if (text[i] === '>') {
          i++;
          if (stack.length > 0) stack[stack.length - 1].children.push(node);
          stack.push(node);
          if (stack.length > MAX_XML_DEPTH) fail('XML nested too deeply');
          break;
        }
        if (i === before) fail('expected whitespace before an attribute');
        const attrName = readName();
        skipSpace();
        if (text[i] !== '=') fail('expected = after attribute name');
        i++;
        skipSpace();
        const quote = text[i];
        if (quote !== '"' && quote !== "'") fail('expected a quoted attribute value');
        const end = text.indexOf(quote, i + 1);
        if (end === -1) fail('unterminated attribute value');
        const raw = text.slice(i + 1, end);
        if (raw.includes('<')) fail('< in attribute value');
        if (Object.hasOwn(node.attrs, attrName)) fail(`duplicate attribute ${attrName}`);
        node.attrs[attrName] = decodeEntities(raw, `attribute ${attrName}`);
        i = end + 1;
      }
    } else {
      const next = text.indexOf('<', i);
      const chunk = text.slice(i, next === -1 ? text.length : next);
      if (stack.length === 0) {
        if (chunk.trim() !== '') fail('text outside the root element');
      } else {
        stack[stack.length - 1].text += decodeEntities(chunk, `<${stack[stack.length - 1].name}>`);
      }
      i = next === -1 ? text.length : next;
    }
  }
  if (stack.length > 0) throw new Error(`unclosed element <${stack[stack.length - 1].name}>`);
  if (!root) throw new Error('no root element');
  return root;
}

function expectRoot(node, name) {
  if (node.name !== name) throw new Error(`expected <${name}> root, got <${node.name}>`);
  return node;
}

/** Trimmed text of the first child with this name (the first occurrence wins), or null. */
function childText(node, name) {
  const child = node.children.find((c) => c.name === name);
  return child ? child.text.trim() : null;
}

function nonEmpty(value) {
  return value === null || value === undefined || value === '' ? null : value;
}

/** "true"/"false" in any case -> boolean; anything else, empty or missing -> null. */
export function parseBool(value) {
  if (value === null || value === undefined) return null;
  const v = value.trim().toLowerCase();
  if (v === 'true') return true;
  if (v === 'false') return false;
  return null;
}

function parseIntOrNull(value) {
  if (value === null || value === undefined || !/^-?\d{1,15}$/.test(value.trim())) return null;
  return Number(value.trim());
}

/** "6916 ms" (or "6916") -> 6916. Non-numeric, negative or longer than 15 digits -> null. */
export function parseMilliseconds(value) {
  if (value === null || value === undefined) return null;
  const m = /^(\d{1,15})(?:\s*ms)?$/i.exec(value.trim());
  return m ? Number(m[1]) : null;
}

const MAC_PATTERN = /^[0-9a-f]{2}([:-])[0-9a-f]{2}(?:\1[0-9a-f]{2}){4}$/i;

/** "02-1A-2B-3C-4D-5E" -> "02:1a:2b:3c:4d:5e"; anything else -> null. */
export function normaliseMac(value) {
  if (value === null || value === undefined || !MAC_PATTERN.test(value.trim())) return null;
  return value.trim().toLowerCase().replace(/-/g, ':');
}

/** GET /query/device-info. Only the fields the app uses; see docs/protocols/roku.md. */
export function parseDeviceInfo(body) {
  const root = expectRoot(parseXml(body), 'device-info');
  const t = (name) => nonEmpty(childText(root, name));
  const powerMode = t('power-mode');
  const ecpSettingMode = t('ecp-setting-mode');
  return {
    serialNumber: t('serial-number'),
    deviceId: t('device-id'),
    udn: t('udn'),
    vendorName: t('vendor-name'),
    modelName: t('model-name'),
    modelNumber: t('model-number'),
    displayName:
      t('user-device-name') ?? t('friendly-device-name') ?? t('default-device-name') ?? t('friendly-model-name') ?? t('model-name') ?? 'Roku',
    userDeviceLocation: t('user-device-location'),
    isTV: parseBool(t('is-tv')) ?? false,
    softwareVersion: t('software-version'),
    softwareBuild: t('software-build'),
    networkType: t('network-type'),
    wifiMAC: normaliseMac(t('wifi-mac')),
    ethernetMAC: normaliseMac(t('ethernet-mac')),
    powerMode,
    isPoweredOn: powerMode === 'PowerOn',
    ecpSettingMode: ecpSettingMode === null ? null : ecpSettingMode.toLowerCase(),
    supportsWakeOnWLAN: parseBool(t('supports-wake-on-wlan')) ?? false,
    supportsFindRemote: parseBool(t('supports-find-remote')) ?? false,
    supportsTVPowerControl: parseBool(t('supports-tv-power-control')),
    supportsAudioVolumeControl: parseBool(t('supports-audio-volume-control')),
  };
}

function appFromNode(node) {
  return { id: nonEmpty(node.attrs.id?.trim()), name: node.text.trim(), type: nonEmpty(node.attrs.type?.trim()) };
}

/** GET /query/apps. Entries without an id are dropped; a repeated id keeps its first entry. */
export function parseApps(body) {
  const root = expectRoot(parseXml(body), 'apps');
  const seen = new Set();
  const apps = [];
  for (const node of root.children) {
    if (node.name !== 'app') continue;
    const app = appFromNode(node);
    if (app.id === null || seen.has(app.id)) continue;
    seen.add(app.id);
    apps.push(app);
  }
  return apps;
}

/** GET /query/active-app. The home screen is <app>Roku</app> without an id. */
export function parseActiveApp(body) {
  const root = expectRoot(parseXml(body), 'active-app');
  const appNode = root.children.find((c) => c.name === 'app');
  const app = appNode ? appFromNode(appNode) : null;
  return {
    appId: app?.id ?? null,
    name: app ? nonEmpty(app.name) : null,
    type: app?.type ?? null,
    isHome: app === null || app.id === null,
    screensaverActive: root.children.some((c) => c.name === 'screensaver'),
  };
}

export const MEDIA_STATES = ['none', 'close', 'open', 'startup', 'buffer', 'play', 'pause', 'stop', 'finished', 'error'];

/** GET /query/media-player. An unknown state attribute becomes "unknown". */
export function parseMediaPlayer(body) {
  const root = expectRoot(parseXml(body), 'player');
  const plugin = root.children.find((c) => c.name === 'plugin');
  const raw = root.attrs.state?.trim().toLowerCase() ?? null;
  return {
    state: raw !== null && MEDIA_STATES.includes(raw) ? raw : 'unknown',
    error: parseBool(root.attrs.error ?? null) ?? false,
    appId: nonEmpty(plugin?.attrs.id?.trim()),
    positionMs: parseMilliseconds(childText(root, 'position')),
    durationMs: parseMilliseconds(childText(root, 'duration')),
    isLive: parseBool(childText(root, 'is_live')) ?? false,
  };
}

/** GET /query/tv-channels. Channels without a number are dropped. */
export function parseTvChannels(body) {
  const root = expectRoot(parseXml(body), 'tv-channels');
  return root.children
    .filter((c) => c.name === 'channel')
    .map((c) => ({
      number: nonEmpty(childText(c, 'number')),
      name: nonEmpty(childText(c, 'name')),
      userHidden: parseBool(childText(c, 'user-hidden')) ?? false,
    }))
    .filter((c) => c.number !== null);
}

/** GET /query/tv-active-channel. null when there is no <channel> with a number. */
export function parseTvActiveChannel(body) {
  const root = expectRoot(parseXml(body), 'tv-channel');
  const c = root.children.find((n) => n.name === 'channel');
  const number = c ? nonEmpty(childText(c, 'number')) : null;
  if (number === null) return null;
  return {
    number,
    name: nonEmpty(childText(c, 'name')),
    activeInput: parseBool(childText(c, 'active-input')) ?? false,
    programTitle: nonEmpty(childText(c, 'program-title')),
  };
}

/** GET /query/audio-device (Roku OS 16.1+). Volume outside 0...100 -> null. */
export function parseAudioDevice(body) {
  const root = expectRoot(parseXml(body), 'audio-device');
  const global = root.children.find((c) => c.name === 'global');
  const volume = global ? parseIntOrNull(childText(global, 'volume')) : null;
  return {
    volume: volume !== null && volume >= 0 && volume <= 100 ? volume : null,
    muted: global ? parseBool(childText(global, 'muted')) : null,
  };
}

/** GET / (UPnP root device description at the SSDP LOCATION). */
export function parseRootDescription(body) {
  const root = expectRoot(parseXml(body), 'root');
  const device = root.children.find((c) => c.name === 'device');
  if (!device) throw new Error('no <device>');
  const t = (name) => nonEmpty(childText(device, name));
  return {
    isRokuECP: t('deviceType') === 'urn:roku-com:device:player:1-0',
    friendlyName: t('friendlyName'),
    manufacturer: t('manufacturer'),
    modelName: t('modelName'),
    serialNumber: t('serialNumber'),
    udn: t('UDN'),
  };
}

export const PARSERS = {
  deviceInfo: parseDeviceInfo,
  apps: parseApps,
  activeApp: parseActiveApp,
  mediaPlayer: parseMediaPlayer,
  tvChannels: parseTvChannels,
  tvActiveChannel: parseTvActiveChannel,
  audioDevice: parseAudioDevice,
  rootDescription: parseRootDescription,
};

// ------------------------------------------------------------------ errors

export const OUTCOMES = ['ok', 'limitedMode', 'controlDisabled', 'forbidden', 'notFound', 'badRequest', 'otherError', 'unreachable'];

/**
 * Maps an ECP HTTP response to the outcome the app acts on. `unreachable` (no HTTP response at all:
 * refused, reset or timed out) is decided by the transport, before this function.
 */
export function classifyResponse({ status, body }) {
  if (status >= 200 && status <= 299) return 'ok';
  const text = Buffer.isBuffer(body) ? body.toString('utf8') : String(body ?? '');
  if (status === 403 && text.toLowerCase().includes(LIMITED_MODE_MARKER)) return 'limitedMode';
  if (status === 401) return 'controlDisabled';
  if (status === 403) return 'forbidden';
  if (status === 404) return 'notFound';
  if (status === 400) return 'badRequest';
  return 'otherError';
}

// ------------------------------------------------------------------ requests

const UNRESERVED = /^[A-Za-z0-9\-._~]$/;

/** Percent-encodes a path segment or query component: all but ASCII unreserved, as UTF-8, uppercase hex. */
export function encodeComponent(value) {
  let out = '';
  for (const ch of String(value)) {
    if (UNRESERVED.test(ch)) out += ch;
    else for (const b of Buffer.from(ch, 'utf8')) out += '%' + b.toString(16).toUpperCase().padStart(2, '0');
  }
  return out;
}

/** Control characters (C0, DEL, C1) have no on-screen-keyboard meaning and are not sent. */
const NOT_TYPEABLE = /[\u0000-\u001F\u007F-\u009F]/;

/** One keypress target per Unicode scalar of the NFC-normalised text: "é€" -> [Lit_%C3%A9, Lit_%E2%82%AC]. */
export function literalKeypressTargets(text) {
  return [...String(text).normalize('NFC')].filter((ch) => !NOT_TYPEABLE.test(ch)).map((ch) => `/keypress/Lit_${encodeComponent(ch)}`);
}

export function keyTarget(action, key) {
  if (!['keypress', 'keydown', 'keyup'].includes(action)) throw new Error(`unknown key action ${action}`);
  return `/${action}/${encodeComponent(key)}`;
}

/** POST target for launching an app, with optional ordered [name, value] parameters. */
export function launchTarget(appId, params = []) {
  const query = params.map(([k, v]) => `${encodeComponent(k)}=${encodeComponent(v)}`).join('&');
  return `/launch/${encodeComponent(appId)}${query ? `?${query}` : ''}`;
}

export function iconTarget(appId) {
  return `/query/icon/${encodeComponent(appId)}`;
}

// ------------------------------------------------------------------ SSDP

function isPrivateIPv4(host) {
  if (!/^\d{1,3}(\.\d{1,3}){3}$/.test(host)) return false;
  const parts = host.split('.').map(Number);
  if (parts.some((p) => p > 255)) return false;
  const [a, b] = parts;
  return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168) || (a === 169 && b === 254);
}

/**
 * Parses an SSDP answer to M-SEARCH ST: roku:ecp. Accepts CRLF or LF line ends, any header case
 * and a missing final blank line; the first occurrence of a header wins. Requires status 200,
 * ST roku:ecp and an http LOCATION whose host is an RFC 1918 or link-local IPv4 address equal to
 * the datagram's source address. Throws on anything else (the datagram is then ignored).
 */
export function parseSsdpResponse(input, fromAddress) {
  const bytes = typeof input === 'string' ? Buffer.from(input, 'utf8') : Buffer.from(input);
  if (bytes.length > MAX_SSDP_BYTES) throw new Error('datagram larger than 8 KiB');
  if (bytes.includes(0)) throw new Error('NUL byte in datagram');
  let text;
  try {
    text = new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  } catch {
    throw new Error('datagram is not valid UTF-8');
  }
  const lines = text.split(/\r?\n/);
  if (!/^HTTP\/1\.[01] 200(?: .*)?$/i.test(lines[0]?.trim() ?? '')) throw new Error('not an HTTP 200 answer');
  const headers = new Map();
  for (const line of lines.slice(1)) {
    if (line.trim() === '') break;
    const colon = line.indexOf(':');
    if (colon <= 0) continue;
    const name = line.slice(0, colon).trim().toLowerCase();
    if (!headers.has(name)) headers.set(name, line.slice(colon + 1).trim());
  }
  const st = headers.get('st');
  if (st === undefined || st.toLowerCase() !== 'roku:ecp') throw new Error('not a Roku ECP answer');
  const location = headers.get('location');
  if (!location) throw new Error('no LOCATION header');
  const m = /^http:\/\/(\d{1,3}(?:\.\d{1,3}){3})(?::(\d{1,5}))?(?:\/.*)?$/i.exec(location);
  if (!m) throw new Error('LOCATION is not http://<IPv4>[:port]/');
  const host = m[1];
  const port = m[2] === undefined ? 80 : Number(m[2]);
  if (port < 1 || port > 65535) throw new Error('LOCATION port out of range');
  if (!isPrivateIPv4(host)) throw new Error('LOCATION host is not a private IPv4 address');
  if (host !== fromAddress) throw new Error('LOCATION host differs from the datagram source');
  const serial = /^uuid:roku:ecp:([A-Za-z0-9]{1,64})$/i.exec(headers.get('usn') ?? '');
  let wakeupMAC = null;
  let wakeupTimeoutSeconds = null;
  for (const part of (headers.get('wakeup') ?? '').split(';')) {
    const eq = part.indexOf('=');
    if (eq <= 0) continue;
    const key = part.slice(0, eq).trim().toLowerCase();
    const value = part.slice(eq + 1).trim();
    if (key === 'mac') wakeupMAC = normaliseMac(value);
    if (key === 'timeout' && /^\d{1,4}$/.test(value)) wakeupTimeoutSeconds = Number(value);
  }
  const maxAge = /(?:^|,)\s*max-age\s*=\s*(\d{1,9})\s*(?:,|$)/i.exec(headers.get('cache-control') ?? '');
  return {
    serialNumber: serial ? serial[1] : null,
    host,
    port,
    wakeupMAC,
    wakeupTimeoutSeconds,
    maxAgeSeconds: maxAge ? Number(maxAge[1]) : null,
  };
}

/** Wake-on-LAN magic packet: 6 x 0xFF, then the MAC 16 times (102 bytes). */
export function magicPacket(mac) {
  const normalised = normaliseMac(mac);
  if (!normalised) throw new Error(`invalid MAC ${mac}`);
  const macBytes = Buffer.from(normalised.split(':').map((h) => parseInt(h, 16)));
  return Buffer.concat([Buffer.alloc(6, 0xff), ...Array.from({ length: 16 }, () => macBytes)]);
}

// ------------------------------------------------------------------ fixture helpers

/**
 * Bytes of a fixture entry. Exactly one of: "body" (UTF-8 text), "bodyBase64", "bodyFile" (path
 * relative to the fixture folder) or "generate" (see generated()). None of them: empty body.
 * The same keys with the "datagram" prefix are used for SSDP datagrams.
 */
export function fixtureBytes(entry, readFile, prefix = 'body') {
  const key = (suffix) => (prefix === 'body' ? `body${suffix}` : `${prefix}${suffix}`);
  if (typeof entry[prefix] === 'string') return Buffer.from(entry[prefix], 'utf8');
  if (typeof entry[key('Base64')] === 'string') return Buffer.from(entry[key('Base64')], 'base64');
  if (typeof entry[key('File')] === 'string') return readFile(entry[key('File')]);
  if (Array.isArray(entry.generate)) return generated(entry.generate);
  return Buffer.alloc(0);
}

/** "generate": [{ "text": "<a>", "count": 100 }, ...] -> each text repeated count times, concatenated. */
export function generated(parts) {
  return Buffer.from(parts.map(({ text, count }) => text.repeat(count)).join(''), 'utf8');
}
