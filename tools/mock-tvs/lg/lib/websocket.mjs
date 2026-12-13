// Minimal RFC 6455 WebSocket implementation (server and client side) for the LG mock TV and its
// self-test. Zero dependencies, Node >= 22. Not a general-purpose library: no extensions, no
// subprotocols, text-oriented. It is strict on purpose so it can act as a reference peer in tests.

import { createHash, randomBytes } from 'node:crypto';
import { EventEmitter } from 'node:events';
import net from 'node:net';
import tls from 'node:tls';

export const WS_GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11';
export const Opcode = Object.freeze({ CONTINUATION: 0x0, TEXT: 0x1, BINARY: 0x2, CLOSE: 0x8, PING: 0x9, PONG: 0xa });
export const CloseCode = Object.freeze({
  NORMAL: 1000, GOING_AWAY: 1001, PROTOCOL_ERROR: 1002, UNSUPPORTED_DATA: 1003, NO_STATUS: 1005,
  ABNORMAL: 1006, INVALID_PAYLOAD: 1007, POLICY_VIOLATION: 1008, MESSAGE_TOO_BIG: 1009, INTERNAL_ERROR: 1011,
});

const KNOWN_OPCODES = new Set([0x0, 0x1, 0x2, 0x8, 0x9, 0xa]);

export class ProtocolError extends Error {
  constructor(code, reason) {
    super(reason);
    this.name = 'ProtocolError';
    this.code = code;
  }
}

export function acceptKeyFor(key) {
  return createHash('sha1').update(key + WS_GUID).digest('base64');
}

function isValidCloseCode(code) {
  if (code >= 3000 && code <= 4999) return true;
  return [1000, 1001, 1002, 1003, 1007, 1008, 1009, 1010, 1011, 1012, 1013, 1014].includes(code);
}

/** Encode one frame. `mask` must be true for client-to-server frames. */
export function encodeFrame({ opcode, payload = Buffer.alloc(0), fin = true, mask = false }) {
  const body = Buffer.isBuffer(payload) ? payload : Buffer.from(payload);
  const len = body.length;
  let header;
  if (len < 126) {
    header = Buffer.alloc(2);
    header[1] = len;
  } else if (len < 0x10000) {
    header = Buffer.alloc(4);
    header[1] = 126;
    header.writeUInt16BE(len, 2);
  } else {
    header = Buffer.alloc(10);
    header[1] = 127;
    header.writeBigUInt64BE(BigInt(len), 2);
  }
  header[0] = (fin ? 0x80 : 0) | opcode;
  if (!mask) return Buffer.concat([header, body]);
  header[1] |= 0x80;
  const key = randomBytes(4);
  const masked = Buffer.allocUnsafe(len);
  for (let i = 0; i < len; i++) masked[i] = body[i] ^ key[i & 3];
  return Buffer.concat([header, key, masked]);
}

/**
 * Incremental frame parser. push() returns {frames, error}: the complete frames parsed so far and,
 * when the bytes that follow them violate the protocol, a ProtocolError the peer must answer by
 * failing the connection (frames before the bad one are still delivered). Avoids quadratic copying
 * while a large payload trickles in.
 */
export class FrameParser {
  constructor({ expectMasked, maxPayload }) {
    this.expectMasked = expectMasked;
    this.maxPayload = maxPayload;
    this.pending = [];
    this.pendingLength = 0;
    this.need = 2;
  }

  push(chunk) {
    this.pending.push(chunk);
    this.pendingLength += chunk.length;
    if (this.pendingLength < this.need) return { frames: [], error: null };
    let buf = this.pending.length === 1 ? this.pending[0] : Buffer.concat(this.pending, this.pendingLength);
    this.pending = [];
    this.pendingLength = 0;
    const frames = [];
    for (;;) {
      let result;
      try {
        result = this.#next(buf);
      } catch (error) {
        if (error instanceof ProtocolError) return { frames, error };
        throw error;
      }
      if (typeof result === 'number') {
        this.need = result;
        if (buf.length > 0) {
          this.pending.push(buf);
          this.pendingLength = buf.length;
        }
        return { frames, error: null };
      }
      frames.push(result.frame);
      buf = buf.subarray(result.consumed);
      this.need = 2;
    }
  }

