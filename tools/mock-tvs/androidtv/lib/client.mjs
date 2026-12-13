// Reference client for the Android TV Remote protocol v2, used by the self-test against the mock.
// It follows the behaviour documented in docs/protocols/androidtv.md and is the executable model of
// what the iOS adapter must do. Never point it at a real TV from this repository's tests.
import tls from 'node:tls';
import crypto from 'node:crypto';
import { EventEmitter } from 'node:events';
import { FrameDecoder, frame } from './framing.mjs';
import { secretForCode, PairingCodeError } from './pairing-secret.mjs';
import * as P from './protocol.mjs';

export class PairingError extends Error {
  constructor(code, message) {
    super(message);
    this.code = code;
  }
}

/** Opens a TLS connection with a client certificate. The TV's self-signed certificate is not verified here (TOFU). */
export function connectTls({ host, port, keyPem, certPem, timeoutMs = 5000 }) {
  return new Promise((resolve, reject) => {
    const socket = tls.connect({
      host, port, key: keyPem, cert: certPem, rejectUnauthorized: false, minVersion: 'TLSv1.2',
      checkServerIdentity: () => undefined,
    });
    const timer = setTimeout(() => { socket.destroy(); reject(new Error('connect timeout')); }, timeoutMs);
    socket.once('secureConnect', () => { clearTimeout(timer); socket.off('error', onError); resolve(socket); });
    const onError = (err) => { clearTimeout(timer); reject(err); };
    socket.once('error', onError);
  });
}

/** Frames and parses messages on a socket. Emits 'message' (decoded), 'error' and 'close'. */
class Channel extends EventEmitter {
  constructor(socket, { decode, encode, port, record }) {
    super();
    this.socket = socket;
    this.decode = decode;
    this.encode = encode;
    this.port = port;
    this.record = record;
    this.decoder = new FrameDecoder();
    socket.on('data', (chunk) => {
      let payloads;
      try {
        payloads = this.decoder.push(chunk);
      } catch (err) {
        this.emit('error', err);
        socket.destroy();
        return;
      }
      for (const payload of payloads) {
        let msg;
        try {
          msg = this.decode(payload);
        } catch (err) {
          this.emit('error', err);
          socket.destroy();
          return;
        }
        this.record?.push({ direction: 'tv_to_client', port: this.port, payload_hex: payload.toString('hex') });
        this.emit('message', msg);
      }
    });
    socket.on('error', (err) => this.emit('error', err));
    socket.on('close', () => this.emit('close'));
  }

  send(msg) {
    const payload = this.encode(msg);
    this.record?.push({ direction: 'client_to_tv', port: this.port, payload_hex: payload.toString('hex') });
    this.socket.write(frame(payload));
  }
}

/**
 * Pairs with a TV.
 * @param {object} o
 * @param {(info: {serverCertDer: Buffer, attempt: number}) => Promise<string|null>} o.getCode asks the
 *        user for the code shown on the TV; null cancels. Called again when a code fails the check byte.
 * @returns {Promise<{serverCertDer: Buffer, secret: Buffer, ackEchoesSecret: boolean}>}
 */
export async function pair({ host, port, keyPem, certPem, clientName = 'Telemote', serviceName = 'atvremote', getCode, record, timeoutMs = 10000 }) {
  const socket = await connectTls({ host, port, keyPem, certPem });
  const serverCertDer = socket.getPeerX509Certificate().raw;
  const clientCertDer = new crypto.X509Certificate(certPem).raw;
  const channel = new Channel(socket, { decode: P.decodeOuter, encode: P.encodeOuter, port: 'pairing', record });
  const inbox = [];
  let waiter = null;
  let failure = null;
  const fail = (err) => { failure ??= err; if (waiter) { waiter.reject(failure); waiter = null; } };
  channel.on('message', (m) => { if (waiter) { const w = waiter; waiter = null; w.resolve(m); } else inbox.push(m); });
  channel.on('error', (err) => fail(err));
  channel.on('close', () => fail(new PairingError('closed', 'the TV closed the pairing connection')));
  const next = (kind) => new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new PairingError('timeout', `no ${kind} from the TV`)), timeoutMs);
    const settle = (m) => {
      clearTimeout(timer);
      if (m.status !== 'STATUS_OK') reject(new PairingError(m.status, `TV answered ${m.status}`));
      else if (P.outerKind(m) !== kind) reject(new PairingError('unexpected', `expected ${kind}, got ${P.outerKind(m)}`));
      else resolve(m);
    };
    if (inbox.length) settle(inbox.shift());
    else if (failure) { clearTimeout(timer); reject(failure); }
    else waiter = { resolve: settle, reject: (e) => { clearTimeout(timer); reject(e); } };
  });
  try {
    channel.send(P.clientPairing.pairingRequest(clientName, serviceName));
    await next('pairing_request_ack');
    channel.send(P.clientPairing.options());
    await next('options');
    channel.send(P.clientPairing.configuration());
    await next('configuration_ack'); // the TV now shows the code
    let secret;
    for (let attempt = 1; ; attempt++) {
      const code = await getCode({ serverCertDer, attempt });
      if (code === null) throw new PairingError('cancelled', 'pairing cancelled');
      try {
        ({ secret } = secretForCode({ clientCertDer, serverCertDer, code }));
        break;
      } catch (err) {
        if (!(err instanceof PairingCodeError)) throw err;
        // Wrong or mistyped code: tell the user, keep the connection, ask again. Nothing is sent.
      }
    }
    channel.send(P.clientPairing.secret(secret));
    const ack = await next('secret_ack');
    return { serverCertDer, secret, ackEchoesSecret: Buffer.compare(ack.secret_ack.secret, secret) === 0 };
  } finally {
    socket.end();
  }
}

