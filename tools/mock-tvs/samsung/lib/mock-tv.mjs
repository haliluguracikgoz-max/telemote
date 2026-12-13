// Mock Samsung Tizen TV for tests: device info and app REST endpoints on 8001 (HTTP) and 8002
// (HTTPS), the samsung.remote.control WebSocket channel on both, the Allow prompt, tokens, keys,
// text input, pointer, apps, power and Wake-on-LAN. Behaviour and evidence levels are documented
// in docs/protocols/samsung.md and tools/mock-tvs/samsung/README.md.
//
// TEST ONLY. It binds to 127.0.0.1 by default and uses a throw-away self-signed certificate.
// It never contacts other hosts. Logs never contain tokens or typed text.

import dgram from 'node:dgram';
import { randomInt, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import http from 'node:http';
import https from 'node:https';
import { fileURLToPath } from 'node:url';

import {
  buildFrameBytes, buildPayload, decodeBase64Utf8, encodeBase64Utf8, hexToBuffer,
  isMagicPacketFor, isPlainObject, parseMac, sortKeys,
} from './generate.mjs';
import { CHANNEL_PATH, ICON_PNG_BASE64, NOT_FOUND_BODY, PROFILES, buildDeviceInfo } from './profiles.mjs';
import { OP, acceptUpgrade, encodeFrame, rejectUpgrade } from './ws.mjs';

export const CERT_FILE = fileURLToPath(new URL('../certs/mock-tv.cert.pem', import.meta.url));
export const KEY_FILE = fileURLToPath(new URL('../certs/mock-tv.TEST-ONLY.key.pem', import.meta.url));
export const FIXTURE_DIR = fileURLToPath(new URL('../../../../shared/protocol-fixtures/samsung/', import.meta.url));

export const PROMPT_MODES = Object.freeze(['accept', 'deny', 'timeout', 'silent', 'close', 'manual']);
export const POWER_STATES = Object.freeze(['on', 'standby', 'off']);

export const DEFAULT_OPTIONS = Object.freeze({
  host: '127.0.0.1',
  httpPort: 8001, // 0 = any free port
  httpsPort: 8002,
  wolPort: 40009, // UDP; null disables the Wake-on-LAN listener
  profile: '2020',
  prompt: 'accept',
  promptDelayMs: 1500,
  promptTimeoutMs: 30000,
  connectDelayMs: 0, // a client the TV already allowed gets ms.channel.connect after this long [M]
  appList: null, // null = profile default
  launchAck: null,
  preEvents: null,
  power: 'on',
  standbyWindowMs: 20000, // after power-off the TV keeps answering for this long, then goes dark
  bootDelayMs: 3000, // Wake-on-LAN to "on"
  powerOffDelayMs: 200, // KEY_POWER to dropped sockets
  frameHoldMs: 3000, // The Frame: a KEY_POWER hold at least this long switches off
  pingIntervalMs: 0, // TV-initiated WebSocket pings; 0 = off
  answerClientPings: false, // real TVs do not answer client pings (docs §4.3)
  requirePong: false, // drop clients that miss two pings in a row [M]
  maxMessageBytes: 1048576,
  mac: '02:00:00:12:34:56',
  tvName: null,
  advertise: null, // { host, httpPort, httpsPort } used in the info body; defaults to the real ones
  clockMs: null, // fixed connectTime for deterministic fixtures; null = wall clock
  clientIds: [], // handed out in order, then random
  tokens: [], // handed out in order, then random 8 digits
  tokenType: 'string', // 'number' sends data.token as a JSON number
  paired: [], // [{ name, token }]: clients the TV already allowed
  denied: [], // client names the TV already denied
  rotateToken: false, // a connect with a valid token gets a new token in data.token
  maxTokenIssues: Infinity, // after this many issues per name the TV stops sending tokens
  certFile: null,
  keyFile: null,
  log: null, // function(line) or null
});

const CONFIG_KEYS = new Set([
  'prompt', 'promptDelayMs', 'promptTimeoutMs', 'connectDelayMs', 'appList', 'launchAck', 'preEvents', 'rotateToken',
  'maxTokenIssues', 'pingIntervalMs', 'answerClientPings', 'requirePong', 'frameHoldMs',
  'standbyWindowMs', 'bootDelayMs', 'powerOffDelayMs', 'tokenType',
]);

function validateOptions(o) {
  if (!PROFILES[o.profile]) throw new Error(`unknown profile "${o.profile}" (use ${Object.keys(PROFILES).join(', ')})`);
  if (!PROMPT_MODES.includes(o.prompt)) throw new Error(`unknown prompt mode "${o.prompt}" (use ${PROMPT_MODES.join(', ')})`);
  if (!POWER_STATES.includes(o.power)) throw new Error(`unknown power state "${o.power}" (use ${POWER_STATES.join(', ')})`);
  if (!parseMac(o.mac)) throw new Error(`invalid MAC address "${o.mac}"`);
  if (o.tokenType !== 'string' && o.tokenType !== 'number') throw new Error('tokenType must be "string" or "number"');
}

function decodeClientName(param) {
  if (param === null) return null;
  return decodeBase64Utf8(param) ?? param;
}

function short(value) {
  return String(value).slice(0, 64);
}

function sendJson(res, status, value) {
  const body = Buffer.from(JSON.stringify(sortKeys(value)), 'utf8');
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': body.length });
  res.end(body);
}

function readBody(req, limit = 65536) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on('data', (chunk) => {
      size += chunk.length;
      if (size > limit) {
        reject(new Error('request body too large'));
        req.destroy();
      } else {
        chunks.push(chunk);
      }
    });
    req.on('end', () => resolve(Buffer.concat(chunks)));
    req.on('error', reject);
  });
}