  get bufferedBytes() {
    return this.pendingLength;
  }

  #next(b) {
    if (b.length < 2) return 2;
    const fin = (b[0] & 0x80) !== 0;
    const rsv = (b[0] >> 4) & 0x07;
    const opcode = b[0] & 0x0f;
    const masked = (b[1] & 0x80) !== 0;
    let len = b[1] & 0x7f;
    let offset = 2;
    if (rsv !== 0) throw new ProtocolError(CloseCode.PROTOCOL_ERROR, 'RSV bits set without a negotiated extension');
    if (!KNOWN_OPCODES.has(opcode)) throw new ProtocolError(CloseCode.PROTOCOL_ERROR, `reserved opcode 0x${opcode.toString(16)}`);
    if (opcode >= 0x8) {
      if (!fin) throw new ProtocolError(CloseCode.PROTOCOL_ERROR, 'fragmented control frame');
      if (len > 125) throw new ProtocolError(CloseCode.PROTOCOL_ERROR, 'control frame payload over 125 bytes');
    }
    if (masked !== this.expectMasked) {
      throw new ProtocolError(CloseCode.PROTOCOL_ERROR, masked ? 'server-to-client frame is masked' : 'client-to-server frame is not masked');
    }
    if (len === 126) {
      if (b.length < 4) return 4;
      len = b.readUInt16BE(2);
      offset = 4;
    } else if (len === 127) {
      if (b.length < 10) return 10;
      const big = b.readBigUInt64BE(2);
      if (big >> 63n) throw new ProtocolError(CloseCode.PROTOCOL_ERROR, 'most significant bit of 64-bit length set');
      if (big > BigInt(this.maxPayload)) throw new ProtocolError(CloseCode.MESSAGE_TOO_BIG, `frame of ${big} bytes exceeds ${this.maxPayload}`);
      len = Number(big);
      offset = 10;
    }
    if (len > this.maxPayload) throw new ProtocolError(CloseCode.MESSAGE_TOO_BIG, `frame of ${len} bytes exceeds ${this.maxPayload}`);
    const maskOffset = offset;
    if (masked) offset += 4;
    const total = offset + len;
    if (b.length < total) return total;
    let payload;
    if (masked) {
      payload = Buffer.allocUnsafe(len);
      for (let i = 0; i < len; i++) payload[i] = b[offset + i] ^ b[maskOffset + (i & 3)];
    } else {
      payload = Buffer.from(b.subarray(offset, total));
    }
    return { frame: { fin, opcode, payload }, consumed: total };
  }
}

// ignoreBOM: keep a leading U+FEFF; a WebSocket text payload must be delivered unchanged.
const utf8 = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });

/**
 * One WebSocket connection on an already upgraded socket.
 * Events: 'message' (string), 'binary' (Buffer), 'ping' (Buffer), 'pong' (Buffer),
 * 'protocol-error' ({code, reason}), 'close' ({code, reason, wasClean}).
 */