/** Sends an already-computed secret (used to exercise the TV's bad-secret path). */
export async function pairWithRawSecret({ host, port, keyPem, certPem, secret, record }) {
  const socket = await connectTls({ host, port, keyPem, certPem });
  const channel = new Channel(socket, { decode: P.decodeOuter, encode: P.encodeOuter, port: 'pairing', record });
  const messages = [];
  const closed = new Promise((resolve) => channel.on('close', resolve));
  channel.on('message', (m) => {
    messages.push(m);
    const kind = P.outerKind(m);
    if (m.status !== 'STATUS_OK') return;
    if (kind === 'pairing_request_ack') channel.send(P.clientPairing.options());
    else if (kind === 'options') channel.send(P.clientPairing.configuration());
    else if (kind === 'configuration_ack') channel.send(P.clientPairing.secret(secret));
  });
  channel.on('error', () => {});
  channel.send(P.clientPairing.pairingRequest('Telemote'));
  await closed;
  return messages;
}

export const DEFAULT_CLIENT_FEATURES = P.Feature.PING | P.Feature.KEY | P.Feature.IME | P.Feature.POWER |
  P.Feature.VOLUME | P.Feature.APP_LINK; // 615, as tronikos/androidtvremote2 with IME on
export const VOICE_CHUNK_BYTES = 20480;

/** Remote-control session on port 6466. */
export class RemoteClient extends EventEmitter {
  constructor({ host, port, keyPem, certPem, features = DEFAULT_CLIENT_FEATURES, packageName = 'app.telemote', appVersion = '1.0.0', pinnedServerSpkiSha256, autoPong = true, record }) {
    super();
    Object.assign(this, { host, port, keyPem, certPem, wantedFeatures: features, packageName, appVersion, pinnedServerSpkiSha256, autoPong, record });
    this.activeFeatures = 0;
    this.tvFeatures = 0;
    this.deviceInfo = null;
    this.isOn = null;
    this.volume = null;
    this.currentApp = null;
    this.ime = { counter: 0, fieldCounter: 0, fromKeyInject: false, batchCounter: 0, batchFieldCounter: 0, value: null, label: null };
    this.pendingVoice = null;
  }

