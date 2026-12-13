// Roku ECP behaviour for the mock: routing, the "Control by mobile apps" policy, device state and
// the request log. Every status code, header and body choice is explained in
// docs/protocols/roku.md; values marked "unverified" there are modelled, not confirmed.
import { PROFILES, deviceInfoValue } from './profiles.mjs';
import * as X from './xml.mjs';
import { iconPngForApp } from './png.mjs';
import { hostFromHostHeader, isIpLiteral, isPrivateAddress, pickLocalAddressFor } from './netutil.mjs';

export const LIMITED_REFUSAL_BODY = 'ECP command not allowed in Limited mode.';
export const MODES = ['enabled', 'limited', 'disabled', 'permissive'];
export const LIMITED_POLICIES = ['strict', 'roku-doc'];
export const STANDBY_POWER_MODES = ['Ready', 'DisplayOff', 'Headless'];

const KEY_NAMES = [
  'Home', 'Rev', 'Fwd', 'Play', 'Select', 'Left', 'Right', 'Down', 'Up', 'Back', 'InstantReplay', 'Info',
  'Backspace', 'Search', 'Enter', 'FindRemote', 'VolumeDown', 'VolumeMute', 'VolumeUp', 'PowerOff', 'PowerOn',
  'Power', 'ChannelUp', 'ChannelDown', 'InputTuner', 'InputHDMI1', 'InputHDMI2', 'InputHDMI3', 'InputHDMI4',
  'InputAV1',
];
const KEYS_BY_LOWERCASE = new Map(KEY_NAMES.map((k) => [k.toLowerCase(), k]));
const TV_ONLY_KEYS = new Set([
  'VolumeDown', 'VolumeMute', 'VolumeUp', 'PowerOff', 'PowerOn', 'Power', 'ChannelUp', 'ChannelDown',
  'InputTuner', 'InputHDMI1', 'InputHDMI2', 'InputHDMI3', 'InputHDMI4', 'InputAV1',
]);
const INPUT_KEY_APPS = {
  InputTuner: 'tvinput.dtv',
  InputHDMI1: 'tvinput.hdmi1',
  InputHDMI2: 'tvinput.hdmi2',
  InputHDMI3: 'tvinput.hdmi3',
  InputHDMI4: 'tvinput.hdmi4',
  InputAV1: 'tvinput.cvbs',
};
const GET_ROUTES = {
  '/': 'root',
  '/query/device-info': 'device-info',
  '/query/apps': 'apps',
  '/query/active-app': 'active-app',
  '/query/media-player': 'media-player',
  '/query/tv-channels': 'tv-channels',
  '/query/tv-active-channel': 'tv-active-channel',
  '/query/audio-device': 'audio-device',
};
const SCREENSAVER = { id: '55545', type: 'ssvr', version: '2.1.4', name: 'Default screensaver' };
const MEDIA_DURATION_MS = 5_400_000;

function bool(value) {
  if (typeof value === 'boolean') return value;
  const v = String(value).toLowerCase();
  if (['1', 'true', 'on', 'yes'].includes(v)) return true;
  if (['0', 'false', 'off', 'no'].includes(v)) return false;
  throw new Error(`not a boolean: ${value}`);
}

function oneOf(value, allowed, name) {
  if (!allowed.includes(value)) throw new Error(`${name} must be one of ${allowed.join(', ')} (got ${value})`);
  return value;
}

function decodeSegment(segment) {
  try {
    return decodeURIComponent(segment);
  } catch {
    return null;
  }
}

/** Parses a Wake-on-LAN magic packet: 6 x 0xFF then the MAC 16 times (optional SecureOn tail). */
export function parseMagicPacket(buf) {
  if (buf.length < 102) return null;
  for (let i = 0; i < 6; i++) if (buf[i] !== 0xff) return null;
  const mac = buf.subarray(6, 12);
  for (let rep = 1; rep < 16; rep++) {
    if (!buf.subarray(6 + rep * 6, 12 + rep * 6).equals(mac)) return null;
  }
  return [...mac].map((b) => b.toString(16).padStart(2, '0')).join(':');
}

