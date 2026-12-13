// LG webOS mock TV (TEST ONLY): SSAP over WebSocket on ws + wss, pairing (prompt / PIN), client-key
// validation, the permission map, every SSAP URI of docs/protocols/lg.md section 7, subscriptions
// with pushes, the pointer input socket, power off + Wake-on-LAN, firmware profiles and fault
// injection. Static TV data comes from shared/protocol-fixtures/lg (single source of truth).
// Error texts that no real TV is known to send end in "(mock)": never match on them in app code.

import { randomBytes, randomInt, X509Certificate } from 'node:crypto';
import dgram from 'node:dgram';
import { EventEmitter } from 'node:events';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import http from 'node:http';
import https from 'node:https';
import net from 'node:net';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  buildStaticData, FIXTURE_HOST, FIXTURE_WS_PORT, FIXTURE_WSS_PORT, fuzzFrameBytes, fuzzMessageText, loadFixtures,
} from './fixtures.mjs';
import { parsePointerMessage } from './pointer-protocol.mjs';
import { acceptUpgrade, CloseCode, rejectUpgrade } from './websocket.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
export const DEFAULT_CERT = join(HERE, '..', 'certs', 'mock-tv.cert.pem');
export const DEFAULT_KEY = join(HERE, '..', 'certs', 'mock-tv.TEST-ONLY.key.pem');

const LIVE_TV = 'com.webos.app.livetv';
const BROWSER = 'com.webos.app.browser';
const REMOTE_CALLER = 'com.webos.platformstarfish';
const SSAP_CALLER = 'secondscreen.client';
const POINTER_PATH = /^\/resources\/([0-9a-f]{40})\/netinput\.pointer\.sock$/;
const RESOURCE_PATH = /^\/resources\/[0-9A-Za-z]+\/[\w.-]+\.png$/;
const PNG_1X1 = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==', 'base64');
const OK = Object.freeze({ returnValue: true });
const MAX_EVENTS = 2000;
const POINTER_MAX_MESSAGE = 8 * 1024;
const MOCK_SETTINGS = Object.freeze({ pictureMode: 'standard', backlight: '50', brightness: '50', contrast: '85', color: '50', soundMode: 'standard' });

/**
 * Firmware profiles (docs/protocols/lg.md section 12):
 * - webos26: webOS 26 generation (release 11.x): hello needs a payload, signed manifests are
 *   blacklisted, ws:3000 accepts TCP and closes, an Origin header gets 1008, volumeStatus shape.
 * - webos6: webOS 6: ws and wss open, media foreground service missing (404).
 * - legacy: webOS 3.5 / 4.x behaviours: flat volume shape, no tvpower turnOffScreen (404), screen
 *   off through com.webos.service.tv.power with standbyMode, no power-off processing push.
 */
export const PROFILES = Object.freeze({
  webos26: {
    strictHello: true, signedManifest: 'blacklist', wsMode: 'close-after-accept', rejectOrigin: true, volumeShape: 'status',
    tvpowerScreenOff: true, tvPowerService: false, mediaForeground: true, turnOffProcessing: true, systemInfo: null,
  },
  webos6: {
    strictHello: false, signedManifest: 'treat-as-unsigned', wsMode: 'open', rejectOrigin: false, volumeShape: 'status',
    tvpowerScreenOff: true, tvPowerService: false, mediaForeground: false, turnOffProcessing: true,
    systemInfo: { returnValue: true, features: { dvr: true }, receiverType: 'dvb', modelName: 'OLED55C1', serialNumber: '000AAAA00000' },
  },
  legacy: {
    strictHello: false, signedManifest: 'treat-as-unsigned', wsMode: 'open', rejectOrigin: false, volumeShape: 'flat',
    tvpowerScreenOff: false, tvPowerService: true, mediaForeground: true, turnOffProcessing: false,
    systemInfo: { returnValue: true, features: { '3d': false, dvr: true }, receiverType: 'dvb', modelName: 'OLED55C8PLA', serialNumber: '000AAAA00000' },
  },
});

export const DEFAULT_OPTIONS = Object.freeze({
  profile: 'webos26',
  host: '127.0.0.1', // listen address; use 0.0.0.0 only on a trusted development network
  advertisedHost: null, // host used in socketPath / icon URLs; default: the address the client connected to
  wsPort: FIXTURE_WS_PORT,
  wssPort: FIXTURE_WSS_PORT,
  wolPort: null, // UDP port for magic packets; null = no listener, 0 = ephemeral
  wolHost: null, // default: host
  wolOptional: false, // true: keep running without WOL when the UDP port cannot be bound
  cert: DEFAULT_CERT,
  key: DEFAULT_KEY,
  certPem: null,
  keyPem: null,
  fixtures: null, // preloaded fixtures (loadFixtures()); default: read from fixturesDir
  fixturesDir: undefined,
  prompt: 'accept', // accept | deny | timeout | manual
  promptDelayMs: 300,
  promptTimeoutMs: 120000, // the TV removes the prompt after 120 s (403 cancelled)
  pin: null, // PIN shown for PIN pairing; random 6 digits when null
  clientKeys: [], // keys the TV already knows
  registeredWithoutKey: false, // answer a key reuse with registered and an empty payload
  booting: 0, // number of register attempts answered with 400 prevent registering...
  noChannels: false, // no tuned channels: getChannelList closes the socket
  foregroundAppId: LIVE_TV,
  power: 'Active', // Active | Screen Off | Active Standby | off
  quickStart: false, // turnOff goes to Active Standby and stays reachable
  offDelayMs: 500, // turnOff: time until the TV drops its connections
  wakeDelayMs: 1500, // WOL: time until the TV accepts connections again
  fragmentSize: 0, // > 0: send every message in fragments of this many bytes
  noPong: false, // do not answer WebSocket pings
  ignoreDuplicateIds: true, // do not answer a request id already used on the connection
  controlUris: true, // ssap://mock/* test control URIs
  stateFile: null, // JSON file that persists issued client keys
  maxMessageBytes: 1024 * 1024, // inbound limit on the main socket (larger: close 1009)
  log: null, // function(line) for verbose logging (client keys are redacted)
});

const RUNTIME_OPTIONS = {
  prompt: (v) => ['accept', 'deny', 'timeout', 'manual'].includes(v),
  promptDelayMs: isNonNegativeInteger,
  promptTimeoutMs: isNonNegativeInteger,
  pin: (v) => v === null || (typeof v === 'string' && /^\d{4,8}$/.test(v)),
  registeredWithoutKey: isBoolean,
  booting: isNonNegativeInteger,
  noChannels: isBoolean,
  foregroundAppId: (v) => typeof v === 'string' && v.length > 0 && v.length <= 200,
  power: (v) => typeof v === 'string',
  quickStart: isBoolean,
  offDelayMs: isNonNegativeInteger,
  wakeDelayMs: isNonNegativeInteger,
  fragmentSize: isNonNegativeInteger,
  noPong: isBoolean,
  ignoreDuplicateIds: isBoolean,
  clientKeys: (v) => Array.isArray(v) && v.every((k) => typeof k === 'string' && /^[0-9A-Za-z_-]{1,256}$/.test(k)),
};

export class MockLgTv extends EventEmitter {
  constructor(options = {}) {
    super();
    this.options = { ...DEFAULT_OPTIONS, ...options };
    this.startOptions = { ...this.options };
    if (!Object.hasOwn(PROFILES, this.options.profile)) throw new Error(`unknown profile ${this.options.profile}`);
    if (!RUNTIME_OPTIONS.prompt(this.options.prompt)) throw new Error(`unknown prompt mode ${this.options.prompt}`);
    this.profileName = this.options.profile;
    this.profile = PROFILES[this.profileName];
    this.data = buildStaticData(this.options.fixtures ?? loadFixtures(this.options.fixturesDir));
    this.events = [];
    this.eventSeq = 0;
    this.connections = new Set();
    this.pointerHashes = new Map();
    this.sockets = new Set();
    this.timers = new Set();
    this.connSeq = 0;
    this.wsPort = null;
    this.wssPort = null;
    this.wolPort = null;
    this.routes = this.#buildRoutes();
    this.#resetState();
  }