export class WebSocketConnection extends EventEmitter {
  constructor(socket, { role, maxPayload = 1024 * 1024, maxMessage = maxPayload, autoPong = true, head = null }) {
    super();
    this.socket = socket;
    this.role = role;
    this.maskOutgoing = role === 'client';
    this.autoPong = autoPong;
    this.maxMessage = maxMessage;
    this.parser = new FrameParser({ expectMasked: role === 'server', maxPayload });
    this.fragments = null;
    this.fragmentOpcode = null;
    this.fragmentLength = 0;
    this.closeSent = false;
    this.closeReceived = null;
    this.closed = false;
    this.failed = false;
    this.readyState = 'open';
    socket.setNoDelay?.(true);
    socket.on('data', (chunk) => this.#onData(chunk));
    socket.on('error', (error) => this.emit('socket-error', error));
    socket.on('close', () => this.#finish());
    // setImmediate (not a microtask) so a caller awaiting the connection can attach listeners first.
    if (head && head.length) setImmediate(() => this.#onData(head));
  }

  #onData(chunk) {
    if (this.closed || this.failed) return;
    const { frames, error: parseError } = this.parser.push(chunk);
    for (const frame of frames) {
      if (this.closed || this.failed || this.closeReceived) return;
      try {
        this.#onFrame(frame);
      } catch (error) {
        if (error instanceof ProtocolError) return this.#fail(error.code, error.message);
        throw error;
      }
    }
    if (parseError && !this.closed && !this.failed && !this.closeReceived) this.#fail(parseError.code, parseError.message);
  }

  #onFrame({ fin, opcode, payload }) {
    switch (opcode) {
      case Opcode.TEXT:
      case Opcode.BINARY:
        if (this.fragmentOpcode !== null) throw new ProtocolError(CloseCode.PROTOCOL_ERROR, 'new data frame inside a fragmented message');
        if (fin) return this.#deliver(opcode, payload);
        this.fragmentOpcode = opcode;
        this.fragments = [payload];
        this.fragmentLength = payload.length;
        return this.#checkMessageSize();
      case Opcode.CONTINUATION: {
        if (this.fragmentOpcode === null) throw new ProtocolError(CloseCode.PROTOCOL_ERROR, 'continuation frame without a message');
        this.fragments.push(payload);
        this.fragmentLength += payload.length;
        this.#checkMessageSize();
        if (!fin) return undefined;
        const whole = Buffer.concat(this.fragments, this.fragmentLength);
        const op = this.fragmentOpcode;
        this.fragments = null;
        this.fragmentOpcode = null;
        this.fragmentLength = 0;
        return this.#deliver(op, whole);
      }
      case Opcode.PING:
        this.emit('ping', payload);
        if (this.autoPong) this.#write(encodeFrame({ opcode: Opcode.PONG, payload, mask: this.maskOutgoing }));
        return undefined;
      case Opcode.PONG:
        this.emit('pong', payload);
        return undefined;
      case Opcode.CLOSE:
        return this.#onClose(payload);
      default:
        throw new ProtocolError(CloseCode.PROTOCOL_ERROR, `unexpected opcode ${opcode}`);
    }
  }

  #checkMessageSize() {
    if (this.fragmentLength > this.maxMessage) {
      throw new ProtocolError(CloseCode.MESSAGE_TOO_BIG, `message exceeds ${this.maxMessage} bytes`);
    }
  }