export class MockRoku {
  constructor(options = {}) {
    this.options = {
      profile: 'tv',
      mode: 'enabled',
      limitedPolicy: 'strict',
      power: 'on',
      fastTvStart: true,
      deepStandbyDelayMs: 0,
      allowHostnames: false,
      ecpSettingModeField: true,
      standbyPowerMode: null,
      latencyMs: 0,
      quiet: false,
      advertiseHost: null,
      ...options,
    };
    this.httpPort = 8060;
    this.log = [];
    this.seq = 0;
    this.reset();
  }

  /** Back to the start-up state (options), optionally with another profile. Clears the log. */
  reset(overrides = {}) {
    const o = { ...this.options, ...overrides };
    const profile = PROFILES[oneOf(o.profile, Object.keys(PROFILES), 'profile')];
    clearTimeout(this.deepTimer);
    this.profile = profile;
    this.state = {
      mode: oneOf(o.mode, MODES, 'mode'),
      limitedPolicy: oneOf(o.limitedPolicy, LIMITED_POLICIES, 'limitedPolicy'),
      power: oneOf(o.power, ['on', 'standby', 'deep'], 'power'),
      fastTvStart: bool(o.fastTvStart),
      deepStandbyDelayMs: Number(o.deepStandbyDelayMs) || 0,
      allowHostnames: bool(o.allowHostnames),
      ecpSettingModeField: bool(o.ecpSettingModeField),
      standbyPowerMode: o.standbyPowerMode ? oneOf(o.standbyPowerMode, STANDBY_POWER_MODES, 'standbyPowerMode') : profile.standbyPowerMode,
      latencyMs: Number(o.latencyMs) || 0,
      activeAppId: null,
      screensaver: false,
      media: { state: 'close', appId: null, positionMs: 0, durationMs: MEDIA_DURATION_MS, isLive: false },
      volume: 18,
      muted: false,
      channels: profile.channels.map((c) => ({ ...c })),
      channelIndex: 0,
      textBuffer: '',
      heldKeys: [],
    };
    if (overrides.profile) this.options.profile = overrides.profile;
    this.log = [];
    this.seq = 0;
  }

  get serverHeader() {
    const v = this.profile.softwareVersion;
    return `Roku/${v} UPnP/1.0 Roku/${v}`;
  }

  get powerModeValue() {
    return this.state.power === 'on' ? 'PowerOn' : this.state.standbyPowerMode;
  }

  app(id) {
    return this.profile.apps.find((a) => a.id === id) ?? null;
  }

  // ---------------------------------------------------------------- responses

  empty(status, reason) {
    return { status, reason, headers: [['Server', this.serverHeader], ['Content-Length', '0']], body: Buffer.alloc(0) };
  }

  xml(text) {
    const body = Buffer.from(text, 'utf8');
    return {
      status: 200,
      reason: 'OK',
      headers: [
        ['Server', this.serverHeader],
        ['Content-Length', String(body.length)],
        ['Cache-Control', 'no-cache'],
        ['Content-Type', 'text/xml; charset="utf-8"'],
      ],
      body,
    };
  }

  limitedRefusal() {
    const body = Buffer.from(LIMITED_REFUSAL_BODY, 'utf8');
    return {
      status: 403,
      reason: 'Forbidden',
      headers: [
        ['Server', this.serverHeader],
        ['Content-Length', String(body.length)],
        ['Content-Type', 'text/plain; charset="utf-8"'],
      ],
      body,
    };
  }

  png(body) {
    return {
      status: 200,
      reason: 'OK',
      headers: [
        ['Server', this.serverHeader],
        ['Content-Length', String(body.length)],
        ['Cache-Control', 'no-cache'],
        ['Content-Type', 'image/png'],
      ],
      body,
    };
  }

  json(status, object) {
    const body = Buffer.from(JSON.stringify(object, null, 2) + '\n', 'utf8');
    return {
      status,
      reason: status === 200 ? 'OK' : status === 404 ? 'Not Found' : 'Bad Request',
      headers: [
        ['Content-Type', 'application/json; charset=utf-8'],
        ['Content-Length', String(body.length)],
        ['Cache-Control', 'no-cache'],
      ],
      body,
    };
  }

  // ---------------------------------------------------------------- logging