  // ------------------------------------------------------------------ lifecycle

  async start() {
    const o = this.options;
    const cert = o.certPem ?? readFileSync(o.cert);
    const key = o.keyPem ?? readFileSync(o.key);
    this.certFingerprint256 = new X509Certificate(cert).fingerprint256;
    this.httpServer = http.createServer({ requestTimeout: 0 }, (req, res) => this.#onHttp(req, res));
    this.httpsServer = https.createServer({ cert, key, requestTimeout: 0 }, (req, res) => this.#onHttp(req, res));
    for (const [server, transport] of [[this.httpServer, 'ws'], [this.httpsServer, 'wss']]) {
      server.on('connection', (socket) => this.#onTcp(socket, transport));
      server.on('upgrade', (req, socket, head) => this.#onUpgrade(req, socket, head, transport));
      server.on('clientError', (_error, socket) => socket.destroy());
      server.on('tlsClientError', (error) => this.#event('tls-error', { message: error.code ?? error.message }));
    }
    try {
      await listen(this.httpServer, o.wsPort, o.host);
      await listen(this.httpsServer, o.wssPort, o.host);
    } catch (error) {
      await this.stop();
      throw error;
    }
    this.wsPort = this.httpServer.address().port;
    this.wssPort = this.httpsServer.address().port;
    if (o.wolPort !== null && o.wolPort !== undefined) {
      try {
        await this.#bindWol();
      } catch (error) {
        if (!o.wolOptional) {
          await this.stop();
          throw error;
        }
        this.#event('wol-unavailable', { message: error.message });
      }
    }
    this.#event('started', { profile: this.profileName, wsPort: this.wsPort, wssPort: this.wssPort, wolPort: this.wolPort });
    return this;
  }

  async stop() {
    for (const timer of this.timers) clearTimeout(timer);
    this.timers.clear();
    for (const conn of this.connections) conn.pairing = null;
    for (const socket of this.sockets) socket.destroy();
    const servers = [this.httpServer, this.httpsServer].filter((s) => s?.listening);
    await Promise.all(servers.map((s) => new Promise((resolve) => s.close(() => resolve()))));
    if (this.wolSocket) {
      const sock = this.wolSocket;
      this.wolSocket = null;
      await new Promise((resolve) => {
        try {
          sock.close(() => resolve());
        } catch {
          resolve();
        }
      });
    }
  }

  async #bindWol() {
    const o = this.options;
    const host = o.wolHost ?? o.host;
    const socket = dgram.createSocket({ type: net.isIPv6(host) ? 'udp6' : 'udp4', reuseAddr: true });
    await new Promise((resolve, reject) => {
      socket.once('error', reject);
      socket.bind(o.wolPort, host, () => {
        socket.off('error', reject);
        resolve();
      });
    });
    socket.on('error', (error) => this.#event('wol-error', { message: error.message }));
    socket.on('message', (msg) => this.#onWol(msg));
    this.wolSocket = socket;
    this.wolPort = socket.address().port;
  }

  // ------------------------------------------------------------------ public test API

  /** Accept the most recent pending pairing prompt (as the user would on the TV). */
  acceptPrompt() {
    const conn = this.#pendingPairing((p) => p.usesPrompt);
    return conn ? this.#acceptPairing(conn) : false;
  }

  declinePrompt() {
    const conn = this.#pendingPairing((p) => p.usesPrompt);
    return conn ? this.#endPairing(conn, 'prompt-declined') : false;
  }

  /** PIN currently shown on the TV, or null. */
  currentPin() {
    const conn = this.#pendingPairing((p) => p.pin !== null);
    return conn ? conn.pairing.pin : null;
  }

  /** A button on the TV's own remote (VOLUMEUP, VOLUMEDOWN, MUTE, CHANNELUP, CHANNELDOWN, POWER, ...). */
  pressRemote(button) {
    this.#event('tv-remote', { button });
    this.#applyButton(button, REMOTE_CALLER);
  }

  focusTextField() {
    this.state.imeFocused = true;
    this.#event('ime-focus', { focus: true });
    this.#push('keyboard', () => structuredClone(this.data.keyboardFocus));
  }

  blurTextField() {
    this.state.imeFocused = false;
    this.#event('ime-focus', { focus: false });
    this.#push('keyboard', () => {
      const payload = structuredClone(this.data.keyboardFocus);
      payload.currentWidget = { ...payload.currentWidget, focus: false };
      return payload;
    });
  }

  uninstallApp(appId) {
    const index = this.state.launchPoints.findIndex((lp) => lp.id === appId);
    if (index < 0) return false;
    const [launchPoint] = this.state.launchPoints.splice(index, 1);
    this.#event('app-uninstalled', { appId });
    this.#push('launchPoints', () => ({ ...launchPoint, change: 'removed', subscribed: true, returnValue: true }));
    if (this.state.foregroundAppId === appId) this.#setForeground(LIVE_TV);
    return true;
  }

  /** The TV turns off now: connections drop and new ones are refused until a magic packet arrives. */
  powerOff() {
    this.state.power = 'off';
    for (const conn of [...this.connections]) {
      for (const pointer of conn.pointers) dropSocket(pointer.ws);
      dropSocket(conn.ws);
    }
    this.#event('power', { state: 'off' });
  }

  /** As if a valid magic packet woke the TV. */
  wake(reason = 'api') {
    if (this.state.power !== 'off' && this.state.power !== 'Active Standby') return false;
    this.state.power = 'Active';
    this.#event('power', { state: 'Active', reason });
    this.#pushPower();
    return true;
  }

  /** Change options at run time (see RUNTIME_OPTIONS). */
  configure(patch) {
    if (!isPlainObject(patch)) throw new Error('configure expects an object');
    for (const [key, value] of Object.entries(patch)) {
      if (!Object.hasOwn(RUNTIME_OPTIONS, key)) throw new Error(`option ${key} cannot be changed at run time`);
      if (!RUNTIME_OPTIONS[key](value)) throw new Error(`invalid value for ${key}`);
    }
    const power = 'power' in patch ? normalizePower(patch.power) : null;
    for (const [key, value] of Object.entries(patch)) {
      if (key !== 'clientKeys' && key !== 'power') this.options[key] = value;
    }
    if ('clientKeys' in patch) {
      for (const k of patch.clientKeys) this.state.clientKeys.add(k);
      this.#saveState();
    }
    if ('booting' in patch) this.state.booting = patch.booting;
    if ('noPong' in patch) for (const conn of this.connections) conn.ws.autoPong = !patch.noPong;
    if ('foregroundAppId' in patch) this.#setForeground(patch.foregroundAppId);
    if (power === 'off') this.powerOff();
    else if (power && power !== this.state.power) {
      this.state.power = power;
      this.#pushPower();
    }
    this.#event('configured', { keys: Object.keys(patch) });
  }

  /** Reset options and TV state (volume, apps, power, ...) to the start values. Connections stay open. */
  reset() {
    this.options = { ...this.startOptions };
    for (const conn of this.connections) conn.ws.autoPong = !this.options.noPong;
    this.#resetState();
    this.#event('reset', {});
  }

  snapshot() {
    const s = this.state;
    const channel = this.data.channels[s.channelIndex];
    return {
      profile: this.profileName,
      power: s.power,
      volume: s.volume,
      muted: s.muted,
      soundOutput: s.soundOutput,
      foregroundAppId: s.foregroundAppId,
      playState: s.playState,
      channelId: this.options.noChannels ? null : channel?.channelId ?? null,
      imeText: s.imeText,
      imeFocused: s.imeFocused,
      launchPointIds: s.launchPoints.map((lp) => lp.id),
      connections: this.connections.size,
      registeredConnections: [...this.connections].filter((c) => c.registered).length,
      pairingPending: [...this.connections].some((c) => c.pairing),
      clientKeyCount: s.clientKeys.size,
    };
  }

  // ------------------------------------------------------------------ state

  #resetState() {
    const o = this.options;
    const keys = new Set(o.clientKeys);
    if (o.stateFile && existsSync(o.stateFile)) {
      try {
        const saved = JSON.parse(readFileSync(o.stateFile, 'utf8'));
        for (const k of saved.clientKeys ?? []) if (typeof k === 'string') keys.add(k);
      } catch {
        this.#event('state-file-unreadable', {});
      }
    }
    const channelIndex = Math.max(0, this.data.channels.findIndex((c) => c.channelId === this.data.currentChannel.channelId));
    this.state = {
      power: normalizePower(o.power),
      volume: 9,
      muted: false,
      soundOutput: 'tv_speaker',
      foregroundAppId: o.foregroundAppId,
      playState: null,
      channelIndex,
      launchPoints: structuredClone(this.data.launchPoints),
      imeText: '',
      imeFocused: false,
      tvPowerFirstOnError: false,
      clientKeys: keys,
      booting: o.booting,
    };
  }

  #saveState() {
    if (!this.options.stateFile) return;
    try {
      const body = { note: 'Telemote LG mock TV state: test data only, never real keys', clientKeys: [...this.state.clientKeys] };
      writeFileSync(this.options.stateFile, `${JSON.stringify(body, null, 2)}\n`);
    } catch (error) {
      this.#event('state-file-error', { message: error.message });
    }
  }

  #event(type, fields = {}) {
    const event = { seq: ++this.eventSeq, t: Date.now(), type, ...fields };
    this.events.push(event);
    if (this.events.length > MAX_EVENTS) this.events.splice(0, this.events.length - MAX_EVENTS);
    this.emit('event', event);
    return event;
  }

  #log(line) {
    if (this.options.log) this.options.log(line);
  }