  #deliver(opcode, payload) {
    if (payload.length > this.maxMessage) throw new ProtocolError(CloseCode.MESSAGE_TOO_BIG, `message exceeds ${this.maxMessage} bytes`);
    if (opcode === Opcode.BINARY) {
      this.emit('binary', payload);
      return;
    }
    let text;
    try {
      text = utf8.decode(payload);
    } catch {
      throw new ProtocolError(CloseCode.INVALID_PAYLOAD, 'text frame is not valid UTF-8');
    }
    this.emit('message', text);
  }

  #onClose(payload) {
    let code = CloseCode.NO_STATUS;
    let reason = '';
    if (payload.length === 1) throw new ProtocolError(CloseCode.PROTOCOL_ERROR, 'close frame with a 1-byte payload');
    if (payload.length >= 2) {
      code = payload.readUInt16BE(0);
      if (!isValidCloseCode(code)) throw new ProtocolError(CloseCode.PROTOCOL_ERROR, `invalid close code ${code}`);
      try {
        reason = utf8.decode(payload.subarray(2));
      } catch {
        throw new ProtocolError(CloseCode.INVALID_PAYLOAD, 'close reason is not valid UTF-8');
      }
    }
    this.closeReceived = { code, reason };
    if (!this.closeSent) {
      this.closeSent = true;
      const echo = code === CloseCode.NO_STATUS ? Buffer.alloc(0) : payload.subarray(0, 2);
      this.#write(encodeFrame({ opcode: Opcode.CLOSE, payload: echo, mask: this.maskOutgoing }));
    }
    this.readyState = 'closing';
    // The server closes the TCP connection first (RFC 6455 section 7.1.1).
    if (this.role === 'server') this.socket.end();
    else setTimeout(() => this.socket.destroy(), 1000).unref();
  }

  #fail(code, reason) {
    if (this.failed) return;
    this.failed = true;
    this.emit('protocol-error', { code, reason });
    this.close(code, reason.slice(0, 120));
    setTimeout(() => this.socket.destroy(), 200).unref();
  }

  #finish() {
    if (this.closed) return;
    this.closed = true;
    this.readyState = 'closed';
    const info = this.closeReceived
      ? { ...this.closeReceived, wasClean: true }
      : { code: CloseCode.ABNORMAL, reason: '', wasClean: false };
    this.emit('close', info);
  }

  #write(buffer) {
    if (this.socket.destroyed || this.socket.writableEnded) return false;
    try {
      return this.socket.write(buffer);
    } catch {
      return false;
    }
  }

  /** Send a text message, optionally split into fragments of `fragmentSize` bytes. */
  send(text, { fragmentSize = 0 } = {}) {
    if (this.closeSent || this.closed) return false;
    const payload = Buffer.from(text, 'utf8');
    if (!fragmentSize || payload.length <= fragmentSize) {
      return this.#write(encodeFrame({ opcode: Opcode.TEXT, payload, mask: this.maskOutgoing }));
    }
    let ok = true;
    for (let offset = 0; offset < payload.length; offset += fragmentSize) {
      const part = payload.subarray(offset, offset + fragmentSize);
      const opcode = offset === 0 ? Opcode.TEXT : Opcode.CONTINUATION;
      const fin = offset + fragmentSize >= payload.length;
      ok = this.#write(encodeFrame({ opcode, payload: part, fin, mask: this.maskOutgoing })) && ok;
    }
    return ok;
  }

  sendBinary(buffer) {
    if (this.closeSent || this.closed) return false;
    return this.#write(encodeFrame({ opcode: Opcode.BINARY, payload: buffer, mask: this.maskOutgoing }));
  }

  /** Write raw bytes (fuzzing). */
  sendRaw(buffer) {
    return this.#write(buffer);
  }

  ping(payload = Buffer.alloc(0)) {
    return this.#write(encodeFrame({ opcode: Opcode.PING, payload, mask: this.maskOutgoing }));
  }

  close(code = CloseCode.NORMAL, reason = '') {
    if (this.closeSent || this.closed) return;
    this.closeSent = true;
    this.readyState = 'closing';
    const reasonBytes = Buffer.from(reason, 'utf8').subarray(0, 123);
    const body = Buffer.alloc(2 + reasonBytes.length);
    body.writeUInt16BE(code, 0);
    reasonBytes.copy(body, 2);
    this.#write(encodeFrame({ opcode: Opcode.CLOSE, payload: body, mask: this.maskOutgoing }));
    const timer = setTimeout(() => this.socket.destroy(), 1500);
    timer.unref();
  }

  terminate() {
    this.socket.destroy();
  }
}

/** Validate an HTTP upgrade request. Returns {key} or {status, message}. */
export function checkUpgradeRequest(req) {
  const upgrade = String(req.headers.upgrade ?? '').toLowerCase();
  const connection = String(req.headers.connection ?? '').toLowerCase();
  const key = req.headers['sec-websocket-key'];
  const version = req.headers['sec-websocket-version'];
  if (req.method !== 'GET') return { status: 405, message: 'Method Not Allowed' };
  if (upgrade !== 'websocket' || !connection.split(',').map((s) => s.trim()).includes('upgrade')) {
    return { status: 400, message: 'Bad Request' };
  }
  if (version !== '13') return { status: 426, message: 'Upgrade Required' };
  if (typeof key !== 'string' || Buffer.from(key, 'base64').length !== 16) return { status: 400, message: 'Bad Request' };
  return { key };
}