  record(request, response, event, note) {
    const entry = {
      seq: ++this.seq,
      time: new Date().toISOString(),
      method: request.method,
      target: request.target,
      status: response.drop ? null : response.status,
      ...(event ? { event } : {}),
      ...(note ? { note } : {}),
    };
    this.log.push(entry);
    if (this.log.length > 5000) this.log.shift();
    if (!this.options.quiet) {
      const what = event ? ` ${JSON.stringify(event)}` : '';
      const why = note ? ` (${note})` : '';
      console.log(`[roku-mock] ${entry.time} ${request.method} ${request.target} -> ${entry.status ?? 'dropped'}${what}${why}`);
    }
    return response;
  }

  // ---------------------------------------------------------------- HTTP

  resolveRoute(pathname) {
    if (GET_ROUTES[pathname]) return { name: GET_ROUTES[pathname], method: 'GET' };
    let m;
    if ((m = /^\/query\/icon\/([^/]+)$/.exec(pathname))) return { name: 'icon', method: 'GET', rawId: m[1] };
    if ((m = /^\/(keypress|keydown|keyup)\/([^/]+)$/.exec(pathname))) return { name: m[1], method: 'POST', rawKey: m[2] };
    if ((m = /^\/launch\/([^/]+)$/.exec(pathname))) return { name: 'launch', method: 'POST', rawId: m[1] };
    if (pathname === '/search/browse') return { name: 'search', method: 'POST' };
    if (pathname === '/input') return { name: 'input', method: 'POST' };
    return null;
  }

  allowedInLimited(route) {
    if (['root', 'device-info', 'active-app'].includes(route.name)) return true;
    if (this.state.limitedPolicy === 'roku-doc') {
      if (route.name === 'launch') return true;
      if (route.name === 'keypress' && route.rawKey.toLowerCase().startsWith('lit_')) return true;
    }
    return false;
  }

  async handle(request) {
    let url;
    try {
      url = new URL(request.target, 'http://roku.invalid');
    } catch {
      return this.record(request, this.empty(400, 'Bad Request'), null, 'unparsable request target');
    }
    if (url.pathname.startsWith('/__mock/')) return this.admin(request, url);
    if (this.state.latencyMs > 0) await new Promise((r) => setTimeout(r, this.state.latencyMs));
    if (this.state.power === 'deep') return this.record(request, { drop: true }, null, 'deep standby: network is off');

    const host = request.get('host');
    if (host !== undefined && !this.state.allowHostnames) {
      const name = hostFromHostHeader(host);
      if (!isIpLiteral(name) && name.toLowerCase() !== 'localhost') {
        return this.record(request, this.empty(403, 'Forbidden'), null, `Host header "${host}" is not an IP literal`);
      }
    }
    if (this.state.mode === 'disabled') return this.record(request, this.empty(401, 'Unauthorized'), null, 'Control by mobile apps: Disabled');
    if (this.state.mode !== 'permissive' && !isPrivateAddress(request.remoteAddress)) {
      return this.record(request, this.empty(403, 'Forbidden'), null, `source ${request.remoteAddress} is not on the local network`);
    }

    const route = this.resolveRoute(url.pathname);
    if (!route) return this.record(request, this.empty(404, 'Not Found'), null, 'unknown endpoint');
    if (request.method !== route.method) return this.record(request, this.empty(400, 'Bad Request'), null, `${route.name} expects ${route.method}`);
    if (this.state.mode === 'limited' && !this.allowedInLimited(route)) {
      return this.record(request, this.limitedRefusal(), null, 'Control by mobile apps: Limited');
    }

    switch (route.name) {
      case 'root':
        return this.record(request, this.xml(this.rootDescription()));
      case 'device-info':
        return this.record(request, this.xml(this.deviceInfo()));
      case 'apps':
        return this.record(request, this.xml(X.appsXml(this.profile.apps)));
      case 'active-app':
        return this.record(request, this.xml(X.activeAppXml(this.app(this.state.activeAppId), this.state.screensaver ? SCREENSAVER : null)));
      case 'media-player':
        return this.record(request, this.xml(X.mediaPlayerXml(this.state.media, this.app(this.state.media.appId))));
      case 'icon': {
        const id = decodeSegment(route.rawId);
        if (id === null) return this.record(request, this.empty(400, 'Bad Request'), null, 'bad percent-encoding');
        if (!this.app(id)) return this.record(request, this.empty(404, 'Not Found'), null, `no app ${id}`);
        return this.record(request, this.png(iconPngForApp(id)));
      }
      case 'tv-channels':
        if (!this.profile.isTV) return this.record(request, this.empty(404, 'Not Found'), null, 'not a Roku TV');
        return this.record(request, this.xml(X.tvChannelsXml(this.state.channels)));
      case 'tv-active-channel':
        if (!this.profile.isTV) return this.record(request, this.empty(404, 'Not Found'), null, 'not a Roku TV');
        return this.record(request, this.xml(X.tvActiveChannelXml(this.state.channels[this.state.channelIndex] ?? null, this.state.activeAppId === 'tvinput.dtv')));
      case 'audio-device':
        if (!this.profile.supportsAudioDevice) return this.record(request, this.empty(404, 'Not Found'), null, 'query/audio-device needs Roku OS 16.1');
        return this.record(request, this.xml(X.audioDeviceXml(this.state.volume, this.state.muted)));
      case 'keypress':
      case 'keydown':
      case 'keyup':
        return this.key(request, route);
      case 'launch':
        return this.launch(request, route, url);
      case 'search':
        // Removed in Roku OS 12.0; a device on OS 16.0.4 still answered 200 without doing the search.
        return this.record(request, this.empty(200, 'OK'), { type: 'search', params: [...url.searchParams] }, 'search command removed in Roku OS 12.0: accepted, no effect');
      case 'input':
        return this.record(request, this.empty(200, 'OK'), { type: 'input', params: [...url.searchParams] });
      default:
        return this.record(request, this.empty(404, 'Not Found'));
    }
  }