function appStatus(app) {
  return { id: app.appId, name: app.name, running: app.running, version: app.version, visible: app.visible };
}

export class MockSamsungTV {
  #clientIds;
  #tokens;
  #timers = new Set();
  #fuzzCache = new Map();

  constructor(options = {}) {
    this.opts = { ...DEFAULT_OPTIONS, ...options };
    validateOptions(this.opts);
    this.profile = PROFILES[this.opts.profile];
    this.#clientIds = [...this.opts.clientIds];
    this.#tokens = [...this.opts.tokens];
    this.ports = { http: null, https: null, wol: null };
    this.clients = new Set();
    this.pendingPrompts = [];
    this.startedAt = Date.now();
    this.standbyTimer = null;
    this.booting = false;
    this.httpServer = null;
    this.httpsServer = null;
    this.udp = null;
    this.state = null;
    this.reset({ pairing: true });
  }

  // ----- lifecycle -------------------------------------------------------------------------

  async start() {
    const cert = readFileSync(this.opts.certFile ?? CERT_FILE);
    const key = readFileSync(this.opts.keyFile ?? KEY_FILE);
    this.httpServer = http.createServer((req, res) => this.#onRequest(req, res, 'http'));
    this.httpsServer = https.createServer({ cert, key }, (req, res) => this.#onRequest(req, res, 'https'));
    for (const [server, scheme] of [[this.httpServer, 'http'], [this.httpsServer, 'https']]) {
      server.keepAliveTimeout = 1000;
      server.on('connection', (socket) => this.#onTcpConnection(socket, scheme));
      server.on('upgrade', (req, socket, head) => this.#onUpgrade(req, socket, head, scheme));
      server.on('clientError', (_err, socket) => socket.destroy());
      server.on('tlsClientError', () => {});
    }
    await listen(this.httpServer, this.opts.httpPort, this.opts.host);
    await listen(this.httpsServer, this.opts.httpsPort, this.opts.host);
    this.ports.http = this.httpServer.address().port;
    this.ports.https = this.httpsServer.address().port;
    if (this.opts.wolPort !== null && this.opts.wolPort !== false) {
      this.udp = dgram.createSocket('udp4');
      this.udp.on('message', (msg) => this.#onWol(msg));
      await new Promise((resolve, reject) => {
        this.udp.once('error', reject);
        this.udp.bind(this.opts.wolPort, this.opts.host, () => {
          this.udp.off('error', reject);
          this.udp.on('error', (err) => this.#log(`wol socket error: ${err.message}`));
          resolve();
        });
      });
      this.ports.wol = this.udp.address().port;
    }
    this.#log(`profile ${this.opts.profile}: http://${this.opts.host}:${this.ports.http} https://${this.opts.host}:${this.ports.https}`
      + (this.ports.wol ? ` wol udp/${this.ports.wol}` : '') + ` power=${this.state.power} prompt=${this.opts.prompt}`);
    return this;
  }

  async stop() {
    for (const t of this.#timers) clearTimeout(t);
    this.#timers.clear();
    for (const client of this.clients) client.conn.terminate();
    this.clients.clear();
    await Promise.all([closeServer(this.httpServer), closeServer(this.httpsServer)]);
    if (this.udp) await new Promise((resolve) => this.udp.close(resolve));
    this.udp = null;
  }

  reset({ pairing = false } = {}) {
    const prev = this.state;
    this.state = {
      power: prev?.power ?? this.opts.power,
      artMode: prev?.artMode ?? false,
      promptsShown: 0,
      upgrades: 0,
      keys: [],
      texts: [],
      textReceived: 0,
      mouse: [],
      launches: [],
      emits: [],
      icons: [],
      errorsSent: [],
      ignored: [],
      pongs: [],
      clientPings: 0,
      protocolErrors: [],
      clientCloses: [],
      wol: [],
      rest: [],
      installRequests: [],
      ime: prev?.ime ?? { active: false, text: '', ended: false },
      touchEnabled: prev?.touchEnabled ?? false,
    };
    if (pairing || !this.allowed) {
      this.allowed = new Map(this.opts.paired.map((p) => [p.name, { token: p.token ?? null }]));
      this.denied = new Set(this.opts.denied);
      this.tokenIssues = new Map();
      this.apps = new Map(this.profile.apps.map((a) => [a.appId, { ...a, running: false, visible: false }]));
    }
  }

  get appListEnabled() {
    return this.opts.appList ?? this.profile.appList;
  }

  get launchAckEnabled() {
    return this.opts.launchAck ?? this.profile.launchAck;
  }

  get preEvents() {
    return this.opts.preEvents ?? this.profile.preEvents;
  }

  deviceInfo(scheme = 'http') {
    const adv = this.opts.advertise ?? {};
    return buildDeviceInfo(this.profile, {
      host: adv.host ?? this.opts.host,
      httpPort: adv.httpPort ?? this.ports.http,
      httpsPort: adv.httpsPort ?? this.ports.https,
      scheme,
      power: this.state.power === 'on' ? 'on' : 'standby',
      mac: this.opts.mac,
      tvName: this.opts.tvName,
    });
  }

  snapshot() {
    return {
      profile: this.opts.profile,
      power: this.state.power,
      artMode: this.state.artMode,
      ports: this.ports,
      promptsShown: this.state.promptsShown,
      pendingPrompts: this.pendingPrompts.length,
      upgrades: this.state.upgrades,
      paired: [...this.allowed].map(([name, v]) => ({ name, token: v.token })),
      denied: [...this.denied],
      clients: [...this.clients].map((c) => ({ id: c.id, name: c.name, scheme: c.scheme, authorized: c.authorized })),
      keys: this.state.keys,
      texts: this.state.texts,
      textReceived: this.state.textReceived,
      ime: this.state.ime,
      touchEnabled: this.state.touchEnabled,
      mouse: this.state.mouse,
      launches: this.state.launches,
      emits: this.state.emits,
      icons: this.state.icons,
      errorsSent: this.state.errorsSent,
      ignored: this.state.ignored,
      pongs: this.state.pongs,
      clientPings: this.state.clientPings,
      protocolErrors: this.state.protocolErrors,
      clientCloses: this.state.clientCloses,
      wol: this.state.wol,
      rest: this.state.rest,
      installRequests: this.state.installRequests,
      apps: [...this.apps.values()].map(appStatus),
    };
  }

  // ----- control API (also reachable over HTTP under /__mock/) -----------------------------

  configure(changes = {}) {
    for (const [key, value] of Object.entries(changes)) {
      if (!CONFIG_KEYS.has(key)) throw new Error(`"${key}" cannot be changed at runtime`);
      if (key === 'prompt' && !PROMPT_MODES.includes(value)) throw new Error(`unknown prompt mode "${value}"`);
      this.opts[key] = value;
    }
  }

  resolvePrompt(decision) {
    if (!['accept', 'deny', 'timeout'].includes(decision)) throw new Error('decision must be accept, deny or timeout');
    const client = this.pendingPrompts[0];
    if (!client) return false;
    this.#decide(client, decision);
    return true;
  }

  ime({ action, text } = {}) {
    const ime = this.state.ime;
    if (action === 'start') {
      ime.active = true;
      ime.ended = false;
      ime.text = typeof text === 'string' ? text : '';
      this.#broadcast({ event: 'ms.remote.imeStart', from: 'host' });
      if (ime.text) this.#broadcast({ data: encodeBase64Utf8(ime.text), event: 'ms.remote.imeUpdate', from: 'host' });
    } else if (action === 'update') {
      if (!ime.active) throw new Error('no text field is focused (send action "start" first)');
      ime.text = typeof text === 'string' ? text : '';
      this.#broadcast({ data: encodeBase64Utf8(ime.text), event: 'ms.remote.imeUpdate', from: 'host' });
    } else if (action === 'end') {
      ime.active = false;
      this.#broadcast({ event: 'ms.remote.imeEnd', from: 'host' });
    } else {
      throw new Error('action must be start, update or end');
    }
  }

  setTouch(enabled) {
    this.state.touchEnabled = Boolean(enabled);
    this.#broadcast({ event: enabled ? 'ms.remote.touchEnable' : 'ms.remote.touchDisable' });
  }

  setPower(target) {
    if (!POWER_STATES.includes(target)) throw new Error(`power state must be one of ${POWER_STATES.join(', ')}`);
    if (target === 'on') this.#powerOn('control');
    else if (target === 'standby') this.#powerOff();
    else this.#goDark();
  }

  /** Sends raw or generated bytes to the remote-channel clients. Returns the number of clients. */
  inject(body = {}) {
    let frame;
    if (body.json !== undefined) frame = encodeFrame({ opcode: OP.TEXT, payload: Buffer.from(JSON.stringify(body.json), 'utf8') });
    else if (typeof body.text === 'string') frame = encodeFrame({ opcode: OP.TEXT, payload: Buffer.from(body.text, 'utf8') });
    else if (typeof body.hex === 'string') frame = hexToBuffer(body.hex);
    else if (isPlainObject(body.frameGenerate)) frame = buildFrameBytes(body.frameGenerate);
    else if (isPlainObject(body.payloadGenerate)) frame = encodeFrame({ opcode: OP.TEXT, payload: Buffer.from(buildPayload(body.payloadGenerate), 'utf8') });
    else if (typeof body.fuzzFrame === 'string') frame = this.#fuzzFrame(body.fuzzFrame);
    else if (typeof body.fuzzPayload === 'string') frame = this.#fuzzPayload(body.fuzzPayload);
    else throw new Error('inject needs one of: json, text, hex, frameGenerate, payloadGenerate, fuzzFrame, fuzzPayload');
    const targets = [...this.clients].filter((c) => (body.target === 'authorized' ? c.authorized : true))
      .filter((c) => !body.clientId || c.id === body.clientId);
    for (const client of targets) client.conn.sendRaw(frame);
    return targets.length;
  }

  /** Ends every remote-channel connection: mode "close" (close frame), "eof" (TCP FIN) or "reset". */
  disconnect({ mode = 'eof', code = 1000, reason = '' } = {}) {
    for (const client of this.clients) {
      if (mode === 'close') client.conn.close(code, reason);
      else if (mode === 'reset') client.conn.terminate();
      else client.conn.socket.end();
    }
  }

  // ----- HTTP ------------------------------------------------------------------------------

  #onTcpConnection(socket, scheme) {
    socket.on('error', () => {});
    if (this.state.power === 'off' || (scheme === 'https' && !this.profile.https)) socket.destroy();
  }

  async #onRequest(req, res, scheme) {
    try {
      if (this.state.power === 'off') {
        req.socket.destroy();
        return;
      }
      const url = new URL(req.url, 'http://mock.invalid');
      if (url.pathname.startsWith('/__mock/')) {
        await this.#onControl(req, res, url);
        return;
      }
      this.state.rest.push({ method: req.method, path: url.pathname, scheme });
      const body = await readBody(req);
      if (req.method === 'GET' && (url.pathname === '/api/v2/' || url.pathname === '/api/v2')) {
        sendJson(res, 200, this.deviceInfo(scheme));
        return;
      }
      const match = /^\/api\/v2\/applications\/([^/]+)$/.exec(url.pathname);
      if (match) {
        this.#onAppRest(req, res, decodeURIComponent(match[1]), body);
        return;
      }
      sendJson(res, 404, NOT_FOUND_BODY);
    } catch (err) {
      if (!res.headersSent) sendJson(res, 400, { error: err.message });
    }
  }

  #onAppRest(req, res, appId, _body) {
    const app = this.apps.get(appId);
    switch (req.method) {
      case 'GET':
        sendJson(res, app ? 200 : 404, app ? appStatus(app) : NOT_FOUND_BODY);
        return;
      case 'POST':
        if (!app) {
          sendJson(res, 404, NOT_FOUND_BODY);
          return;
        }
        app.running = true;
        app.visible = true;
        this.state.launches.push({ appId, via: 'rest', ok: true });
        sendJson(res, 200, true);
        return;
      case 'DELETE':
        if (!app) {
          sendJson(res, 404, NOT_FOUND_BODY);
          return;
        }
        app.running = false;
        app.visible = false;
        sendJson(res, 200, true);
        return;
      case 'PUT':
        this.state.installRequests.push(appId);
        sendJson(res, 200, true);
        return;
      default:
        sendJson(res, 404, NOT_FOUND_BODY);
    }
  }

  async #onControl(req, res, url) {
    let body = {};
    if (req.method === 'POST') {
      const raw = await readBody(req);
      body = raw.length ? JSON.parse(raw.toString('utf8')) : {};
      if (!isPlainObject(body)) throw new Error('control body must be a JSON object');
    }
    const route = `${req.method} ${url.pathname}`;
    switch (route) {
      case 'GET /__mock/state':
        sendJson(res, 200, this.snapshot());
        return;
      case 'POST /__mock/reset':
        this.reset({ pairing: Boolean(body.pairing) });
        sendJson(res, 200, { ok: true });
        return;
      case 'POST /__mock/config':
        this.configure(body);
        sendJson(res, 200, { ok: true });
        return;
      case 'POST /__mock/prompt':
        sendJson(res, 200, { resolved: this.resolvePrompt(body.decision) });
        return;
      case 'POST /__mock/ime':
        this.ime(body);
        sendJson(res, 200, { ok: true });
        return;
      case 'POST /__mock/touch':
        this.setTouch(body.enabled);
        sendJson(res, 200, { ok: true });
        return;
      case 'POST /__mock/inject':
        sendJson(res, 200, { sentTo: this.inject(body) });
        return;
      case 'POST /__mock/power':
        this.setPower(body.state);
        sendJson(res, 200, { ok: true });
        return;
      case 'POST /__mock/disconnect':
        this.disconnect(body);
        sendJson(res, 200, { ok: true });
        return;
      default:
        sendJson(res, 404, { error: `unknown control route ${route}` });
    }
  }

  // ----- remote channel --------------------------------------------------------------------

  #onUpgrade(req, socket, head, serverScheme) {
    socket.on('error', () => {});
    if (this.state.power === 'off' || (serverScheme === 'https' && !this.profile.https)) {
      socket.destroy();
      return;
    }
    let url;
    try {
      url = new URL(req.url, 'http://mock.invalid');
    } catch {
      rejectUpgrade(socket, 400, 'Bad Request');
      return;
    }
    if (url.pathname !== CHANNEL_PATH) {
      rejectUpgrade(socket, 404, 'Not Found');
      return;
    }
    const conn = acceptUpgrade(req, socket, head, { maxMessageBytes: this.opts.maxMessageBytes, autoPong: false });
    if (!conn) return;
    this.state.upgrades += 1;
    const nameParam = url.searchParams.get('name');
    const tokenParam = url.searchParams.get('token');
    const client = {
      conn,
      scheme: serverScheme === 'https' ? 'wss' : 'ws',
      nameParam,
      tokenParam,
      name: decodeClientName(nameParam),
      id: null,
      authorized: false,
      decided: false,
      useTokens: false,
      connectTime: null,
      promptTimer: null,
      connectTimer: null,
      pingTimer: null,
      pingSeq: 0,
      lastPongAt: Date.now(),
      powerPressAt: null,
    };
    this.clients.add(client);
    this.#log(`${client.scheme} upgrade, name=${client.name ?? '(none)'}${tokenParam !== null ? ', token=<redacted>' : ''}`);
    conn.on('message', (text) => this.#onClientMessage(client, text));
    conn.on('binary', () => this.state.ignored.push({ reason: 'binary-frame' }));
    conn.on('ping', (payload) => {
      this.state.clientPings += 1;
      if (this.opts.answerClientPings) conn.pong(payload);
    });
    conn.on('pong', (payload) => {
      client.lastPongAt = Date.now();
      this.state.pongs.push(payload.toString('hex'));
    });
    conn.on('closeFrame', (code) => this.state.clientCloses.push(code));
    conn.on('protocolError', (e) => this.state.protocolErrors.push(e));
    conn.on('handlerError', (err) => this.#log(`handler error: ${err.message}`));
    conn.on('close', () => this.#onClientClose(client));
    this.#authorize(client);
  }

  #authorize(client) {
    const p = this.profile;
    const viaTls = client.scheme === 'wss';
    if (!viaTls && p.port8001 === 'unauthorized') {
      this.#send(client, { event: 'ms.channel.unauthorized' });
      return;
    }
    for (const event of this.preEvents) this.#send(client, { event });
    if (!viaTls && p.port8001 === 'open') {
      this.#connect(client, null);
      return;
    }
    client.useTokens = p.tokenAuth && viaTls;
    const name = client.name ?? '';
    const entry = this.allowed.get(name);
    if (client.useTokens && client.tokenParam !== null && entry && entry.token !== null && entry.token === client.tokenParam) {
      this.#connectKnown(client, () => (this.opts.rotateToken ? this.#issueToken(name) : null));
      return;
    }
    if (this.denied.has(name)) {
      this.#send(client, { event: 'ms.channel.unauthorized' });
      return;
    }
    if (entry) {
      this.#connectKnown(client, () => (client.useTokens ? this.#tokenFor(name) : null));
      return;
    }
    this.#prompt(client);
  }

  // A client the TV already allowed: ms.channel.connect at once, or after connectDelayMs (a set
  // that is slow to check a token; issue #21).
  #connectKnown(client, token) {
    if (!(this.opts.connectDelayMs > 0)) {
      this.#connect(client, token());
      return;
    }
    client.connectTimer = this.#later(this.opts.connectDelayMs, () => {
      if (this.clients.has(client) && client.conn.isOpen) this.#connect(client, token());
    });
  }