  /** Connects and resolves when the TV reports remote_start (the session is usable). */
  async connect(timeoutMs = 5000) {
    this.socket = await connectTls({ host: this.host, port: this.port, keyPem: this.keyPem, certPem: this.certPem, timeoutMs });
    if (this.pinnedServerSpkiSha256) {
      const spki = this.socket.getPeerX509Certificate().publicKey.export({ type: 'spki', format: 'der' });
      const got = crypto.createHash('sha256').update(spki).digest('hex');
      if (got !== this.pinnedServerSpkiSha256) {
        this.socket.destroy();
        throw new Error('server key changed since pairing (TOFU pin mismatch)');
      }
    }
    this.channel = new Channel(this.socket, { decode: P.decodeRemote, encode: P.encodeRemote, port: 'remote', record: this.record });
    this.closed = new Promise((resolve) => this.channel.on('close', resolve));
    this.channel.on('close', () => this.emit('close'));
    this.channel.on('error', (err) => this.emit('channel-error', err));
    this.channel.on('message', (m) => this.#onMessage(m));
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('no remote_start from the TV')), timeoutMs);
      const onClose = () => { clearTimeout(timer); reject(new Error('connection closed before the session started (not paired?)')); };
      this.channel.once('close', onClose);
      this.once('ready', () => { clearTimeout(timer); this.channel.off('close', onClose); resolve(this); });
    });
  }

  #onMessage(m) {
    const kind = P.remoteKind(m);
    this.emit('message', kind, m);
    switch (kind) {
      case 'remote_configure': {
        // The TV may send remote_configure twice (Aymkdn wiki capture); answer each one, like tronikos.
        if (m.remote_configure.device_info) this.deviceInfo = m.remote_configure.device_info;
        if (m.remote_configure.code1 !== undefined) this.tvFeatures = m.remote_configure.code1;
        this.activeFeatures = this.wantedFeatures & this.tvFeatures;
        this.channel.send(P.clientRemote.configure(this.activeFeatures, { packageName: this.packageName, appVersion: this.appVersion }));
        break;
      }
      case 'remote_set_active':
        this.channel.send(P.clientRemote.setActive(this.activeFeatures));
        break;
      case 'remote_start':
        this.isOn = m.remote_start.started ?? false;
        this.emit('power', this.isOn);
        this.emit('ready');
        break;
      case 'remote_set_volume_level': {
        const v = m.remote_set_volume_level;
        this.volume = { level: v.volume_level ?? 0, max: v.volume_max ?? 0, muted: v.volume_muted ?? false };
        this.emit('volume', this.volume);
        break;
      }
      case 'remote_ime_key_inject': {
        const k = m.remote_ime_key_inject;
        this.currentApp = k.app_info?.app_package ?? null;
        // Take the key-inject counters as they come, zeros included (androidtvremote2 #51).
        this.ime.counter = k.app_info?.counter ?? 0;
        this.ime.fieldCounter = k.text_field_status?.counter_field ?? 0;
        this.ime.fromKeyInject = this.ime.counter !== 0 || this.ime.fieldCounter !== 0;
        this.ime.value = k.text_field_status ? (k.text_field_status.value ?? '') : null;
        this.ime.label = k.text_field_status?.label ?? null;
        this.emit('app', this.currentApp);
        if (k.text_field_status) this.emit('ime-focus', { label: this.ime.label, value: this.ime.value });
        break;
      }
      case 'remote_ime_show_request': {
        const s = m.remote_ime_show_request.remote_text_field_status;
        if (s) {
          this.ime.fieldCounter = s.counter_field ?? 0;
          this.ime.value = s.value ?? '';
          this.emit('ime-text', this.ime.value);
        }
        break;
      }
      case 'remote_ime_batch_edit':
        // Fallback only: these counters were wrong on every TV in androidtvremote2 #51.
        this.ime.batchCounter = m.remote_ime_batch_edit.ime_counter ?? 0;
        this.ime.batchFieldCounter = m.remote_ime_batch_edit.field_counter ?? 0;
        break;
      case 'remote_ping_request':
        if (this.autoPong) this.channel.send(P.clientRemote.pingResponse(m.remote_ping_request.val1 ?? 0));
        break;
      case 'remote_voice_begin':
        if (this.pendingVoice) { const p = this.pendingVoice; this.pendingVoice = null; p.resolve(m.remote_voice_begin.session_id ?? 0); }
        break;
      case 'remote_voice_payload':
        this.emit('voice-end-of-speech', m.remote_voice_payload.session_id ?? 0);
        break;
      case 'remote_error':
        this.emit('remote-error', m.remote_error);
        break;
      default:
        break;
    }
  }

  sendKey(key, direction = 'SHORT') {
    this.channel.send(P.clientRemote.key(key, direction));
  }

  async longPress(key, ms) {
    this.sendKey(key, 'START_LONG');
    await new Promise((r) => setTimeout(r, ms));
    this.sendKey(key, 'END_LONG');
  }

  /** Inserts text into the focused field (start = end = length, like tronikos 0.3.3). */
  sendText(text) {
    const useKeyInject = this.ime.fromKeyInject;
    this.channel.send(P.clientRemote.imeBatchEdit({
      imeCounter: useKeyInject ? this.ime.counter : this.ime.batchCounter,
      fieldCounter: useKeyInject ? this.ime.fieldCounter : this.ime.batchFieldCounter,
      text,
    }));
  }

  launchApp(link) {
    this.channel.send(P.clientRemote.appLink(link));
  }

  /** KEYCODE_SEARCH, wait for the TV's remote_voice_begin, answer it. Returns the session id. */
  startVoice(timeoutMs = 2000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => { this.pendingVoice = null; reject(new Error('no remote_voice_begin (VOICE feature not active?)')); }, timeoutMs);
      this.pendingVoice = {
        resolve: (sessionId) => {
          clearTimeout(timer);
          this.channel.send(P.clientRemote.voiceBegin(sessionId));
          resolve(sessionId);
        },
      };
      this.sendKey('KEYCODE_SEARCH');
    });
  }

  /** Streams 16-bit mono 8 kHz PCM in 20480-byte chunks (the last one zero-padded). */
  sendVoice(sessionId, pcm) {
    for (let i = 0; i < pcm.length; i += VOICE_CHUNK_BYTES) {
      const chunk = Buffer.alloc(VOICE_CHUNK_BYTES);
      pcm.copy(chunk, 0, i, Math.min(pcm.length, i + VOICE_CHUNK_BYTES));
      this.channel.send(P.clientRemote.voicePayload(sessionId, chunk));
    }
  }

  endVoice(sessionId) {
    this.channel.send(P.clientRemote.voiceEnd(sessionId));
  }

  /** Writes raw bytes (fuzz tests). */
  writeRaw(bytes) {
    this.socket.write(bytes);
  }

  close() {
    this.socket?.end();
  }
}