  rootDescription() {
    const p = this.profile;
    return X.rootDescriptionXml({
      friendlyName: deviceInfoValue(p, 'friendly-device-name'),
      modelName: deviceInfoValue(p, 'model-name'),
      modelNumber: deviceInfoValue(p, 'model-number'),
      serialNumber: deviceInfoValue(p, 'serial-number'),
      udn: deviceInfoValue(p, 'udn'),
    });
  }

  deviceInfo() {
    const fields = [];
    for (const [name, value] of this.profile.deviceInfo) {
      if (name === 'ecp-setting-mode') {
        if (this.state.ecpSettingModeField) fields.push([name, this.state.mode]);
      } else if (name === 'power-mode') {
        fields.push([name, this.powerModeValue]);
      } else {
        fields.push([name, value]);
      }
    }
    return X.deviceInfoXml(fields);
  }

  key(request, route) {
    const action = route.name;
    const decoded = decodeSegment(route.rawKey);
    if (decoded === null) return this.record(request, this.empty(400, 'Bad Request'), null, 'bad percent-encoding in key');
    const accepted = this.empty(202, 'Accepted');

    if (decoded.toLowerCase().startsWith('lit_')) {
      const text = decoded.slice(4);
      if (text === '') return this.record(request, this.empty(400, 'Bad Request'), null, 'empty Lit_ key');
      const event = { type: 'text', action, text };
      if (this.state.power !== 'on') return this.record(request, accepted, event, 'ignored in standby');
      if (action !== 'keyup') this.state.textBuffer += text;
      return this.record(request, accepted, event, [...text].length > 1 ? 'more than one character after Lit_' : undefined);
    }

    const key = KEYS_BY_LOWERCASE.get(decoded.toLowerCase());
    if (!key) return this.record(request, this.empty(404, 'Not Found'), { type: 'key', action, key: decoded }, 'unknown key');
    const event = { type: 'key', action, key };

    if (action === 'keydown') {
      if (!this.state.heldKeys.includes(key)) this.state.heldKeys.push(key);
    } else if (action === 'keyup') {
      this.state.heldKeys = this.state.heldKeys.filter((k) => k !== key);
      return this.record(request, accepted, event);
    }

    if (!this.profile.isTV && TV_ONLY_KEYS.has(key)) {
      return this.record(request, accepted, event, 'streaming player: no local effect (HDMI-CEC to the TV if enabled)');
    }
    if (this.state.power !== 'on' && key !== 'PowerOn' && key !== 'Power') {
      return this.record(request, accepted, event, 'ignored in standby');
    }
    const note = this.applyKey(key);
    return this.record(request, accepted, event, note);
  }

