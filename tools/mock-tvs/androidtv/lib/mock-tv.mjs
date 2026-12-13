// Mock Android TV for Telemote tests: the pairing service (TLS, port 6467) and the remote service
// (TLS, port 6466) of the Android TV Remote protocol v2, with a small simulated TV state.
//
// Behaviour follows the observations in docs/protocols/androidtv.md. Where a real TV's reaction is
// unknown (marked "mock choice" below), the mock picks the strictest plausible behaviour so client bugs
// surface in tests. It is TEST-ONLY: it uses the public test certificates in ../certs.
import tls from 'node:tls';
import crypto from 'node:crypto';
import { EventEmitter } from 'node:events';
import { readFileSync, writeFileSync, existsSync } from 'node:fs';
import { FrameDecoder, frame, DEFAULT_MAX_FRAME } from './framing.mjs';
import { toJsonView } from './protobuf.mjs';
import { computeAlpha } from './pairing-secret.mjs';
import { derToPem } from './x509.mjs';
import * as P from './protocol.mjs';

export const DEFAULT_FEATURES = P.Feature.PING | P.Feature.KEY | P.Feature.IME | P.Feature.VOICE |
  P.Feature.UNKNOWN_1 | P.Feature.POWER | P.Feature.VOLUME | P.Feature.APP_LINK; // 639, as in captures

export const LAUNCHER_PACKAGE = 'com.google.android.apps.tv.launcherx';
export const VOICE_PACKAGE = 'com.google.android.katniss';
/** Voice chunk size that worked on real TVs (androidtvremote2 #49, #51). */
export const RECOMMENDED_VOICE_CHUNK = 20480;