  #later(ms, fn) {
    const timer = setTimeout(() => {
      this.timers.delete(timer);
      fn();
    }, ms);
    this.timers.add(timer);
    return timer;
  }

  #cancel(timer) {
    clearTimeout(timer);
    this.timers.delete(timer);
  }

  // ------------------------------------------------------------------ HTTP / upgrade

  #onTcp(socket, transport) {
    this.sockets.add(socket);
    socket.on('close', () => this.sockets.delete(socket));
    socket.on('error', () => {});
    if (this.state.power === 'off') {
      socket.destroy();
      return;
    }
    if (transport === 'ws' && this.profile.wsMode === 'close-after-accept') {
      this.#event('ws-port-closed', {});
      socket.destroy();
    }
  }

  #onHttp(req, res) {
    const path = pathOf(req.url);
    if (req.method === 'GET' && RESOURCE_PATH.test(path)) {
      res.writeHead(200, { 'Content-Type': 'image/png', 'Content-Length': PNG_1X1.length });
      res.end(PNG_1X1);
      return;
    }
    res.writeHead(404, { 'Content-Type': 'text/plain' });
    res.end('404 Not Found\n');
  }

  #onUpgrade(req, socket, head, transport) {
    socket.setTimeout?.(0);
    if (this.state.power === 'off') {
      socket.destroy();
      return;
    }
    const path = pathOf(req.url);
    if (path === '/') {
      const ws = acceptUpgrade(req, socket, head, { maxPayload: this.options.maxMessageBytes, autoPong: !this.options.noPong });
      if (!ws) return;
      if (this.profile.rejectOrigin && req.headers.origin !== undefined) {
        this.#event('origin-rejected', { transport });
        ws.close(CloseCode.POLICY_VIOLATION, 'invalid origin');
        return;
      }
      this.#onMainConnection(ws, transport, socket);
      return;
    }
    const match = POINTER_PATH.exec(path);
    if (match && this.pointerHashes.has(match[1])) {
      const owner = this.pointerHashes.get(match[1]);
      const ws = acceptUpgrade(req, socket, head, { maxPayload: POINTER_MAX_MESSAGE, autoPong: !this.options.noPong });
      if (ws) this.#onPointerConnection(ws, owner, transport);
      return;
    }
    this.#event('upgrade-rejected', { transport, path: match ? '/resources/<unknown>/netinput.pointer.sock' : path.slice(0, 100) });
    rejectUpgrade(socket, 404, 'Not Found');
  }

  // ------------------------------------------------------------------ main socket

  #onMainConnection(ws, transport, socket) {
    const conn = {
      id: ++this.connSeq, ws, transport, registered: false, permissions: new Set(), subs: new Map(), usedIds: new Set(),
      pairing: null, pointers: new Set(), localHost: formatHost(socket.localAddress),
    };
    this.connections.add(conn);
    this.#event('connected', { conn: conn.id, transport });
    ws.on('message', (text) => this.#onMessage(conn, text));
    ws.on('binary', (data) => this.#event('malformed-message', { conn: conn.id, error: 'binary frame', bytes: data.length }));
    ws.on('ping', (payload) => this.#event('ping', { conn: conn.id, payload: payload.toString('utf8') }));
    ws.on('pong', (payload) => this.#event('pong', { conn: conn.id, payload: payload.toString('utf8') }));
    ws.on('protocol-error', (e) => this.#event('protocol-error', { conn: conn.id, socket: 'main', code: e.code, reason: e.reason }));
    ws.on('close', (info) => this.#onMainClose(conn, info));
  }

  #onMainClose(conn, info) {
    this.connections.delete(conn);
    this.#clearPairing(conn);
    for (const pointer of conn.pointers) pointer.ws.close(CloseCode.GOING_AWAY, 'main socket closed');
    for (const [hash, owner] of this.pointerHashes) if (owner === conn) this.pointerHashes.delete(hash);
    this.#event('disconnected', { conn: conn.id, code: info.code });
  }

  #send(conn, frame) {
    const text = JSON.stringify(this.#localize(frame, conn));
    if (this.options.log) this.#log(`-> #${conn.id} ${truncate(redact(text))}`);
    conn.ws.send(text, { fragmentSize: this.options.fragmentSize });
  }

  #reply(conn, id, payload) {
    this.#send(conn, { type: 'response', id, payload });
  }

  #error(conn, id, error, payload = {}) {
    this.#send(conn, { type: 'error', id, error, payload });
  }

  /** Static data uses the fixture address; rewrite it to the address the client actually uses. */
  #localize(value, conn) {
    const host = this.options.advertisedHost ?? conn.localHost;
    const wsTarget = `${host}:${this.wsPort}`;
    const wssTarget = `${host}:${this.wssPort}`;
    const wsSource = `${FIXTURE_HOST}:${FIXTURE_WS_PORT}`;
    const wssSource = `${FIXTURE_HOST}:${FIXTURE_WSS_PORT}`;
    const map = (v) => {
      if (typeof v === 'string') return v.includes(FIXTURE_HOST) ? v.replaceAll(wsSource, wsTarget).replaceAll(wssSource, wssTarget) : v;
      if (Array.isArray(v)) return v.map(map);
      if (isPlainObject(v)) return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, map(x)]));
      return v;
    };
    return map(value);
  }

  #onMessage(conn, text) {
    if (this.options.log) this.#log(`<- #${conn.id} ${truncate(redact(text))}`);
    let msg;
    try {
      msg = JSON.parse(text);
    } catch {
      this.#event('malformed-message', { conn: conn.id, error: 'invalid JSON' });
      return;
    }
    if (!isPlainObject(msg)) {
      this.#event('malformed-message', { conn: conn.id, error: 'not a JSON object' });
      return;
    }
    switch (msg.type) {
      case 'hello':
        this.#onHello(conn, msg);
        return;
      case 'register':
        this.#onRegister(conn, msg);
        return;
      case 'request':
      case 'subscribe':
        this.#onRequest(conn, msg);
        return;
      case 'unsubscribe':
        // The TV matches on the id and sends no reply (docs section 8).
        if (conn.subs.delete(idKey(msg.id))) this.#event('unsubscribed', { conn: conn.id, id: msg.id });
        return;
      default:
        this.#event('malformed-message', { conn: conn.id, error: 'unknown type' });
    }
  }

  #onHello(conn, msg) {
    if (!Object.hasOwn(msg, 'payload') && this.profile.strictHello) {
      this.#event('hello-ignored', { conn: conn.id, reason: 'no payload key' });
      return;
    }
    this.#event('hello', { conn: conn.id });
    this.#send(conn, { type: 'hello', payload: this.data.hello[this.profileName] });
  }

  // ------------------------------------------------------------------ registration

  #onRegister(conn, msg) {
    const { id } = msg;
    const payload = isPlainObject(msg.payload) ? msg.payload : {};
    const pairingType = payload.pairingType ?? 'PROMPT';
    const presentedKey = payload['client-key'];
    this.#event('register', { conn: conn.id, pairingType, withKey: typeof presentedKey === 'string' });
    if (this.state.booting > 0) {
      this.state.booting -= 1;
      this.#error(conn, id, '400 prevent registering your device with TV');
      return;
    }
    const manifest = payload.manifest;
    if (!isPlainObject(manifest) || !Array.isArray(manifest.permissions)) {
      this.#error(conn, id, '400 invalid manifest (mock)');
      return;
    }
    const signed = Object.hasOwn(manifest, 'signatures') || Object.hasOwn(manifest, 'signed');
    if (signed && this.profile.signedManifest === 'blacklist') {
      this.#event('signed-manifest-rejected', { conn: conn.id });
      this.#error(conn, id, '403 Pairing rejected: blacklisted certificate detected');
      return;
    }
    // The mock never validates signatures: a signed manifest grants only its permission list.
    const permissions = new Set(manifest.permissions.filter((p) => typeof p === 'string'));
    if (typeof presentedKey === 'string' && this.state.clientKeys.has(presentedKey)) {
      this.#completeRegistration(conn, id, presentedKey, permissions, false);
      return;
    }
    if (typeof pairingType !== 'string' || !this.data.hello[this.profileName].pairingTypes.includes(pairingType)) {
      this.#error(conn, id, '400 unsupported pairingType (mock)');
      return;
    }
    this.#startPairing(conn, id, pairingType, permissions);
  }

  #startPairing(conn, id, pairingType, permissions) {
    this.#clearPairing(conn);
    const usesPin = ['PIN', 'LGSWITCH-PIN', 'COMBINED'].includes(pairingType);
    const usesPrompt = ['PROMPT', 'COMBINED'].includes(pairingType);
    const pin = usesPin ? this.options.pin ?? String(randomInt(0, 1_000_000)).padStart(6, '0') : null;
    const pairing = { id, pairingType, permissions, usesPrompt, pin, timers: [] };
    conn.pairing = pairing;
    this.#reply(conn, id, { pairingType, returnValue: true });
    if (usesPrompt) this.#event('prompt-shown', { conn: conn.id, pairingType });
    if (usesPin) this.#event('pin-shown', { conn: conn.id, pairingType, pin });
    const mode = this.options.prompt;
    if (usesPrompt && (mode === 'accept' || mode === 'deny')) {
      pairing.timers.push(this.#later(this.options.promptDelayMs, () => {
        if (conn.pairing !== pairing) return;
        if (mode === 'accept') this.#acceptPairing(conn);
        else this.#endPairing(conn, 'prompt-declined');
      }));
    }
    pairing.timers.push(this.#later(this.options.promptTimeoutMs, () => {
      if (conn.pairing === pairing) this.#endPairing(conn, 'prompt-timeout');
    }));
  }

  #pendingPairing(predicate) {
    let found = null;
    for (const conn of this.connections) if (conn.pairing && predicate(conn.pairing)) found = conn;
    return found;
  }

  #clearPairing(conn) {
    if (!conn.pairing) return;
    for (const timer of conn.pairing.timers) this.#cancel(timer);
    conn.pairing = null;
  }

  #issueKey() {
    const key = randomBytes(16).toString('hex');
    this.state.clientKeys.add(key);
    this.#saveState();
    return key;
  }

  #acceptPairing(conn) {
    const pairing = conn.pairing;
    if (!pairing || !this.connections.has(conn)) return false;
    this.#event('prompt-accepted', { conn: conn.id });
    this.#completeRegistration(conn, pairing.id, this.#issueKey(), pairing.permissions, true);
    return true;
  }

  #endPairing(conn, reason) {
    const pairing = conn.pairing;
    if (!pairing) return false;
    this.#clearPairing(conn);
    this.#event(reason, { conn: conn.id });
    this.#error(conn, pairing.id, '403 cancelled');
    return true;
  }

  #completeRegistration(conn, id, key, permissions, isNewKey) {
    this.#clearPairing(conn);
    conn.registered = true;
    conn.permissions = permissions;
    const payload = this.options.registeredWithoutKey && !isNewKey ? {} : { 'client-key': key };
    this.#send(conn, { type: 'registered', id, payload });
    this.#event('registered', { conn: conn.id, newKey: isNewKey });
  }

  #onSetPin(conn, id, payload) {
    const pairing = conn.pairing;
    if (!pairing || pairing.pin === null) {
      this.#error(conn, id, conn.registered ? '404 no such service or method' : '401 insufficient permissions (not registered)');
      return;
    }
    if (String(payload.pin ?? '') !== pairing.pin) {
      this.#event('pin-rejected', { conn: conn.id });
      this.#error(conn, id, '403 invalid pin (mock)');
      return;
    }
    this.#event('pin-accepted', { conn: conn.id });
    this.#completeRegistration(conn, pairing.id, this.#issueKey(), pairing.permissions, true);
  }

  // ------------------------------------------------------------------ requests

  #onRequest(conn, msg) {
    const { id, type } = msg;
    const uri = typeof msg.uri === 'string' ? msg.uri : '';
    const payload = isPlainObject(msg.payload) ? msg.payload : {};
    if (this.options.ignoreDuplicateIds && id !== undefined) {
      // A real TV does not answer a request that reuses an id on the same connection (docs 3.3).
      const key = idKey(id);
      if (conn.usedIds.has(key)) {
        this.#event('duplicate-id-ignored', { conn: conn.id, id });
        return;
      }
      if (conn.usedIds.size < 100_000) conn.usedIds.add(key);
    }
    this.#event('request', { conn: conn.id, type, uri: uri.slice(0, 200) });
    if (this.options.controlUris && uri.startsWith('ssap://mock/')) {
      this.#onControl(conn, id, uri.slice('ssap://mock/'.length), payload);
      return;
    }
    if (uri === 'ssap://pairing/setPin') {
      this.#onSetPin(conn, id, payload);
      return;
    }
    const route = uri.startsWith('ssap://') ? this.routes.get(uri.slice('ssap://'.length)) : undefined;
    if (!conn.registered && !route?.preRegister) {
      this.#error(conn, id, '401 insufficient permissions (not registered)');
      return;
    }
    if (!route || (route.when && !route.when(this.profile))) {
      this.#error(conn, id, '404 no such service or method');
      return;
    }
    if (route.signedOnly) {
      this.#error(conn, id, '401 insufficient permissions');
      return;
    }
    if (route.permissions && !route.permissions.some((p) => conn.permissions.has(p))) {
      this.#error(conn, id, '401 insufficient permissions');
      return;
    }
    const subscribe = type === 'subscribe' && Boolean(route.topic);
    if (subscribe) conn.subs.set(idKey(id), { id, topic: route.topic });
    const ctx = {
      conn,
      id,
      payload,
      subscribe,
      reply: (p) => this.#reply(conn, id, subscribe ? { ...p, subscribed: true } : p),
      fail: (error, p = {}) => {
        if (subscribe) conn.subs.delete(idKey(id));
        this.#error(conn, id, error, p);
      },
    };
    route.handle(ctx);
  }

  #push(topic, makePayload) {
    for (const conn of this.connections) {
      if (!conn.registered) continue;
      for (const sub of conn.subs.values()) if (sub.topic === topic) this.#reply(conn, sub.id, makePayload(conn));
    }
  }

  /**
   * URI table. Permissions follow docs/protocols/lg.md section 6.3 (any one listed permission is
   * enough); `when` gates a URI by firmware profile (404 otherwise); `topic` makes it subscribable.
   */
  #buildRoutes() {
    const routes = new Map();
    const add = (uris, spec) => {
      for (const uri of [].concat(uris)) routes.set(uri, spec);
    };
    const AUDIO = ['CONTROL_AUDIO'];
    const SCREEN = ['CONTROL_TV_SCREEN', 'CONTROL_POWER'];
    const IME = ['CONTROL_INPUT_TEXT'];
    const fail500 = (ctx, errorText) => ctx.fail('500 Application error', { returnValue: false, errorCode: -1000, errorText: `${errorText} (mock)` });

    // Audio
    add('audio/volumeUp', { permissions: AUDIO, handle: (ctx) => { ctx.reply(OK); this.#changeVolume(+1, 'volumeUp', SSAP_CALLER); } });
    add('audio/volumeDown', { permissions: AUDIO, handle: (ctx) => { ctx.reply(OK); this.#changeVolume(-1, 'volumeDown', SSAP_CALLER); } });
    add('audio/setVolume', {
      permissions: AUDIO,
      handle: (ctx) => {
        const { volume } = ctx.payload;
        if (!Number.isInteger(volume) || volume < 0 || volume > 100) return fail500(ctx, 'volume must be an integer 0-100');
        ctx.reply(OK);
        this.state.volume = volume;
        return this.#pushVolume('setVolume', SSAP_CALLER);
      },
    });
    add('audio/setMute', {
      permissions: AUDIO,
      handle: (ctx) => {
        if (typeof ctx.payload.mute !== 'boolean') return fail500(ctx, 'mute must be a boolean');
        ctx.reply(OK);
        this.state.muted = ctx.payload.mute;
        return this.#pushVolume('setMute', SSAP_CALLER);
      },
    });
    add('audio/getVolume', { permissions: AUDIO, topic: 'volume', handle: (ctx) => ctx.reply(this.#volumePayload()) });
    add('audio/getStatus', { permissions: AUDIO, topic: 'audioStatus', handle: (ctx) => ctx.reply(this.#audioStatusPayload()) });
    add('com.webos.service.apiadapter/audio/getSoundOutput', {
      permissions: AUDIO, topic: 'soundOutput', handle: (ctx) => ctx.reply({ returnValue: true, soundOutput: this.state.soundOutput }),
    });
    add('com.webos.service.apiadapter/audio/changeSoundOutput', {
      permissions: AUDIO,
      handle: (ctx) => {
        const { output } = ctx.payload;
        if (typeof output !== 'string' || !/^[A-Za-z_]{1,40}$/.test(output)) return fail500(ctx, 'output must be a sound output name');
        ctx.reply(OK);
        this.state.soundOutput = output;
        return this.#push('soundOutput', () => ({ returnValue: true, soundOutput: output, subscribed: true }));
      },
    });

    // Apps
    const launch = (ctx) => this.#launch(ctx, ctx.payload.id);
    add(['system.launcher/launch', 'com.webos.applicationManager/launch'], { permissions: ['LAUNCH'], handle: launch });
    add('system.launcher/open', {
      permissions: ['LAUNCH'],
      handle: (ctx) => {
        ctx.reply({ returnValue: true, id: BROWSER, sessionId: sessionIdFor(BROWSER) });
        this.#event('open', { target: typeof ctx.payload.target === 'string' ? ctx.payload.target.slice(0, 200) : null });
        this.#setForeground(BROWSER);
      },
    });
    add('system.launcher/close', {
      permissions: ['CLOSE'],
      handle: (ctx) => {
        let appId = ctx.payload.id;
        if (typeof appId !== 'string' && typeof ctx.payload.sessionId === 'string') appId = appIdFromSession(ctx.payload.sessionId);
        if (typeof appId !== 'string' || appId === '') return fail500(ctx, 'id or sessionId required');
        ctx.reply(OK);
        this.#event('close-app', { appId });
        if (this.state.foregroundAppId === appId) this.#setForeground(LIVE_TV);
        return undefined;
      },
    });
    add('com.webos.applicationManager/listLaunchPoints', {
      permissions: ['READ_INSTALLED_APPS'],
      topic: 'launchPoints',
      handle: (ctx) => ctx.reply(ctx.subscribe
        ? { launchPoints: this.state.launchPoints, caseDetail: { change: ['NEWLIST_FROM_SDP'] }, returnValue: true }
        : { launchPoints: this.state.launchPoints, returnValue: true }),
    });
    add('com.webos.applicationManager/listApps', {
      permissions: ['READ_INSTALLED_APPS'], handle: (ctx) => ctx.reply({ returnValue: true, apps: this.data.apps }),
    });
    add('com.webos.applicationManager/getForegroundAppInfo', {
      permissions: ['READ_RUNNING_APPS'], topic: 'foregroundApp', handle: (ctx) => ctx.reply(this.#foregroundPayload()),
    });
    add('com.webos.media/getForegroundAppInfo', {
      permissions: ['READ_RUNNING_APPS'], topic: 'mediaForeground', when: (p) => p.mediaForeground,
      handle: (ctx) => ctx.reply(this.#mediaForegroundPayload()),
    });

    // Channels and inputs
    const liveTvOnly = (ctx) => {
      if (this.state.foregroundAppId === LIVE_TV && !this.options.noChannels) return true;
      ctx.fail('500 Application error');
      return false;
    };
    add('tv/channelUp', { permissions: ['CONTROL_INPUT_TV'], handle: (ctx) => { if (liveTvOnly(ctx)) { ctx.reply(OK); this.#stepChannel(+1); } } });
    add('tv/channelDown', { permissions: ['CONTROL_INPUT_TV'], handle: (ctx) => { if (liveTvOnly(ctx)) { ctx.reply(OK); this.#stepChannel(-1); } } });
    add('tv/openChannel', {
      permissions: ['CONTROL_INPUT_TV'],
      handle: (ctx) => {
        const { channelId, channelNumber } = ctx.payload;
        const index = this.options.noChannels ? -1 : this.data.channels.findIndex((c) =>
          (typeof channelId === 'string' && c.channelId === channelId) || (typeof channelNumber === 'string' && c.channelNumber === channelNumber));
        if (index < 0) return fail500(ctx, 'channel not found');
        ctx.reply(OK);
        this.#setForeground(LIVE_TV);
        return this.#setChannel(index);
      },
    });
    add('tv/switchInput', {
      permissions: ['CONTROL_INPUT_TV'],
      handle: (ctx) => {
        const input = this.data.inputs.find((i) => i.id === ctx.payload.inputId);
        if (!input) return fail500(ctx, 'unknown inputId');
        ctx.reply(OK);
        return this.#setForeground(input.appId);
      },
    });
    add('tv/getChannelList', {
      permissions: ['READ_TV_CHANNEL_LIST'],
      handle: (ctx) => {
        if (this.options.noChannels) {
          // Observed on webOS 6.0 without tuned channels: the TV closes the socket (lgtv2 README).
          this.#event('channel-list-closed-socket', { conn: ctx.conn.id });
          ctx.conn.ws.close(CloseCode.NORMAL);
          return;
        }
        ctx.reply({ returnValue: true, channelList: this.data.channels, channelListCount: this.data.channels.length });
      },
    });
    add('tv/getCurrentChannel', {
      permissions: ['READ_CURRENT_CHANNEL'], topic: 'currentChannel',
      handle: (ctx) => { if (liveTvOnly(ctx)) ctx.reply(this.#currentChannelPayload()); },
    });
    add('tv/getChannelProgramInfo', {
      permissions: ['READ_CURRENT_CHANNEL'],
      handle: (ctx) => {
        if (!liveTvOnly(ctx)) return;
        const c = this.data.channels[this.state.channelIndex];
        // Shape unverified (docs 7.3): minimal mock answer.
        ctx.reply({ returnValue: true, channel: { channelId: c.channelId, channelName: c.channelName, channelNumber: c.channelNumber }, programList: [] });
      },
    });
    add('tv/getExternalInputList', {
      permissions: ['READ_INPUT_DEVICE_LIST'], topic: 'inputs', handle: (ctx) => ctx.reply({ returnValue: true, devices: this.data.inputs }),
    });

    // Power and screen
    add('system/turnOff', { permissions: ['CONTROL_POWER'], handle: (ctx) => { ctx.reply(OK); this.#turnOff(); } });
    add('com.webos.service.tvpower/power/getPowerState', {
      permissions: ['READ_POWER_STATE'], topic: 'power', handle: (ctx) => ctx.reply(this.#powerPayload()),
    });
    add('com.webos.service.tvpower/power/turnOffScreen', {
      permissions: SCREEN,
      when: (p) => p.tvpowerScreenOff,
      handle: (ctx) => {
        ctx.reply(OK);
        if (this.state.power !== 'Active') return;
        this.state.power = 'Screen Off';
        this.#event('power', { state: 'Screen Off' });
        this.#pushPower();
      },
    });
    add('com.webos.service.tvpower/power/turnOnScreen', {
      permissions: SCREEN,
      handle: (ctx) => {
        // webOS 4.x keeps answering -102 even after a tv.power screen-off (docs 7.4).
        if (!this.profile.tvPowerService && this.state.power === 'Screen Off') {
          ctx.reply(OK);
          this.state.power = 'Active';
          this.#event('power', { state: 'Active' });
          this.#pushPower();
          return;
        }
        const state = this.profile.tvPowerService ? 'Active' : this.#powerPayload().state;
        ctx.fail('500 Application error', { returnValue: false, state, errorCode: '-102', errorText: "The current state must be 'Screen Off'" });
      },
    });
    const tvPower = (on) => (ctx) => {
      const mode = ctx.payload.standbyMode;
      if (mode !== 'active' && mode !== 'passive') {
        return ctx.fail('500 Application error', { returnValue: false, errorText: 'Invalid standbyMode !!', errorCode: 'POWER_ERROR_0003' });
      }
      if (!on) {
        this.state.power = 'Screen Off';
        this.state.tvPowerFirstOnError = true;
        this.#event('power', { state: 'Screen Off', service: 'tv.power' });
        return ctx.reply(OK);
      }
      const firstAfterOff = this.state.tvPowerFirstOnError;
      this.state.tvPowerFirstOnError = false;
      this.state.power = 'Active';
      this.#event('power', { state: 'Active', service: 'tv.power' });
      // The first turnOnScreen after a turnOffScreen reports an error yet turns the screen on.
      if (firstAfterOff) return ctx.fail('500 Application error', { returnValue: false, errorText: 'UnKnown Error', errorCode: 'POWER_ERROR_0005' });
      return ctx.reply(OK);
    };
    add('com.webos.service.tv.power/turnOffScreen', { permissions: SCREEN, when: (p) => p.tvPowerService, handle: tvPower(false) });
    add('com.webos.service.tv.power/turnOnScreen', { permissions: SCREEN, when: (p) => p.tvPowerService, handle: tvPower(true) });

    // Text input
    add('com.webos.service.ime/registerRemoteKeyboard', { permissions: IME, topic: 'keyboard', handle: (ctx) => ctx.reply({ returnValue: true }) });
    add('com.webos.service.ime/insertText', {
      permissions: IME,
      handle: (ctx) => {
        const { text, replace } = ctx.payload;
        if (typeof text !== 'string') return fail500(ctx, 'text must be a string');
        const replaceAll = replace === 1 || replace === true;
        this.state.imeText = replaceAll ? text : this.state.imeText + text;
        this.#event('ime', { action: 'insertText', text, replace: replace ?? 0 });
        return ctx.reply(OK);
      },
    });
    add('com.webos.service.ime/deleteCharacters', {
      permissions: IME,
      handle: (ctx) => {
        const { count } = ctx.payload;
        if (!Number.isInteger(count) || count < 0) return fail500(ctx, 'count must be a non-negative integer');
        const chars = Array.from(this.state.imeText);
        this.state.imeText = chars.slice(0, Math.max(0, chars.length - count)).join('');
        this.#event('ime', { action: 'deleteCharacters', count });
        return ctx.reply(OK);
      },
    });
    add('com.webos.service.ime/sendEnterKey', {
      permissions: IME, handle: (ctx) => { this.#event('ime', { action: 'sendEnterKey' }); ctx.reply(OK); },
    });

    // Pointer socket
    add('com.webos.service.networkinput/getPointerInputSocket', {
      permissions: ['CONTROL_MOUSE_AND_KEYBOARD'],
      handle: (ctx) => {
        const hash = randomBytes(20).toString('hex');
        this.pointerHashes.set(hash, ctx.conn);
        const scheme = ctx.conn.transport;
        const port = scheme === 'wss' ? FIXTURE_WSS_PORT : FIXTURE_WS_PORT;
        ctx.reply({ returnValue: true, socketPath: `${scheme}://${FIXTURE_HOST}:${port}/resources/${hash}/netinput.pointer.sock` });
      },
    });

    // Media keys
    for (const action of ['play', 'pause', 'stop', 'rewind', 'fastForward']) {
      add(`media.controls/${action}`, {
        permissions: ['CONTROL_INPUT_MEDIA_PLAYBACK'],
        handle: (ctx) => {
          ctx.reply(OK);
          this.#event('media', { action });
          const playState = { play: 'playing', pause: 'paused', stop: 'stopped' }[action];
          if (playState && this.state.foregroundAppId !== LIVE_TV) {
            this.state.playState = playState;
            this.#push('mediaForeground', () => ({ ...this.#mediaForegroundPayload(), subscribed: true }));
          }
        },
      });
    }

    // System
    add('system/getSystemInfo', { preRegister: true, handle: (ctx) => ctx.reply(this.profile.systemInfo ?? this.data.systemInfoWebos26) });
    add('api/getServiceList', { preRegister: true, handle: (ctx) => ctx.reply({ returnValue: true, services: this.data.services }) });
    add('com.webos.service.connectionmanager/getinfo', { permissions: ['READ_NETWORK_STATE'], handle: (ctx) => ctx.reply(this.data.networkInfo) });
    add('system.notifications/createToast', {
      permissions: ['WRITE_NOTIFICATION_TOAST'],
      handle: (ctx) => {
        const { message } = ctx.payload;
        if (typeof message !== 'string' || message === '') return fail500(ctx, 'message required');
        this.#event('toast', { message: message.slice(0, 200) });
        return ctx.reply({ returnValue: true, toastId: `com.webos.service.apiadapter-${Date.now()}` });
      },
    });
    add('settings/getSystemSettings', {
      permissions: ['READ_SETTINGS'],
      handle: (ctx) => {
        // Shape unverified (docs 7.6): minimal mock answer with fixed values.
        const keys = Array.isArray(ctx.payload.keys) ? ctx.payload.keys.filter((k) => typeof k === 'string' && Object.hasOwn(MOCK_SETTINGS, k)) : [];
        ctx.reply({ returnValue: true, category: typeof ctx.payload.category === 'string' ? ctx.payload.category : 'picture', settings: Object.fromEntries(keys.map((k) => [k, MOCK_SETTINGS[k]])) });
      },
    });
    add('settings/setSystemSettings', { signedOnly: true, handle: () => {} });
    add('com.webos.service.update/getCurrentSWInformation', { signedOnly: true, handle: () => {} });
    return routes;
  }

  // ------------------------------------------------------------------ behaviours

  #volumePayload({ cause, callerId } = {}) {
    const s = this.state;
    if (this.profile.volumeShape === 'flat') {
      // webOS 3.5 shape (aiopylgtv#26); the update form ("action":"changed") is a mock choice.
      return {
        returnValue: true, volumeMax: 100, muted: s.muted, scenario: `mastervolume_${s.soundOutput}`, volume: s.volume,
        action: cause ? 'changed' : 'requested', active: false, ...(cause ? { changed: [cause === 'setMute' || cause === 'mute' ? 'muted' : 'volume'] } : {}),
      };
    }
    const volumeStatus = { activeStatus: true, adjustVolume: true, maxVolume: 100, muteStatus: s.muted, volume: s.volume, mode: 'normal', soundOutput: s.soundOutput };
    if (cause) volumeStatus.cause = cause;
    return { volumeStatus, returnValue: true, callerId: callerId ?? SSAP_CALLER };
  }

  #audioStatusPayload(cause) {
    if (this.profile.volumeShape !== 'flat') return this.#volumePayload(cause ? { cause } : {});
    const s = this.state;
    return {
      returnValue: true, scenario: `mastervolume_${s.soundOutput}`, active: false, action: cause ? 'changed' : 'requested', volume: s.volume, mute: s.muted,
      ...(cause ? { changed: [cause === 'setMute' || cause === 'mute' ? 'mute' : 'volume'] } : {}),
    };
  }

  #pushVolume(cause, callerId) {
    this.#event('volume', { volume: this.state.volume, muted: this.state.muted, cause, callerId });
    this.#push('volume', () => this.#volumePayload({ cause, callerId }));
    this.#push('audioStatus', () => ({ ...this.#audioStatusPayload(cause), subscribed: true }));
  }

  #changeVolume(delta, cause, callerId) {
    this.state.volume = clamp(this.state.volume + delta, 0, 100);
    this.#pushVolume(cause, callerId);
  }

  #applyButton(name, callerId) {
    switch (name) {
      case 'VOLUMEUP':
        this.#changeVolume(+1, 'volumeUp', callerId);
        break;
      case 'VOLUMEDOWN':
        this.#changeVolume(-1, 'volumeDown', callerId);
        break;
      case 'MUTE':
        this.state.muted = !this.state.muted;
        this.#pushVolume('mute', callerId);
        break;
      case 'CHANNELUP':
        if (!this.options.noChannels) this.#stepChannel(+1);
        break;
      case 'CHANNELDOWN':
        if (!this.options.noChannels) this.#stepChannel(-1);
        break;
      case 'POWER':
        this.#turnOff();
        break;
      default:
        break;
    }
  }

  #launch(ctx, appId) {
    const known = typeof appId === 'string'
      && (this.state.launchPoints.some((lp) => lp.id === appId) || this.data.apps.some((a) => a.id === appId));
    if (!known) {
      ctx.fail('500 Application error', { returnValue: false, errorCode: -101, errorText: 'app not found (mock)' });
      return;
    }
    ctx.reply({ returnValue: true, id: appId, sessionId: sessionIdFor(appId) });
    this.#event('launch', { appId, params: isPlainObject(ctx.payload.params) ? ctx.payload.params : null, contentId: ctx.payload.contentId ?? null });
    this.#setForeground(appId);
  }

  #foregroundPayload() {
    return { appId: this.state.foregroundAppId, returnValue: true, windowId: '', processId: '' };
  }

  #mediaForegroundPayload() {
    const { foregroundAppId, playState } = this.state;
    return { foregroundAppInfo: playState && foregroundAppId !== LIVE_TV ? [{ appId: foregroundAppId, playState }] : [], returnValue: true };
  }

  #setForeground(appId) {
    if (this.state.foregroundAppId === appId) return;
    this.state.foregroundAppId = appId;
    this.state.playState = null;
    this.#event('foreground', { appId });
    this.#push('foregroundApp', () => ({ ...this.#foregroundPayload(), subscribed: true }));
    this.#push('mediaForeground', () => ({ ...this.#mediaForegroundPayload(), subscribed: true }));
  }

  #currentChannelPayload() {
    const payload = structuredClone(this.data.currentChannel);
    delete payload.subscribed;
    const channel = this.data.channels[this.state.channelIndex];
    if (channel && channel.channelId !== payload.channelId) {
      Object.assign(payload, {
        channelId: channel.channelId, channelNumber: channel.channelNumber, channelName: channel.channelName,
        physicalNumber: channel.physicalNumber, signalChannelId: channel.signalChannelId, channelModeId: channel.channelModeId,
        channelModeName: channel.channelModeName, channelTypeId: channel.channelTypeId, channelTypeName: channel.channelTypeName,
        isChannelChanged: true,
      });
    }
    return payload;
  }

  #setChannel(index) {
    if (index === this.state.channelIndex) return;
    this.state.channelIndex = index;
    this.#event('channel', { channelId: this.data.channels[index].channelId });
    if (this.state.foregroundAppId === LIVE_TV) this.#push('currentChannel', () => ({ ...this.#currentChannelPayload(), subscribed: true }));
  }

  #stepChannel(delta) {
    const count = this.data.channels.length;
    if (count === 0) return;
    this.#setChannel((this.state.channelIndex + delta + count) % count);
  }

  #powerPayload(extra = {}) {
    return { returnValue: true, state: this.state.power === 'off' ? 'Power Off' : this.state.power, ...extra };
  }

  #pushPower(extra = {}) {
    this.#push('power', () => ({ ...this.#powerPayload(extra), subscribed: true }));
  }

  #turnOff() {
    if (this.state.power === 'off') return;
    if (this.options.quickStart) {
      this.#pushPower({ processing: 'Prepare Active Standby' });
      this.state.power = 'Active Standby';
      this.#event('power', { state: 'Active Standby' });
      this.#pushPower();
      return;
    }
    if (this.profile.turnOffProcessing) this.#pushPower({ processing: 'Request Power Off' });
    this.#event('power', { state: 'turning off' });
    this.#later(this.options.offDelayMs, () => this.powerOff());
  }

  #onWol(msg) {
    const mac = parseMagicPacket(msg);
    if (!mac) {
      this.#event('wol-invalid', { bytes: msg.length });
      return;
    }
    const info = this.data.networkInfo;
    const known = [info.wiredInfo?.macAddress, info.wifiInfo?.macAddress].filter(Boolean).map((m) => m.toUpperCase());
    if (!known.includes(mac)) {
      this.#event('wol-ignored', { mac });
      return;
    }
    this.#event('wol', { mac, power: this.state.power });
    if (this.state.power === 'off' || this.state.power === 'Active Standby') this.#later(this.options.wakeDelayMs, () => this.wake('wakeOnLan'));
  }

  // ------------------------------------------------------------------ pointer socket

  #onPointerConnection(ws, owner, transport) {
    if (!this.connections.has(owner)) {
      ws.close(CloseCode.GOING_AWAY, 'session ended');
      return;
    }
    const pointer = { ws, owner };
    owner.pointers.add(pointer);
    this.#event('pointer-connected', { conn: owner.id, transport });
    ws.on('message', (text) => {
      const parsed = parsePointerMessage(text);
      if (parsed.error) {
        this.#event('pointer-malformed', { conn: owner.id, error: parsed.error, text: text.slice(0, 80) });
        return;
      }
      this.#event('pointer', { conn: owner.id, message: parsed.message });
      if (parsed.message.type === 'button') this.#applyButton(parsed.message.name, REMOTE_CALLER);
    });
    ws.on('binary', () => this.#event('pointer-malformed', { conn: owner.id, error: 'binary frame' }));
    ws.on('protocol-error', (e) => this.#event('protocol-error', { conn: owner.id, socket: 'pointer', code: e.code, reason: e.reason }));
    ws.on('close', () => {
      owner.pointers.delete(pointer);
      this.#event('pointer-disconnected', { conn: owner.id });
    });
  }

  // ------------------------------------------------------------------ ssap://mock/* control URIs

  #onControl(conn, id, command, payload) {
    const ok = (extra = {}) => this.#reply(conn, id, { returnValue: true, ...extra });
    const bad = (text) => this.#error(conn, id, `400 ${text} (mock)`);
    switch (command) {
      case 'inject':
        this.#inject(conn, payload, ok, bad);
        return;
      case 'user':
        this.#userAction(payload, ok, bad);
        return;
      case 'events': {
        const since = Number.isInteger(payload.since) ? payload.since : 0;
        ok({ events: this.events.filter((e) => e.seq > since) });
        return;
      }
      case 'state':
        ok({ state: this.snapshot() });
        return;
      case 'configure':
        try {
          this.configure(payload);
        } catch (error) {
          bad(error.message);
          return;
        }
        ok();
        return;
      case 'reset':
        this.reset();
        ok();
        return;
      default:
        this.#error(conn, id, '404 no such service or method');
    }
  }

  #inject(conn, payload, ok, bad) {
    // "to":"registered" sends on every registered connection but this one, so that a test reaches
    // the client under test from a control connection of its own.
    if (payload.to !== undefined && payload.to !== 'registered') return bad('to must be "registered"');
    const targets = payload.to === 'registered' ? [...this.connections].filter((c) => c.registered && c !== conn) : [conn];
    const sent = { sentTo: targets.length };
    const to = targets.map((c) => c.id);
    if (typeof payload.case === 'string') {
      const fuzz = this.data.fuzzMessages.find((c) => c.name === payload.case);
      if (!fuzz) return bad('unknown fuzz-messages case');
      ok(sent);
      this.#event('inject', { conn: conn.id, case: fuzz.name, to });
      for (const target of targets) target.ws.send(fuzzMessageText(fuzz));
      return undefined;
    }
    if (typeof payload.frame === 'string') {
      const fuzz = this.data.fuzzFrames.find((c) => c.name === payload.frame && c.direction === 'tv-to-client');
      if (!fuzz) return bad('unknown tv-to-client fuzz-frames case');
      ok(sent);
      this.#event('inject', { conn: conn.id, frame: fuzz.name, to });
      const bytes = fuzzFrameBytes(fuzz);
      for (const target of targets) {
        target.ws.sendRaw(bytes);
        if (fuzz.then === 'tcp-close') target.ws.socket.end();
      }
      return undefined;
    }
    if (typeof payload.text === 'string') {
      ok(sent);
      for (const target of targets) target.ws.send(payload.text);
      return undefined;
    }
    if (typeof payload.hex === 'string' && /^(?:[0-9a-fA-F]{2})+$/.test(payload.hex)) {
      ok(sent);
      const bytes = Buffer.from(payload.hex, 'hex');
      for (const target of targets) target.ws.sendRaw(bytes);
      return undefined;
    }
    return bad('payload needs case, frame, text or hex');
  }

  #userAction(p, ok, bad) {
    switch (p.action) {
      case 'accept-prompt':
        return this.acceptPrompt() ? ok() : bad('no prompt pending');
      case 'decline-prompt':
        return this.declinePrompt() ? ok() : bad('no prompt pending');
      case 'read-pin': {
        const pin = this.currentPin();
        return pin ? ok({ pin }) : bad('no PIN shown');
      }
      case 'tv-remote':
        if (typeof p.button !== 'string') return bad('button required');
        this.pressRemote(p.button);
        return ok();
      case 'focus-text-field':
        this.focusTextField();
        return ok();
      case 'blur-text-field':
        this.blurTextField();
        return ok();
      case 'uninstall-app':
        return this.uninstallApp(p.appId) ? ok() : bad('unknown app');
      case 'power-off':
        ok();
        return this.powerOff();
      default:
        return bad('unknown user action');
    }
  }
}

// -------------------------------------------------------------------- helpers

function listen(server, port, host) {
  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, () => {
      server.off('error', reject);
      resolve();
    });
  });
}

function dropSocket(ws) {
  const { socket } = ws;
  socket.end();
  setTimeout(() => socket.destroy(), 200).unref();
}

function pathOf(url) {
  try {
    return new URL(url ?? '/', 'http://mock.invalid').pathname;
  } catch {
    return '';
  }
}

function isPlainObject(v) {
  return v !== null && typeof v === 'object' && !Array.isArray(v);
}

function isBoolean(v) {
  return typeof v === 'boolean';
}

function isNonNegativeInteger(v) {
  return Number.isInteger(v) && v >= 0 && v <= 3_600_000;
}

function idKey(id) {
  return JSON.stringify(id ?? null);
}

function clamp(n, lo, hi) {
  return Math.min(hi, Math.max(lo, n));
}

function sessionIdFor(appId) {
  return Buffer.from(`${appId}:undefined`, 'utf8').toString('base64');
}

function appIdFromSession(sessionId) {
  const decoded = Buffer.from(sessionId, 'base64').toString('utf8');
  const appId = decoded.split(':')[0];
  return appId || null;
}

function formatHost(address) {
  if (!address) return '127.0.0.1';
  const a = address.startsWith('::ffff:') ? address.slice(7) : address;
  return a.includes(':') ? `[${a}]` : a;
}

export function normalizePower(power) {
  const map = { active: 'Active', 'screen off': 'Screen Off', 'active standby': 'Active Standby', off: 'off', 'power off': 'off' };
  const value = map[String(power).toLowerCase()];
  if (!value) throw new Error(`unknown power state ${power}`);
  return value;
}

export function parseMagicPacket(buf) {
  if (buf.length !== 102 && buf.length !== 108) return null; // 108: with a SecureOn password
  for (let i = 0; i < 6; i++) if (buf[i] !== 0xff) return null;
  const mac = buf.subarray(6, 12);
  for (let r = 1; r < 16; r++) if (!buf.subarray(6 + r * 6, 12 + r * 6).equals(mac)) return null;
  return [...mac].map((b) => b.toString(16).padStart(2, '0')).join(':').toUpperCase();
}

function redact(text) {
  return text.replace(/("client-key"\s*:\s*")[^"]*"/g, '$1<redacted>"');
}

function truncate(text, max = 300) {
  return text.length > max ? `${text.slice(0, max)}... (${text.length} chars)` : text;
}