  applyKey(key) {
    const s = this.state;
    const media = s.media;
    switch (key) {
      case 'Home':
        s.activeAppId = null;
        s.screensaver = false;
        this.closeMedia();
        return undefined;
      case 'Back':
        if (s.activeAppId && !s.activeAppId.startsWith('tvinput.')) {
          s.activeAppId = null;
          this.closeMedia();
        }
        return undefined;
      case 'Play':
        if (media.state === 'play') media.state = 'pause';
        else if (media.state === 'pause') media.state = 'play';
        else if (this.app(s.activeAppId)?.type === 'appl') this.startMedia(s.activeAppId);
        return undefined;
      case 'Rev':
      case 'InstantReplay':
        if (media.state !== 'close') media.positionMs = Math.max(0, media.positionMs - (key === 'Rev' ? 10_000 : 7_000));
        return undefined;
      case 'Fwd':
        if (media.state !== 'close') media.positionMs = Math.min(media.durationMs, media.positionMs + 10_000);
        return undefined;
      case 'Backspace':
        s.textBuffer = [...s.textBuffer].slice(0, -1).join('');
        return undefined;
      case 'VolumeUp':
        s.volume = Math.min(100, s.volume + 1);
        s.muted = false;
        return undefined;
      case 'VolumeDown':
        s.volume = Math.max(0, s.volume - 1);
        s.muted = false;
        return undefined;
      case 'VolumeMute':
        s.muted = !s.muted;
        return undefined;
      case 'PowerOn':
        s.power = 'on';
        clearTimeout(this.deepTimer);
        return undefined;
      case 'PowerOff':
        this.powerOff();
        return undefined;
      case 'Power':
        if (s.power === 'on') this.powerOff();
        else {
          s.power = 'on';
          clearTimeout(this.deepTimer);
        }
        return undefined;
      case 'ChannelUp':
      case 'ChannelDown':
        if (s.activeAppId !== 'tvinput.dtv') return 'not on the tuner input';
        this.stepChannel(key === 'ChannelUp' ? 1 : -1);
        return undefined;
      case 'InputTuner':
      case 'InputHDMI1':
      case 'InputHDMI2':
      case 'InputHDMI3':
      case 'InputHDMI4':
      case 'InputAV1': {
        const target = INPUT_KEY_APPS[key];
        if (!this.app(target)) return `this TV has no ${target}`;
        s.activeAppId = target;
        s.screensaver = false;
        this.closeMedia();
        return undefined;
      }
      default:
        return undefined;
    }
  }

  powerOff() {
    const s = this.state;
    s.power = 'standby';
    s.activeAppId = null;
    s.screensaver = false;
    this.closeMedia();
    if (!s.fastTvStart) {
      clearTimeout(this.deepTimer);
      this.deepTimer = setTimeout(() => {
        if (this.state.power === 'standby') this.state.power = 'deep';
      }, s.deepStandbyDelayMs);
    }
  }

  stepChannel(direction) {
    const channels = this.state.channels;
    if (channels.length === 0) return;
    let index = this.state.channelIndex;
    for (let i = 0; i < channels.length; i++) {
      index = (index + direction + channels.length) % channels.length;
      if (!channels[index].userHidden) break;
    }
    this.state.channelIndex = index;
  }

  closeMedia() {
    this.state.media = { state: 'close', appId: null, positionMs: 0, durationMs: MEDIA_DURATION_MS, isLive: false };
  }

  startMedia(appId) {
    this.state.media = { state: 'play', appId, positionMs: 0, durationMs: MEDIA_DURATION_MS, isLive: false };
  }

  launch(request, route, url) {
    const id = decodeSegment(route.rawId);
    if (id === null) return this.record(request, this.empty(400, 'Bad Request'), null, 'bad percent-encoding');
    const params = [...url.searchParams];
    const event = { type: 'launch', appId: id, params };
    const app = this.app(id);
    if (!app) return this.record(request, this.empty(404, 'Not Found'), event, 'app not installed');
    const s = this.state;
    s.activeAppId = id;
    s.screensaver = false;
    if (id === 'tvinput.dtv') {
      const wanted = params.find(([k]) => ['ch', 'chan', 'lcn'].includes(k.toLowerCase()))?.[1];
      const index = wanted === undefined ? -1 : s.channels.findIndex((c) => c.number === wanted);
      if (index >= 0) s.channelIndex = index;
      this.closeMedia();
    } else if (app.type === 'appl' && params.some(([k]) => k.toLowerCase() === 'contentid')) {
      this.startMedia(id);
    } else {
      this.closeMedia();
    }
    return this.record(request, this.empty(200, 'OK'), event, s.power === 'on' ? undefined : 'TV is in standby');
  }