const KNOWN_LINKS = [
  [/^https?:\/\/(www\.)?youtube\.com\//i, 'com.google.android.youtube.tv'],
  [/^vnd\.youtube:/i, 'com.google.android.youtube.tv'],
  [/^https?:\/\/(www\.)?netflix\.com\//i, 'com.netflix.ninja'],
  [/^netflix:/i, 'com.netflix.ninja'],
  [/^https?:\/\/app\.primevideo\.com/i, 'com.amazon.amazonvideo.livingroom'],
  [/^plex:/i, 'com.plexapp.android'],
];

/** Package an app link would open on the mock (null: no app handles it). */
export function packageForAppLink(link) {
  const market = /^market:\/\/launch\?id=([A-Za-z0-9_.]+)$/.exec(link);
  if (market) return market[1];
  for (const [re, pkg] of KNOWN_LINKS) if (re.test(link)) return pkg;
  return null;
}

export function spkiFingerprint(certDer) {
  const cert = new crypto.X509Certificate(certDer);
  const spki = cert.publicKey.export({ type: 'spki', format: 'der' });
  return crypto.createHash('sha256').update(spki).digest('hex');
}

export class MockTv extends EventEmitter {
  /**
   * @param {object} o
   * @param {string} o.keyPem server private key (TEST-ONLY)
   * @param {string} o.certPem server certificate
   * @param {string} [o.host='127.0.0.1']
   * @param {number} [o.pairingPort=6467] 0 = ephemeral
   * @param {number} [o.remotePort=6466] 0 = ephemeral
   * @param {Buffer} [o.nonce] fixed 2-byte pairing nonce (reproducible codes); random by default
   * @param {number} [o.features=639] features the TV announces in remote_configure
   * @param {object} [o.deviceInfo] RemoteDeviceInfo the TV announces
   * @param {boolean} [o.echoConfigure=true] send remote_configure{code1} again before remote_set_active (Aymkdn wiki capture)
   * @param {number} [o.pingIntervalMs=5000]
   * @param {number} [o.maxMissedPings=3]
   * @param {boolean} [o.power=true]
   * @param {{level:number,max:number,muted:boolean,playerModel:string}} [o.volume]
   * @param {string} [o.currentApp]
   * @param {boolean} [o.strictKeyTable=true] drop key codes missing from AOSP TvKeys.h, like the TV
   * @param {boolean} [o.strictImeCounters=true] ignore IME edits with stale counters, like the TV
   * @param {boolean} [o.trustAnyClient=false] accept unpaired clients on the remote port
   * @param {string[]} [o.pairedCertsPem] client certificates paired beforehand
   * @param {string} [o.statePath] JSON file that keeps paired client certificates across restarts
   * @param {number} [o.pairingTimeoutMs=60000]
   * @param {number} [o.maxFrameSize=65536]
   * @param {number} [o.voiceEndOfSpeechBytes=48000] audio after which the mock reports end of speech (3 s at 8 kHz)
   * @param {(line: string) => void} [o.log]
   */
  constructor(o) {
    super();
    this.o = {
      host: '127.0.0.1', pairingPort: P.PAIRING_PORT, remotePort: P.REMOTE_PORT, nonce: null,
      features: DEFAULT_FEATURES, echoConfigure: true, pingIntervalMs: 5000, maxMissedPings: 3,
      strictKeyTable: true, strictImeCounters: true, trustAnyClient: false, pairingTimeoutMs: 60000,
      maxFrameSize: DEFAULT_MAX_FRAME, voiceEndOfSpeechBytes: 48000, log: () => {}, ...o,
    };
    this.deviceInfo = o.deviceInfo ?? {
      model: 'Telemote Mock TV', vendor: 'Telemote', unknown1: 1, unknown2: '1',
      package_name: 'com.google.android.tv.remote.service', app_version: '5.2.473254133',
    };
    this.serverCertDer = new crypto.X509Certificate(this.o.certPem).raw;
    this.paired = new Map(); // SPKI SHA-256 hex -> { certDer, clientName, pairedAt }
    for (const pem of o.pairedCertsPem ?? []) this.#addPaired(new crypto.X509Certificate(pem).raw, 'preloaded');
    if (this.o.statePath && existsSync(this.o.statePath)) {
      const state = JSON.parse(readFileSync(this.o.statePath, 'utf8'));
      for (const c of state.paired ?? []) this.#addPaired(Buffer.from(c.cert_der_base64, 'base64'), c.client_name);
    }
    this.tv = {
      power: o.power ?? true,
      volume: { level: 10, max: 100, muted: false, playerModel: 'Telemote Mock TV', ...(o.volume ?? {}) },
      currentApp: o.currentApp ?? LAUNCHER_PACKAGE,
      imeSession: 2, // app_info.counter, +1 each time a text field gains focus (androidtvremote2 #51)
      textField: null, // { counterField, value, cursor, label }
    };
    this.events = [];
    this.sessions = new Set();
    this.sockets = new Set();
    this.voiceSessionCounter = 0;
    this.pingCounter = 24;
  }

  // ------------------------------------------------------------ lifecycle

  async start() {
    const common = { key: this.o.keyPem, cert: this.o.certPem, minVersion: 'TLSv1.2' };
    this.pairingServer = tls.createServer({ ...common, requestCert: true, rejectUnauthorized: false },
      (socket) => this.#onPairingConnection(socket));
    this.remoteServer = tls.createServer({
      ...common, requestCert: true, rejectUnauthorized: !this.o.trustAnyClient, ca: this.#pairedPems(),
    }, (socket) => this.#onRemoteConnection(socket));
    for (const [server, name] of [[this.pairingServer, 'pairing'], [this.remoteServer, 'remote']]) {
      server.on('tlsClientError', (err) => {
        // On the remote port this is how an unpaired client ends: its certificate is not trusted.
        this.#event(name === 'remote' ? 'remote-client-rejected' : 'pairing-tls-error', { error: err.code ?? err.message });
      });
      server.on('connection', (raw) => { this.sockets.add(raw); raw.on('close', () => this.sockets.delete(raw)); });
    }
    await Promise.all([
      listen(this.pairingServer, this.o.pairingPort, this.o.host),
      listen(this.remoteServer, this.o.remotePort, this.o.host),
    ]);
    this.pairingPort = this.pairingServer.address().port;
    this.remotePort = this.remoteServer.address().port;
    this.o.log(`mock TV listening: pairing ${this.o.host}:${this.pairingPort}, remote ${this.o.host}:${this.remotePort}`);
    return { pairingPort: this.pairingPort, remotePort: this.remotePort };
  }

  async stop() {
    for (const s of this.sessions) s.close();
    for (const s of this.sockets) s.destroy();
    await Promise.all([this.pairingServer, this.remoteServer].filter(Boolean).map((srv) => new Promise((r) => srv.close(() => r()))));
  }

  // ------------------------------------------------------------ events and state

  #event(type, data = {}) {
    const e = { type, at: Date.now(), ...data };
    this.events.push(e);
    this.emit('event', e);
    this.emit(type, e);
    return e;
  }

  /** Waits for the next event of a type that matches an optional predicate. */
  waitFor(type, predicate = () => true, timeoutMs = 5000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => { this.off(type, on); reject(new Error(`timeout waiting for ${type}`)); }, timeoutMs);
      const on = (e) => { if (predicate(e)) { clearTimeout(timer); this.off(type, on); resolve(e); } };
      this.on(type, on);
    });
  }

  #pairedPems() {
    return [...this.paired.values()].map((p) => derToPem(p.certDer));
  }

  #addPaired(certDer, clientName) {
    this.paired.set(spkiFingerprint(certDer), { certDer: Buffer.from(certDer), clientName, pairedAt: new Date().toISOString() });
  }

  #savePaired() {
    if (this.remoteServer) {
      this.remoteServer.setSecureContext({ key: this.o.keyPem, cert: this.o.certPem, minVersion: 'TLSv1.2', ca: this.#pairedPems() });
    }
    if (this.o.statePath) {
      const paired = [...this.paired.values()].map((p) => ({ client_name: p.clientName, paired_at: p.pairedAt, cert_der_base64: p.certDer.toString('base64') }));
      writeFileSync(this.o.statePath, `${JSON.stringify({ paired }, null, 2)}\n`);
    }
  }

  /** Forgets every paired client (like clearing the storage of the Remote Service app). */
  unpairAll() {
    this.paired.clear();
    this.#savePaired();
    this.#event('unpaired-all');
  }

  // ------------------------------------------------------------ pairing port

  #onPairingConnection(socket) {
    const peer = socket.getPeerX509Certificate();
    if (!peer) {
      this.#event('pairing-no-client-cert');
      socket.destroy();
      return;
    }
    const clientCertDer = peer.raw;
    const st = { state: 'WAIT_PAIRING_REQUEST', clientName: '', alpha: null };
    const decoder = new FrameDecoder({ maxFrameSize: this.o.maxFrameSize });
    const timer = setTimeout(() => { this.#event('pairing-timeout'); socket.destroy(); }, this.o.pairingTimeoutMs);
    socket.on('close', () => clearTimeout(timer));
    socket.on('error', (err) => this.#event('pairing-socket-error', { error: err.code ?? err.message }));
    this.#event('pairing-connected', { clientFingerprint: spkiFingerprint(clientCertDer) });

    const send = (msg) => {
      if (!socket.destroyed) socket.write(frame(P.encodeOuter(msg)));
    };
    const fail = (status, reason) => {
      this.#event('pairing-failed', { status, reason });
      this.o.log(`pairing: ${reason} -> ${status}`);
      send(P.tvPairing.error(status));
      socket.end();
    };

    socket.on('data', (chunk) => {
      let payloads;
      try {
        payloads = decoder.push(chunk);
      } catch (err) {
        this.#event('pairing-frame-error', { error: err.code });
        socket.destroy();
        return;
      }
      for (const payload of payloads) {
        if (socket.destroyed || socket.writableEnded) return;
        let msg;
        try {
          msg = P.decodeOuter(payload);
        } catch (err) {
          fail('STATUS_ERROR', `undecodable message (${err.code ?? err.message})`);
          return;
        }
        this.#event('pairing-message', { message: toJsonView(msg) });
        if (msg.protocol_version !== P.PROTOCOL_VERSION) { fail('STATUS_ERROR', `protocol_version ${msg.protocol_version}`); return; } // mock choice
        if (msg.status !== 'STATUS_OK') { this.#event('pairing-client-status', { status: msg.status }); socket.end(); return; }
        const kind = P.outerKind(msg);
        switch (st.state) {
          case 'WAIT_PAIRING_REQUEST':
            if (kind !== 'pairing_request') { fail('STATUS_ERROR', `expected pairing_request, got ${kind}`); return; }
            st.clientName = msg.pairing_request.client_name ?? '';
            this.#event('pairing-request', { serviceName: msg.pairing_request.service_name, clientName: st.clientName });
            send(P.tvPairing.pairingRequestAck());
            st.state = 'WAIT_OPTIONS';
            break;
          case 'WAIT_OPTIONS': {
            if (kind !== 'options') { fail('STATUS_ERROR', `expected options, got ${kind}`); return; }
            const offered = msg.options.input_encodings ?? [];
            if (!offered.some((e) => e.type === 'ENCODING_TYPE_HEXADECIMAL' && e.symbol_length === 6)) {
              fail('STATUS_BAD_CONFIGURATION', 'client offers no 6-digit hexadecimal input encoding'); return; // mock choice
            }
            send(P.tvPairing.options());
            st.state = 'WAIT_CONFIGURATION';
            break;
          }
          case 'WAIT_CONFIGURATION': {
            if (kind !== 'configuration') { fail('STATUS_ERROR', `expected configuration, got ${kind}`); return; }
            const { encoding, client_role: role } = msg.configuration;
            if (encoding.type !== 'ENCODING_TYPE_HEXADECIMAL' || encoding.symbol_length !== 6 || role !== 'ROLE_TYPE_INPUT') {
              fail('STATUS_BAD_CONFIGURATION', 'unsupported configuration'); return;
            }
            const nonce = this.o.nonce ?? crypto.randomBytes(2);
            st.alpha = computeAlpha({ clientCertDer, serverCertDer: this.serverCertDer, nonce });
            const code = Buffer.concat([st.alpha.subarray(0, 1), nonce]).toString('hex').toUpperCase();
            this.o.log(`PAIRING CODE (test only): ${code}`);
            this.#event('pairing-code', { code });
            send(P.tvPairing.configurationAck());
            st.state = 'WAIT_SECRET';
            break;
          }
          case 'WAIT_SECRET': {
            if (kind !== 'secret') { fail('STATUS_ERROR', `expected secret, got ${kind}`); return; }
            const secret = msg.secret.secret;
            if (secret.length !== 32 || !crypto.timingSafeEqual(secret, st.alpha)) {
              fail('STATUS_BAD_SECRET', 'wrong secret'); return; // AOSP PairingSession behaviour
            }
            send(P.tvPairing.secretAck(st.alpha));
            this.#addPaired(clientCertDer, st.clientName);
            this.#savePaired();
            st.state = 'DONE';
            this.#event('paired', { clientName: st.clientName, clientFingerprint: spkiFingerprint(clientCertDer) });
            this.o.log(`paired: ${st.clientName}`);
            break;
          }
          default:
            fail('STATUS_ERROR', `unexpected ${kind} after pairing finished`);
        }
      }
    });
  }

  // ------------------------------------------------------------ remote port

  #onRemoteConnection(socket) {
    const peer = socket.getPeerX509Certificate();
    const fingerprint = peer ? spkiFingerprint(peer.raw) : null;
    if (!this.o.trustAnyClient && (!fingerprint || !this.paired.has(fingerprint))) {
      // Defence in depth: the TLS layer should already have refused this client.
      this.#event('remote-client-rejected', { error: 'not paired' });
      socket.destroy();
      return;
    }
    const session = new RemoteSession(this, socket, fingerprint);
    this.sessions.add(session);
    socket.on('close', () => this.sessions.delete(session));
    session.begin();
  }

  // ------------------------------------------------------------ simulated TV actions (tests, stdin)

  /** Focuses a text field in the current app (keyboard opens). */
  showTextField(label = 'Search', initialValue = '') {
    this.tv.imeSession += 1;
    this.tv.textField = { counterField: 68, value: initialValue, cursor: [...initialValue].length, label };
    for (const s of this.sessions) s.sendImeFocus();
    this.#event('text-field-shown', { label });
  }

  hideTextField() {
    this.tv.textField = null;
    this.#event('text-field-hidden');
  }

  setPower(on) {
    this.tv.power = on;
    for (const s of this.sessions) s.sendPower();
  }

  setVolume(level, muted = this.tv.volume.muted) {
    this.tv.volume.level = Math.max(0, Math.min(this.tv.volume.max, level));
    this.tv.volume.muted = muted;
    for (const s of this.sessions) s.sendVolume();
  }

  setCurrentApp(pkg) {
    this.tv.currentApp = pkg;
    this.tv.textField = null;
    for (const s of this.sessions) s.sendCurrentApp();
  }

  /** Sends a remote_error carrying the given RemoteMessage to every session. */
  sendRemoteError(message = P.tvRemote.start(this.tv.power)) {
    for (const s of this.sessions) s.send(P.tvRemote.error(message));
  }

  /** Closes every remote connection (TV restart, network loss). */
  dropRemoteConnections() {
    for (const s of this.sessions) s.close();
  }

  // internal hooks for RemoteSession
  _event(type, data) { return this.#event(type, data); }
}

class RemoteSession {
  constructor(tv, socket, fingerprint) {
    this.tv = tv;
    this.socket = socket;
    this.fingerprint = fingerprint;
    this.state = 'WAIT_CONFIGURE';
    this.active = 0;
    this.decoder = new FrameDecoder({ maxFrameSize: tv.o.maxFrameSize });
    this.outstandingPing = null;
    this.missedPings = 0;
    this.pingTimer = null;
    this.held = new Map();
    this.voice = null;
    this.warnedChunkSize = false;
  }

  get o() { return this.tv.o; }
  has(bit) { return (this.active & bit) !== 0; }

  send(msg) {
    if (!this.socket.destroyed && !this.socket.writableEnded) this.socket.write(frame(P.encodeRemote(msg)));
  }

  close() {
    clearInterval(this.pingTimer);
    this.socket.destroy();
  }

  begin() {
    this.tv._event('remote-connected', { clientFingerprint: this.fingerprint });
    this.socket.on('data', (chunk) => this.#onData(chunk));
    this.socket.on('close', () => {
      clearInterval(this.pingTimer);
      this.tv._event('remote-disconnected', { clientFingerprint: this.fingerprint });
    });
    this.socket.on('error', (err) => this.tv._event('remote-socket-error', { error: err.code ?? err.message }));
    this.send(P.tvRemote.configure(this.o.features, this.tv.deviceInfo));
  }

  #onData(chunk) {
    let payloads;
    try {
      payloads = this.decoder.push(chunk);
    } catch (err) {
      this.tv._event('remote-frame-error', { error: err.code });
      this.close();
      return;
    }
    for (const payload of payloads) {
      if (this.socket.destroyed) return;
      let msg;
      try {
        msg = P.decodeRemote(payload);
      } catch (err) {
        // mock choice: an undecodable message ends the connection (a real TV's reaction is unknown).
        this.tv._event('remote-decode-error', { error: err.code ?? err.message, payloadHex: payload.toString('hex').slice(0, 200) });
        this.close();
        return;
      }
      this.#onMessage(msg);
    }
  }

  #onMessage(msg) {
    const kind = P.remoteKind(msg);
    if (kind !== 'remote_ping_response' && kind !== 'remote_voice_payload') {
      this.tv._event('remote-message', { kind, message: toJsonView(msg) });
    }
    switch (kind) {
      case 'remote_configure':
        if (this.state !== 'WAIT_CONFIGURE') { this.tv._event('remote-extra-configure'); return; }
        this.clientFeatures = msg.remote_configure.code1 ?? 0;
        this.clientDeviceInfo = msg.remote_configure.device_info ?? {};
        this.state = 'WAIT_SET_ACTIVE';
        if (this.o.echoConfigure) this.send({ remote_configure: { code1: this.o.features } });
        this.send(P.tvRemote.setActive());
        return;
      case 'remote_set_active': {
        if (this.state === 'WAIT_CONFIGURE') { this.tv._event('remote-set-active-before-configure'); }
        const requested = msg.remote_set_active.active ?? 0;
        this.active = requested & this.o.features;
        const first = this.state !== 'ACTIVE';
        this.state = 'ACTIVE';
        this.tv._event('remote-active', { requested, active: this.active, features: P.featureNames(this.active) });
        if (first) {
          this.sendPower();
          this.sendVolume();
          this.sendCurrentApp();
          if (this.tv.tv.textField) this.sendImeFocus();
          this.pingTimer = setInterval(() => this.#ping(), this.o.pingIntervalMs);
        }
        return;
      }
      case 'remote_ping_response': {
        const val1 = msg.remote_ping_response.val1 ?? 0;
        if (this.outstandingPing !== null && val1 === this.outstandingPing) {
          this.outstandingPing = null;
          this.missedPings = 0;
          this.tv._event('pong', { val1 });
        } else {
          this.tv._event('pong-mismatch', { val1, expected: this.outstandingPing });
        }
        return;
      }
      default:
        break;
    }
    if (this.state !== 'ACTIVE') {
      this.tv._event('remote-message-before-active', { kind }); // mock choice: ignored
      return;
    }
    switch (kind) {
      case 'remote_key_inject': this.#onKey(msg.remote_key_inject); break;
      case 'remote_ime_batch_edit': this.#onImeEdit(msg.remote_ime_batch_edit); break;
      case 'remote_app_link_launch_request': this.#onAppLink(msg.remote_app_link_launch_request.app_link ?? ''); break;
      case 'remote_voice_begin': this.#onVoiceBegin(msg.remote_voice_begin); break;
      case 'remote_voice_payload': this.#onVoicePayload(msg.remote_voice_payload); break;
      case 'remote_voice_end': this.#onVoiceEnd(msg.remote_voice_end); break;
      case null: this.tv._event('remote-empty-message'); break;
      default: this.tv._event('remote-unsupported-message', { kind }); // mock choice: ignored
    }
  }

  #ping() {
    if (this.outstandingPing !== null) {
      this.missedPings += 1;
      if (this.missedPings >= this.o.maxMissedPings) {
        this.tv._event('ping-timeout', { missed: this.missedPings });
        this.close();
        return;
      }
    }
    this.tv.pingCounter += 1;
    this.outstandingPing = this.tv.pingCounter;
    this.send(P.tvRemote.pingRequest(this.tv.pingCounter, 1234567));
  }

  // ---------------------------------------------------------- state reports

  sendPower() {
    if (this.state === 'ACTIVE') this.send(P.tvRemote.start(this.tv.tv.power));
  }

  sendVolume() {
    if (this.state !== 'ACTIVE' || !this.has(P.Feature.VOLUME)) return;
    const v = this.tv.tv.volume;
    this.send(P.tvRemote.volume({ playerModel: v.playerModel, level: v.level, max: v.max, muted: v.muted, unknown1: 2, unknown2: 2, unknown4: 2 }));
  }

  sendCurrentApp() {
    if (this.state !== 'ACTIVE' || !this.has(P.Feature.IME)) return;
    this.send(P.tvRemote.imeKeyInject({ app_package: this.tv.tv.currentApp }));
  }

  sendImeFocus() {
    const tf = this.tv.tv.textField;
    if (this.state !== 'ACTIVE' || !this.has(P.Feature.IME) || !tf) return;
    this.send(P.tvRemote.imeKeyInject(
      { counter: this.tv.tv.imeSession, int2: 1, label: tf.label, app_package: this.tv.tv.currentApp },
      { counter_field: tf.counterField, value: tf.value, start: tf.cursor, end: tf.cursor, int5: 1, label: tf.label },
    ));
    // TVs also send batch-edit counters that are NOT the ones to use (androidtvremote2 #51).
    this.send(P.tvRemote.imeBatchEdit(1, 3));
  }

  // ---------------------------------------------------------- keys

  #onKey(k) {
    const name = P.keyCodeName(k.key_code ?? 0);
    const direction = k.direction ?? 'UNKNOWN_DIRECTION';
    if (this.o.strictKeyTable && !P.TV_KEYS.has(name)) {
      this.tv._event('key-dropped', { key: name, direction }); // "Received an unknown keycode"
      return;
    }
    if (direction === 'END_LONG') {
      const since = this.held.get(name);
      if (since === undefined) { this.tv._event('key-release-without-press', { key: name }); return; }
      this.held.delete(name);
      this.tv._event('key', { key: name, direction, heldMs: Date.now() - since });
      return;
    }
    if (direction === 'START_LONG') {
      if (this.held.has(name)) { this.tv._event('key-press-repeated', { key: name }); }
      this.held.set(name, Date.now());
    } else if (direction !== 'SHORT') {
      this.tv._event('key-unknown-direction', { key: name, direction }); // mock choice: ignored
      return;
    }
    this.tv._event('key', { key: name, direction });
    this.#keyEffect(name);
  }

  #keyEffect(name) {
    const t = this.tv.tv;
    switch (name) {
      case 'KEYCODE_POWER':
        t.power = !t.power;
        for (const s of this.tv.sessions) s.sendPower();
        break;
      case 'KEYCODE_VOLUME_UP':
      case 'KEYCODE_VOLUME_DOWN':
        t.volume.level = Math.max(0, Math.min(t.volume.max, t.volume.level + (name === 'KEYCODE_VOLUME_UP' ? 1 : -1)));
        t.volume.muted = false;
        for (const s of this.tv.sessions) s.sendVolume();
        break;
      case 'KEYCODE_VOLUME_MUTE':
      case 'KEYCODE_MUTE':
        t.volume.muted = !t.volume.muted;
        for (const s of this.tv.sessions) s.sendVolume();
        break;
      case 'KEYCODE_HOME':
        this.tv.setCurrentApp(LAUNCHER_PACKAGE);
        break;
      case 'KEYCODE_BACK':
        if (t.textField) this.tv.hideTextField();
        break;
      case 'KEYCODE_SEARCH':
        if (this.has(P.Feature.VOICE)) this.#startVoice();
        else this.tv.showTextField('Search movies, shows, apps and more');
        break;
      default:
        break;
    }
  }

  // ---------------------------------------------------------- IME

  #onImeEdit(edit) {
    const tf = this.tv.tv.textField;
    const reject = (reason, extra = {}) => this.tv._event('ime-ignored', { reason, ...extra }); // TVs stay silent
    if (!this.has(P.Feature.IME)) return reject('IME feature not active');
    if (!tf) return reject('no focused text field');
    const imeCounter = edit.ime_counter ?? 0;
    const fieldCounter = edit.field_counter ?? 0;
    if (this.o.strictImeCounters && (imeCounter !== this.tv.tv.imeSession || fieldCounter !== tf.counterField)) {
      return reject('stale counters', { expected: { ime_counter: this.tv.tv.imeSession, field_counter: tf.counterField }, got: { ime_counter: imeCounter, field_counter: fieldCounter } });
    }
    for (const info of edit.edit_info ?? []) {
      const value = info.text_field_status?.value ?? '';
      // Observed behaviour: the value is inserted at the cursor ("strangerstranger things", #32/#51).
      const chars = [...tf.value];
      chars.splice(tf.cursor, 0, ...value);
      tf.value = chars.join('');
      tf.cursor += [...value].length;
    }
    tf.counterField += 3; // each echo carries a new counter (68 -> 71 in androidtvremote2 #51)
    this.tv._event('ime-text', { value: tf.value });
    this.send(P.tvRemote.imeShowRequest({ counter_field: tf.counterField, value: tf.value, start: tf.cursor, end: tf.cursor, int5: 1, label: tf.label }));
    return undefined;
  }

  // ---------------------------------------------------------- app links

  #onAppLink(link) {
    if (!this.has(P.Feature.APP_LINK)) { this.tv._event('app-link-ignored', { link, reason: 'APP_LINK feature not active' }); return; }
    const pkg = packageForAppLink(link);
    if (!pkg) { this.tv._event('app-link-unresolved', { link }); return; }
    this.tv._event('app-launched', { link, package: pkg });
    this.tv.setCurrentApp(pkg);
  }

  // ---------------------------------------------------------- voice

  #startVoice() {
    this.tv.voiceSessionCounter += 1;
    this.voice = { id: this.tv.voiceSessionCounter, state: 'WAIT_CLIENT_BEGIN', bytes: 0, chunks: 0, endOfSpeechSent: false };
    this.send(P.tvRemote.voiceBegin(this.voice.id, VOICE_PACKAGE));
    this.tv._event('voice-requested', { sessionId: this.voice.id });
  }

  #onVoiceBegin(b) {
    if (!this.voice || b.session_id !== this.voice.id || this.voice.state !== 'WAIT_CLIENT_BEGIN') {
      this.tv._event('voice-unexpected', { message: 'remote_voice_begin', sessionId: b.session_id ?? 0 });
      return;
    }
    this.voice.state = 'STREAMING';
    this.tv._event('voice-begin', { sessionId: this.voice.id });
  }

  #onVoicePayload(p) {
    const v = this.voice;
    if (!v || v.state !== 'STREAMING' || p.session_id !== v.id) {
      this.tv._event('voice-unexpected', { message: 'remote_voice_payload', sessionId: p.session_id ?? 0 });
      return;
    }
    const len = p.samples?.length ?? 0;
    v.bytes += len;
    v.chunks += 1;
    if (len !== RECOMMENDED_VOICE_CHUNK && !this.warnedChunkSize) {
      this.warnedChunkSize = true;
      this.tv._event('voice-chunk-size-warning', { bytes: len, recommended: RECOMMENDED_VOICE_CHUNK });
    }
    if (!v.endOfSpeechSent && v.bytes >= this.o.voiceEndOfSpeechBytes) {
      v.endOfSpeechSent = true;
      this.send(P.tvRemote.voicePayload(v.id)); // end of speech
      this.tv._event('voice-end-of-speech', { sessionId: v.id, bytes: v.bytes });
    }
  }

  #onVoiceEnd(e) {
    const v = this.voice;
    if (!v || e.session_id !== v.id) {
      this.tv._event('voice-unexpected', { message: 'remote_voice_end', sessionId: e.session_id ?? 0 });
      return;
    }
    this.voice = null;
    this.tv._event(v.endOfSpeechSent ? 'voice-end' : 'voice-cancelled', { sessionId: v.id, bytes: v.bytes, chunks: v.chunks });
  }
}

function listen(server, port, host) {
  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, () => { server.off('error', reject); resolve(); });
  });
}