  #prompt(client) {
    const mode = this.opts.prompt;
    if (mode === 'close') {
      client.conn.socket.end();
      return;
    }
    if (mode === 'silent') {
      this.state.promptsShown += 1;
      return;
    }
    if (mode === 'timeout') {
      if (this.opts.promptTimeoutMs > 0) this.state.promptsShown += 1;
      client.promptTimer = this.#later(this.opts.promptTimeoutMs, () => this.#decide(client, 'timeout'));
      return;
    }
    this.state.promptsShown += 1;
    if (mode === 'manual') {
      this.pendingPrompts.push(client);
      client.promptTimer = this.#later(this.opts.promptTimeoutMs, () => this.#decide(client, 'timeout'));
      return;
    }
    client.promptTimer = this.#later(this.opts.promptDelayMs, () => this.#decide(client, mode));
  }

  #decide(client, decision) {
    if (client.decided || !this.clients.has(client)) return;
    client.decided = true;
    this.#cancel(client.promptTimer);
    this.pendingPrompts = this.pendingPrompts.filter((c) => c !== client);
    const name = client.name ?? '';
    if (decision === 'accept') {
      this.allowed.set(name, { token: null });
      this.#connect(client, client.useTokens ? this.#issueToken(name) : null);
    } else if (decision === 'deny') {
      this.denied.add(name);
      this.#send(client, { event: 'ms.channel.unauthorized' });
    } else {
      this.#send(client, { event: 'ms.channel.timeOut' });
    }
  }

  #countTokenIssue(name) {
    const n = (this.tokenIssues.get(name) ?? 0) + 1;
    this.tokenIssues.set(name, n);
    return n <= this.opts.maxTokenIssues;
  }

  #issueToken(name) {
    if (!this.#countTokenIssue(name)) return null;
    const token = this.#tokens.length > 0 ? String(this.#tokens.shift()) : String(randomInt(10000000, 100000000));
    this.allowed.get(name).token = token;
    return token;
  }

  // A client the TV already knows, connecting without a valid token: the same token again.
  #tokenFor(name) {
    const entry = this.allowed.get(name);
    if (entry.token === null) return this.#issueToken(name);
    return this.#countTokenIssue(name) ? entry.token : null;
  }

  #clientInfo(c) {
    const attributes = { name: c.nameParam };
    if (c.tokenParam !== null) attributes.token = c.tokenParam;
    return { attributes, connectTime: c.connectTime, deviceName: c.nameParam ?? 'Smart Device', id: c.id, isHost: false };
  }

  #connect(client, token) {
    client.id = this.#clientIds.length > 0 ? this.#clientIds.shift() : randomUUID().slice(0, 35);
    client.connectTime = this.opts.clockMs ?? Date.now();
    client.authorized = true;
    client.decided = true;
    const authorized = [...this.clients].filter((c) => c.authorized);
    const data = { clients: authorized.map((c) => this.#clientInfo(c)), id: client.id };
    if (token !== null && token !== undefined) {
      data.token = this.opts.tokenType === 'number' && /^\d{1,15}$/.test(token) ? Number(token) : token;
    }
    this.#send(client, { data, event: 'ms.channel.connect' });
    for (const other of authorized) {
      if (other !== client) this.#send(other, { data: this.#clientInfo(client), event: 'ms.channel.clientConnect' });
    }
    if (this.opts.pingIntervalMs > 0) this.#startPing(client);
    this.#log(`client connected over ${client.scheme}${token ? ' (token issued)' : ''}`);
  }

  #startPing(client) {
    const interval = this.opts.pingIntervalMs;
    client.lastPongAt = Date.now();
    const tick = () => {
      if (!this.clients.has(client) || !client.conn.isOpen) return;
      if (this.opts.requirePong && client.pingSeq > 0 && Date.now() - client.lastPongAt > 2 * interval + 50) {
        this.#log('client missed two pings, dropping it');
        client.conn.terminate();
        return;
      }
      client.pingSeq += 1;
      const payload = Buffer.alloc(4);
      payload.writeUInt32BE(client.pingSeq >>> 0);
      client.conn.ping(payload);
      client.pingTimer = this.#later(interval, tick);
    };
    client.pingTimer = this.#later(interval, tick);
  }

  #onClientClose(client) {
    this.clients.delete(client);
    this.#cancel(client.promptTimer);
    this.#cancel(client.connectTimer);
    this.#cancel(client.pingTimer);
    this.pendingPrompts = this.pendingPrompts.filter((c) => c !== client);
    if (client.authorized) {
      for (const other of this.clients) {
        if (other.authorized) this.#send(other, { data: this.#clientInfo(client), event: 'ms.channel.clientDisconnect' });
      }
    }
  }

  #send(client, message) {
    client.conn.send(JSON.stringify(sortKeys(message)));
  }

  #broadcast(message) {
    for (const client of this.clients) if (client.authorized) this.#send(client, message);
  }

  #sendError(client, message) {
    this.state.errorsSent.push(message);
    this.#send(client, { data: { message }, event: 'ms.error' });
  }

  #onClientMessage(client, text) {
    if (!client.authorized) {
      this.state.ignored.push({ reason: 'before-connect' });
      return;
    }
    let msg;
    try {
      msg = JSON.parse(text);
    } catch {
      this.state.ignored.push({ reason: 'invalid-json', bytes: Buffer.byteLength(text, 'utf8') });
      return;
    }
    if (!isPlainObject(msg)) {
      this.state.ignored.push({ reason: 'not-an-object' });
      return;
    }
    const params = isPlainObject(msg.params) ? msg.params : {};
    if (msg.method === 'ms.remote.control') this.#onRemoteControl(client, params);
    else if (msg.method === 'ms.channel.emit') this.#onEmit(client, params);
    else this.#sendError(client, `unrecognized method value : ${msg.method ?? ''}`);
  }

  #onRemoteControl(client, p) {
    if (this.profile.encryptedOnly) {
      this.#sendError(client, 'unrecognized method value : ms.remote.control');
      return;
    }
    switch (p.TypeOfRemote) {
      case 'SendRemoteKey':
        this.#onKey(client, p);
        return;
      case 'SendInputString':
        this.#onInputString(p);
        return;
      case 'SendInputEnd':
        this.#onInputEnd();
        return;
      case 'ProcessMouseDevice':
        this.#onMouse(p);
        return;
      default:
        this.state.ignored.push({ reason: 'unknown-TypeOfRemote', value: short(p.TypeOfRemote) });
    }
  }

  #onKey(client, p) {
    const cmd = p.Cmd;
    const key = p.DataOfCmd;
    if (!['Click', 'Press', 'Release'].includes(cmd) || typeof key !== 'string' || !/^KEY_[A-Za-z0-9_]{1,40}$/.test(key)) {
      this.state.ignored.push({ reason: 'invalid-key', value: short(key) });
      return;
    }
    this.state.keys.push({ cmd, key, scheme: client.scheme, atMs: Date.now() - this.startedAt });
    this.#log(`key ${cmd} ${key}`);
    if (key === 'KEY_POWER') this.#onPowerKey(client, cmd);
  }

  #onPowerKey(client, cmd) {
    if (this.profile.frame && this.state.power === 'on') {
      if (cmd === 'Press') {
        if (client.powerPressAt === null) client.powerPressAt = Date.now();
        return;
      }
      if (cmd === 'Release') {
        const held = client.powerPressAt === null ? 0 : Date.now() - client.powerPressAt;
        client.powerPressAt = null;
        if (held >= this.opts.frameHoldMs) this.#powerOff();
        else this.state.artMode = !this.state.artMode;
        return;
      }
      this.state.artMode = !this.state.artMode;
      return;
    }
    if (cmd === 'Press') return; // a hold acts on Release
    if (this.state.power === 'on') this.#powerOff();
    else if (this.state.power === 'standby') this.#powerOn('KEY_POWER');
  }

  #onInputString(p) {
    if (p.DataOfCmd !== 'base64' || typeof p.Cmd !== 'string') {
      this.state.ignored.push({ reason: 'invalid-input-string' });
      return;
    }
    const text = decodeBase64Utf8(p.Cmd);
    if (text === null) {
      this.state.ignored.push({ reason: 'invalid-base64' });
      return;
    }
    const active = this.state.ime.active;
    if (active) this.state.ime.text = text;
    this.state.texts.push({ text, ignored: !active });
    this.#log(`text input, ${Buffer.byteLength(text, 'utf8')} bytes${active ? '' : ' (no focused field, ignored)'}`);
  }

  #onInputEnd() {
    const active = this.state.ime.active;
    this.state.texts.push({ end: true, ignored: !active });
    if (!active) return;
    this.state.ime.active = false;
    this.state.ime.ended = true;
    this.#broadcast({ event: 'ms.remote.imeEnd', from: 'host' });
  }

  #onMouse(p) {
    const cmd = p.Cmd;
    const ignored = !this.state.touchEnabled;
    if (cmd === 'Move') {
      const pos = isPlainObject(p.Position) ? p.Position : null;
      if (!pos || !Number.isFinite(pos.x) || !Number.isFinite(pos.y)) {
        this.state.ignored.push({ reason: 'invalid-move' });
        return;
      }
      this.state.mouse.push({ cmd, x: pos.x, y: pos.y, ignored });
    } else if (cmd === 'LeftClick' || cmd === 'RightClick') {
      this.state.mouse.push({ cmd, ignored });
    } else {
      this.state.ignored.push({ reason: 'invalid-mouse', value: short(cmd) });
    }
  }

  #onEmit(client, p) {
    const event = typeof p.event === 'string' ? p.event : null;
    const to = typeof p.to === 'string' ? p.to : null;
    this.state.emits.push({ event, to });
    if (event === null) {
      this.state.ignored.push({ reason: 'emit-without-event' });
      return;
    }
    if (to === 'host') {
      if (event === 'ed.installedApp.get') this.#sendAppList(client);
      else if (event === 'ed.apps.launch') this.#launchViaChannel(client, p.data);
      else if (event === 'ed.apps.icon') this.#sendIcon(client, p.data);
      else this.state.ignored.push({ reason: 'unknown-host-event', value: short(event) });
      return;
    }
    if (event === 'custom.remote.textReceived') this.state.textReceived += 1;
    // Forward to the other remotes on the channel [M].
    for (const other of this.clients) {
      if (other === client || !other.authorized) continue;
      if (to === 'broadcast' || to === 'all' || to === other.id) this.#send(other, { data: p.data, event, from: client.id });
    }
  }

  #sendAppList(client) {
    if (!this.appListEnabled) {
      this.state.ignored.push({ reason: 'app-list-not-answered' });
      return;
    }
    const data = [...this.apps.values()].map((a) => ({ appId: a.appId, app_type: a.appType, icon: a.iconPath, is_lock: 0, name: a.name }));
    this.#send(client, { data: { data }, event: 'ed.installedApp.get', from: 'host' });
  }

  #launchViaChannel(client, data) {
    const d = isPlainObject(data) ? data : {};
    const appId = typeof d.appId === 'string' ? d.appId : null;
    const app = appId === null ? undefined : this.apps.get(appId);
    this.state.launches.push({ appId, via: 'channel', actionType: d.action_type ?? null, metaTag: d.metaTag ?? null, ok: Boolean(app) });
    if (app) {
      app.running = true;
      app.visible = true;
    }
    if (this.launchAckEnabled) this.#send(client, { data: app ? 200 : 404, event: 'ed.apps.launch', from: 'host' });
  }

  #sendIcon(client, data) {
    const iconPath = isPlainObject(data) && typeof data.iconPath === 'string' ? data.iconPath : null;
    const app = [...this.apps.values()].find((a) => a.iconPath === iconPath);
    this.state.icons.push({ iconPath, found: Boolean(app) });
    if (!app) return; // no reply for unknown icons [M]
    this.#send(client, { data: { iconPath, imageBase64: ICON_PNG_BASE64 }, event: 'ed.apps.icon', from: 'host' });
  }

  // ----- power -----------------------------------------------------------------------------

  #powerOff() {
    this.state.power = 'standby';
    this.state.artMode = false;
    for (const app of this.apps.values()) {
      app.running = false;
      app.visible = false;
    }
    this.#log('power off: network standby');
    this.#later(this.opts.powerOffDelayMs, () => this.#dropRemoteClients());
    this.#cancel(this.standbyTimer);
    this.standbyTimer = this.#later(this.opts.standbyWindowMs, () => {
      if (this.state.power === 'standby') this.#goDark();
    });
  }

  #goDark() {
    this.#cancel(this.standbyTimer);
    this.state.power = 'off';
    this.state.artMode = false;
    this.#dropRemoteClients();
    this.#log('power off: unreachable until Wake-on-LAN');
  }

  #powerOn(source) {
    this.#cancel(this.standbyTimer);
    this.state.power = 'on';
    this.#log(`power on (${source})`);
  }

  #dropRemoteClients() {
    for (const client of this.clients) {
      client.conn.socket.end();
      this.#later(500, () => client.conn.socket.destroy());
    }
  }

  #onWol(packet) {
    const valid = isMagicPacketFor(packet, this.opts.mac);
    this.state.wol.push({ bytes: packet.length, valid });
    this.#log(`wake-on-lan packet, ${packet.length} bytes, ${valid ? 'matches' : 'does not match'} this TV`);
    if (!valid || this.state.power === 'on' || this.booting) return;
    this.booting = true;
    this.#later(this.opts.bootDelayMs, () => {
      this.booting = false;
      this.#powerOn('wake-on-lan');
    });
  }

  // ----- helpers ---------------------------------------------------------------------------

  #fuzzCase(file, id) {
    if (!this.#fuzzCache.has(file)) {
      this.#fuzzCache.set(file, JSON.parse(readFileSync(`${FIXTURE_DIR}${file}`, 'utf8')));
    }
    const found = this.#fuzzCache.get(file).cases.find((c) => c.id === id);
    if (!found) throw new Error(`no case "${id}" in ${file}`);
    return found;
  }

  #fuzzFrame(id) {
    const c = this.#fuzzCase('fuzz-frames.json', id);
    return c.hex !== undefined ? hexToBuffer(c.hex) : buildFrameBytes(c.generate);
  }

  #fuzzPayload(id) {
    const c = this.#fuzzCase('fuzz-payloads.json', id);
    const text = c.text !== undefined ? c.text : buildPayload(c.generate);
    return encodeFrame({ opcode: OP.TEXT, payload: Buffer.from(text, 'utf8') });
  }

  #later(ms, fn) {
    const timer = setTimeout(() => {
      this.#timers.delete(timer);
      fn();
    }, ms);
    this.#timers.add(timer);
    return timer;
  }

  #cancel(timer) {
    if (!timer) return;
    clearTimeout(timer);
    this.#timers.delete(timer);
  }

  #log(line) {
    if (typeof this.opts.log === 'function') this.opts.log(`[samsung-mock] ${line}`);
  }
}

function listen(server, port, host) {
  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, () => {
      server.off('error', reject);
      resolve();
    });
  });
}

function closeServer(server) {
  if (!server) return Promise.resolve();
  server.closeAllConnections?.();
  return new Promise((resolve) => server.close(() => resolve()));
}

export async function createMockSamsungTV(options = {}) {
  return new MockSamsungTV(options).start();
}