  // ---------------------------------------------------------------- admin (test control, not ECP)

  snapshot() {
    const s = this.state;
    return {
      profile: this.profile.name,
      softwareVersion: this.profile.softwareVersion,
      mode: s.mode,
      limitedPolicy: s.limitedPolicy,
      power: s.power,
      powerMode: s.power === 'deep' ? null : this.powerModeValue,
      fastTvStart: s.fastTvStart,
      ecpSettingModeField: s.ecpSettingModeField,
      allowHostnames: s.allowHostnames,
      latencyMs: s.latencyMs,
      activeApp: s.activeAppId,
      screensaver: s.screensaver,
      media: s.media,
      volume: s.volume,
      muted: s.muted,
      channel: s.channels[s.channelIndex]?.number ?? null,
      channels: s.channels.length,
      textBuffer: s.textBuffer,
      heldKeys: s.heldKeys,
      httpPort: this.httpPort,
    };
  }

  applySettings(params) {
    const s = this.state;
    for (const [key, value] of params) {
      switch (key) {
        case 'mode':
          s.mode = oneOf(value, MODES, 'mode');
          break;
        case 'limitedPolicy':
          s.limitedPolicy = oneOf(value, LIMITED_POLICIES, 'limitedPolicy');
          break;
        case 'power':
          oneOf(value, ['on', 'standby', 'deep'], 'power');
          if (value === 'standby') this.powerOff();
          else {
            clearTimeout(this.deepTimer);
            s.power = value;
          }
          break;
        case 'fastTvStart':
          s.fastTvStart = bool(value);
          break;
        case 'deepStandbyDelayMs':
          s.deepStandbyDelayMs = Number(value) || 0;
          break;
        case 'standbyPowerMode':
          s.standbyPowerMode = oneOf(value, STANDBY_POWER_MODES, 'standbyPowerMode');
          break;
        case 'ecpSettingModeField':
          s.ecpSettingModeField = bool(value);
          break;
        case 'allowHostnames':
          s.allowHostnames = bool(value);
          break;
        case 'latencyMs':
          s.latencyMs = Math.max(0, Number(value) || 0);
          break;
        case 'screensaver':
          s.screensaver = bool(value);
          break;
        case 'activeApp':
          if (value === 'home' || value === '') s.activeAppId = null;
          else if (this.app(value)) s.activeAppId = value;
          else throw new Error(`no app ${value}`);
          break;
        case 'channels':
          s.channels = oneOf(value, ['default', 'empty'], 'channels') === 'empty' ? [] : this.profile.channels.map((c) => ({ ...c }));
          s.channelIndex = 0;
          break;
        case 'volume':
          s.volume = Math.min(100, Math.max(0, Number(value) || 0));
          break;
        case 'muted':
          s.muted = bool(value);
          break;
        case 'text':
          s.textBuffer = value;
          break;
        case 'media': {
          const state = oneOf(value, ['close', 'play', 'pause', 'buffer'], 'media');
          if (state === 'close') this.closeMedia();
          else {
            const appId = s.media.appId ?? s.activeAppId;
            if (this.app(appId)?.type !== 'appl') throw new Error('media needs an active app (set activeApp first)');
            s.media = { ...s.media, state, appId };
          }
          break;
        }
        case 'positionMs':
          s.media.positionMs = Math.min(s.media.durationMs, Math.max(0, Number(value) || 0));
          break;
        case 'isLive':
          s.media.isLive = bool(value);
          break;
        default:
          throw new Error(`unknown setting ${key}`);
      }
    }
  }