/** Complete a server-side upgrade on a raw socket from an 'upgrade' event. */
export function acceptUpgrade(req, socket, head, options = {}) {
  const check = checkUpgradeRequest(req);
  if (!check.key) {
    rejectUpgrade(socket, check.status, check.message);
    return null;
  }
  socket.write(
    'HTTP/1.1 101 Switching Protocols\r\n' +
      'Upgrade: websocket\r\n' +
      'Connection: Upgrade\r\n' +
      `Sec-WebSocket-Accept: ${acceptKeyFor(check.key)}\r\n\r\n`,
  );
  return new WebSocketConnection(socket, { role: 'server', head, ...options });
}

export function rejectUpgrade(socket, status, message) {
  const body = `${status} ${message}\n`;
  socket.end(`HTTP/1.1 ${status} ${message}\r\nConnection: close\r\nContent-Type: text/plain\r\nContent-Length: ${body.length}\r\n\r\n${body}`);
}

/**
 * Client-side connect (used by the self-test). Resolves with a WebSocketConnection that also
 * carries `peerCertificate` (for wss) and `response` (status line and headers).
 * Certificate validation is off: the caller pins the fingerprint itself (TOFU), like the app.
 */
export function connectWebSocket(url, { timeoutMs = 3000, maxPayload = 8 * 1024 * 1024, headers = {}, autoPong = true } = {}) {
  const target = new URL(url);
  const secure = target.protocol === 'wss:';
  if (!secure && target.protocol !== 'ws:') return Promise.reject(new Error(`unsupported scheme ${target.protocol}`));
  const host = target.hostname.replace(/^\[|\]$/g, '');
  const port = Number(target.port || (secure ? 443 : 80));
  const path = `${target.pathname || '/'}${target.search}`;
  return new Promise((resolve, reject) => {
    let settled = false;
    const fail = (error) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      socket.destroy();
      reject(error);
    };
    const socket = secure
      ? tls.connect({ host, port, rejectUnauthorized: false, servername: net.isIP(host) ? undefined : host })
      : net.connect({ host, port });
    const timer = setTimeout(() => fail(new Error(`timeout connecting to ${url}`)), timeoutMs);
    const onClosedEarly = () => fail(new Error(`connection to ${url} closed before the upgrade completed`));
    socket.once('error', fail);
    socket.once('close', onClosedEarly);
    socket.once(secure ? 'secureConnect' : 'connect', () => {
      const key = randomBytes(16).toString('base64');
      const extra = Object.entries(headers).map(([k, v]) => `${k}: ${v}\r\n`).join('');
      socket.write(
        `GET ${path} HTTP/1.1\r\nHost: ${target.host}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n` +
          `Sec-WebSocket-Key: ${key}\r\nSec-WebSocket-Version: 13\r\n${extra}\r\n`,
      );
      let buffered = Buffer.alloc(0);
      const onData = (chunk) => {
        buffered = Buffer.concat([buffered, chunk]);
        const end = buffered.indexOf('\r\n\r\n');
        if (end === -1) {
          if (buffered.length > 16384) fail(new Error('upgrade response headers too large'));
          return;
        }
        socket.off('data', onData);
        const lines = buffered.subarray(0, end).toString('latin1').split('\r\n');
        const statusLine = lines.shift() ?? '';
        const responseHeaders = {};
        for (const line of lines) {
          const idx = line.indexOf(':');
          if (idx > 0) responseHeaders[line.slice(0, idx).trim().toLowerCase()] = line.slice(idx + 1).trim();
        }
        const status = Number(statusLine.split(' ')[1]);
        if (status !== 101) return fail(Object.assign(new Error(`upgrade refused: ${statusLine}`), { status }));
        if (responseHeaders['sec-websocket-accept'] !== acceptKeyFor(key)) return fail(new Error('bad Sec-WebSocket-Accept'));
        settled = true;
        clearTimeout(timer);
        socket.off('error', fail);
        socket.off('close', onClosedEarly);
        const head = buffered.subarray(end + 4);
        const conn = new WebSocketConnection(socket, { role: 'client', maxPayload, autoPong, head });
        conn.response = { status, statusLine, headers: responseHeaders };
        conn.peerCertificate = secure ? socket.getPeerCertificate(true) : null;
        resolve(conn);
      };
      socket.on('data', onData);
    });
  });
}