  admin(request, url) {
    const path = url.pathname;
    try {
      if (path === '/__mock/state' && request.method === 'GET') return this.json(200, this.snapshot());
      if (path === '/__mock/set' && request.method === 'POST') {
        this.applySettings([...url.searchParams]);
        return this.json(200, this.snapshot());
      }
      if (path === '/__mock/reset' && request.method === 'POST') {
        const profile = url.searchParams.get('profile');
        this.reset(profile ? { profile } : {});
        return this.json(200, this.snapshot());
      }
      if (path === '/__mock/log' && request.method === 'GET') return this.json(200, { entries: this.log });
      if (path === '/__mock/log' && request.method === 'DELETE') {
        this.log = [];
        return this.json(200, { entries: [] });
      }
      return this.json(404, { error: `unknown admin endpoint ${request.method} ${path}` });
    } catch (error) {
      return this.json(400, { error: error.message });
    }
  }

  // ---------------------------------------------------------------- SSDP and Wake-on-LAN

  /** Returns the SSDP answer for an M-SEARCH datagram, or null when the mock stays silent. */
  ssdpResponse(datagram, remoteAddress) {
    if (this.state.power === 'deep') return null;
    const lines = datagram.toString('latin1').split(/\r?\n/);
    if (!/^M-SEARCH \* HTTP\/1\.1$/i.test(lines[0]?.trim() ?? '')) return null;
    const headers = new Map();
    for (const line of lines.slice(1)) {
      const colon = line.indexOf(':');
      if (colon > 0) headers.set(line.slice(0, colon).trim().toLowerCase(), line.slice(colon + 1).trim());
    }
    if ((headers.get('man') ?? '').toLowerCase() !== '"ssdp:discover"') return null;
    const st = (headers.get('st') ?? '').toLowerCase();
    let searchTarget;
    let usn;
    const serial = deviceInfoValue(this.profile, 'serial-number');
    if (st === 'roku:ecp' || st === 'ssdp:all') {
      searchTarget = 'roku:ecp';
      usn = `uuid:roku:ecp:${serial}`;
    } else if (st === 'upnp:rootdevice') {
      searchTarget = 'upnp:rootdevice';
      usn = `uuid:${deviceInfoValue(this.profile, 'udn')}::upnp:rootdevice`;
    } else {
      return null;
    }
    const host = this.options.advertiseHost ?? pickLocalAddressFor(remoteAddress);
    const out = [
      'HTTP/1.1 200 OK',
      'Cache-Control: max-age=3600',
      `ST: ${searchTarget}`,
      `USN: ${usn}`,
      'Ext:',
      `Server: ${this.serverHeader}`,
      `LOCATION: http://${host}:${this.httpPort}/`,
    ];
    if (searchTarget === 'roku:ecp') out.push(`device-group.roku.com: ${this.profile.deviceGroup}`);
    // A Roku/9.2.0 capture wrote the MAC lowercase with dashes (the DIAL spec's example uses colons).
    if (this.profile.wakeupMac) out.push(`WAKEUP: MAC=${this.profile.wakeupMac.replace(/:/g, '-')};Timeout=${this.profile.wakeupTimeoutSeconds}`);
    const response = Buffer.from(out.join('\r\n') + '\r\n\r\n', 'latin1');
    this.log.push({ seq: ++this.seq, time: new Date().toISOString(), method: 'M-SEARCH', target: st, status: 200, event: { type: 'ssdp', from: remoteAddress } });
    if (!this.options.quiet) console.log(`[roku-mock] SSDP M-SEARCH ST=${st} from ${remoteAddress} -> answered`);
    return response;
  }

  /** Handles a Wake-on-LAN datagram. Returns true when it woke the TV from deep standby. */
  wake(datagram, remoteAddress) {
    const mac = parseMagicPacket(datagram);
    if (!mac) return false;
    const macs = [deviceInfoValue(this.profile, 'wifi-mac'), deviceInfoValue(this.profile, 'ethernet-mac')].filter(Boolean).map((m) => m.toLowerCase());
    const mine = macs.includes(mac);
    const woke = mine && this.state.power === 'deep';
    if (woke) this.state.power = 'standby';
    const note = mine ? undefined : 'magic packet for another MAC';
    this.log.push({ seq: ++this.seq, time: new Date().toISOString(), method: 'WOL', target: mac, status: null, event: { type: 'wol', from: remoteAddress, woke }, ...(note ? { note } : {}) });
    if (!this.options.quiet) console.log(`[roku-mock] Wake-on-LAN for ${mac} from ${remoteAddress}${woke ? ': network is back (standby)' : note ? ` (${note})` : ''}`);
    return woke;
  }
}
