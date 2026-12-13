// Minimal RFC 6455 WebSocket implementation (server side and client side) for the mock TV and its
// self-test. Node >= 22, no dependencies. Not a general-purpose library: no extensions, no
// subprotocols, no compression.
//
// Strictness follows RFC 6455 §5 and §7: reserved bits, reserved opcodes, masking direction,
// control-frame rules, fragmentation order, close codes and UTF-8 validity are all enforced, and a
// violation fails the connection with close code 1002 (protocol error), 1007 (invalid UTF-8) or
// 1009 (message too big). The message size limit is checked before any payload is buffered.

import { createHash, randomBytes } from 'node:crypto';
import { EventEmitter } from 'node:events';
import net from 'node:net';
import tls from 'node:tls';

export const WS_GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11';
export const DEFAULT_MAX_MESSAGE_BYTES = 1024 * 1024;
export const OP = Object.freeze({ CONTINUATION: 0x0, TEXT: 0x1, BINARY: 0x2, CLOSE: 0x8, PING: 0x9, PONG: 0xa });

const KNOWN_OPCODES = new Set([0x0, 0x1, 0x2, 0x8, 0x9, 0xa]);
// ignoreBOM keeps a leading U+FEFF in the text, so payload-level tests see the exact bytes sent.
const UTF8 = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });

export class ProtocolError extends Error {
  constructor(code, message) {
    super(message);
    this.code = code;
  }
}

export function computeAccept(key) {
  return createHash('sha1').update(key + WS_GUID).digest('base64');
}

export function sha256Hex(buffer) {
  return createHash('sha256').update(buffer).digest('hex');
}

/** Close codes a peer may send (RFC 6455 §7.4 plus the IANA registry: 1012-1014). */
export function isValidCloseCode(code) {
  return (code >= 1000 && code <= 1003) || (code >= 1007 && code <= 1014) || (code >= 3000 && code <= 4999);
}

export function encodeFrame({ opcode, payload = Buffer.alloc(0), fin = true, rsv = 0, mask = false }) {
  const data = Buffer.isBuffer(payload) ? payload : Buffer.from(payload);
  const len = data.length;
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
    header.writeUInt32BE(Math.floor(len / 0x100000000), 2);
    header.writeUInt32BE(len >>> 0, 6);
  }
  header[0] = (fin ? 0x80 : 0) | ((rsv & 0x7) << 4) | (opcode & 0x0f);
  if (!mask) return Buffer.concat([header, data]);
  header[1] |= 0x80;
  const key = randomBytes(4);
  const masked = Buffer.allocUnsafe(len);
  for (let i = 0; i < len; i++) masked[i] = data[i] ^ key[i & 3];
  return Buffer.concat([header, key, masked]);
}

/**
 * One WebSocket connection over an established socket.
 * Events: 'message' (string), 'binary' (Buffer), 'ping' (Buffer), 'pong' (Buffer),
 * 'closeFrame' (code, reason), 'protocolError' ({ code, reason }), 'handlerError' (Error),
 * 'socketError' (Error), 'close' ({ code, reason, wasClean, closeFrameReceived, failure }).
 */
export class WebSocketConnection extends EventEmitter {
  #buffer = Buffer.alloc(0);
  #fragments = null;
  #fragmentOpcode = 0;
  #fragmentBytes = 0;
  #closeTimer = null;

  constructor(socket, { role, head = null, maxMessageBytes = DEFAULT_MAX_MESSAGE_BYTES, autoPong = true } = {}) {
    super();
    if (role !== 'server' && role !== 'client') throw new TypeError('role must be "server" or "client"');
    this.socket = socket;
    this.role = role;
    this.maxMessageBytes = maxMessageBytes;
    this.autoPong = autoPong;
    this.closeSent = false;
    this.closeReceived = false;
    this.closeCode = null;
    this.closeReason = '';
    this.failure = null;
    this.closed = false;
    socket.setNoDelay?.(true);
    socket.on('data', (chunk) => this.#onData(chunk));
    socket.on('error', (err) => this.emit('socketError', err));
    socket.on('close', () => this.#onSocketClose());
    if (head && head.length > 0) {
      // Bytes that arrived with the handshake stay first in the buffer; parsing waits one turn so
      // the caller can attach its listeners.
      this.#buffer = Buffer.from(head);
      setImmediate(() => this.#drain());
    }
  }

  get isOpen() {
    return !this.closed && !this.closeSent && !this.failure && !this.socket.destroyed;
  }

  send(text) {
    return this.#writeFrame(OP.TEXT, Buffer.from(String(text), 'utf8'));
  }

  sendBinary(buffer) {
    return this.#writeFrame(OP.BINARY, Buffer.from(buffer));
  }

  ping(payload = Buffer.alloc(0)) {
    return this.#writeFrame(OP.PING, Buffer.from(payload));
  }

  pong(payload = Buffer.alloc(0)) {
    return this.#writeFrame(OP.PONG, Buffer.from(payload));
  }

  /** Writes bytes as they are (used by the mock to inject malformed frames). */
  sendRaw(buffer) {
    if (this.socket.destroyed || !this.socket.writable) return false;
    this.socket.write(buffer);
    return true;
  }

  /** Starts the closing handshake. */
  close(code = 1000, reason = '') {
    if (this.closeSent || this.closed) return;
    this.#sendClose(code, reason);
    this.#armCloseTimer(2000);
  }

  /** Drops the TCP connection without a close frame. */
  terminate() {
    this.socket.destroy();
  }

  #writeFrame(opcode, payload) {
    if (this.closed || this.socket.destroyed || !this.socket.writable) return false;
    if (this.closeSent && opcode !== OP.CLOSE) return false;
    this.socket.write(encodeFrame({ opcode, payload, mask: this.role === 'client' }));
    return true;
  }

  #sendClose(code, reason) {
    let payload = Buffer.alloc(0);
    if (code !== null && code !== undefined) {
      const reasonBytes = Buffer.from(String(reason ?? ''), 'utf8').subarray(0, 123);
      payload = Buffer.alloc(2 + reasonBytes.length);
      payload.writeUInt16BE(code, 0);
      reasonBytes.copy(payload, 2);
    }
    this.#writeFrame(OP.CLOSE, payload);
    this.closeSent = true;
  }

  #armCloseTimer(ms) {
    clearTimeout(this.#closeTimer);
    this.#closeTimer = setTimeout(() => this.socket.destroy(), ms);
    this.#closeTimer.unref?.();
  }

  #onData(chunk) {
    if (this.closed || this.failure) return;
    this.#buffer = this.#buffer.length === 0 ? chunk : Buffer.concat([this.#buffer, chunk]);
    this.#drain();
  }

  #drain() {
    if (this.closed || this.failure) return;
    try {
      while (!this.closed && !this.failure && this.#parseOne()) {
        // keep parsing complete frames
      }
    } catch (err) {
      if (err instanceof ProtocolError) {
        this.#fail(err.code, err.message);
      } else {
        this.emit('handlerError', err);
        this.#fail(1011, 'internal error');
      }
    }
  }

  // Returns true when one complete frame was consumed, false when more bytes are needed.
  #parseOne() {
    const buf = this.#buffer;
    if (buf.length < 2) return false;
    const b0 = buf[0];
    const b1 = buf[1];
    const fin = (b0 & 0x80) !== 0;
    const rsv = (b0 & 0x70) >> 4;
    const opcode = b0 & 0x0f;
    const masked = (b1 & 0x80) !== 0;
    let len = b1 & 0x7f;
    let offset = 2;

    if (rsv !== 0) throw new ProtocolError(1002, 'reserved bits set without a negotiated extension');
    if (!KNOWN_OPCODES.has(opcode)) throw new ProtocolError(1002, `reserved opcode 0x${opcode.toString(16)}`);
    const isControl = opcode >= 0x8;
    if (isControl && !fin) throw new ProtocolError(1002, 'fragmented control frame');
    if (isControl && len > 125) throw new ProtocolError(1002, 'control frame payload over 125 bytes');
    if (this.role === 'server' && !masked) throw new ProtocolError(1002, 'client frame is not masked');
    if (this.role === 'client' && masked) throw new ProtocolError(1002, 'server frame is masked');
    if (opcode === OP.CONTINUATION && !this.#fragments) throw new ProtocolError(1002, 'continuation frame without a started message');
    if ((opcode === OP.TEXT || opcode === OP.BINARY) && this.#fragments) {
      throw new ProtocolError(1002, 'new data frame while a fragmented message is open');
    }

    if (len === 126) {
      if (buf.length < 4) return false;
      len = buf.readUInt16BE(2);
      offset = 4;
    } else if (len === 127) {
      if (buf.length < 10) return false;
      const hi = buf.readUInt32BE(2);
      const lo = buf.readUInt32BE(6);
      if (hi & 0x80000000) throw new ProtocolError(1002, '64-bit payload length with the most significant bit set');
      len = hi * 0x100000000 + lo;
      offset = 10;
    }
    if (!isControl) {
      const total = (this.#fragments ? this.#fragmentBytes : 0) + len;
      if (total > this.maxMessageBytes) throw new ProtocolError(1009, `message over ${this.maxMessageBytes} bytes`);
    }

    const maskOffset = offset;
    if (masked) offset += 4;
    if (buf.length < offset + len) return false;

    let payload;
    if (masked) {
      payload = Buffer.allocUnsafe(len);
      for (let i = 0; i < len; i++) payload[i] = buf[offset + i] ^ buf[maskOffset + (i & 3)];
    } else {
      payload = Buffer.from(buf.subarray(offset, offset + len));
    }
    this.#buffer = buf.subarray(offset + len);
    this.#handleFrame(fin, opcode, payload);
    return true;
  }

  #handleFrame(fin, opcode, payload) {
    switch (opcode) {
      case OP.TEXT:
      case OP.BINARY:
        if (fin) {
          this.#deliver(opcode, payload);
        } else {
          this.#fragments = [payload];
          this.#fragmentOpcode = opcode;
          this.#fragmentBytes = payload.length;
        }
        return;
      case OP.CONTINUATION: {
        this.#fragments.push(payload);
        this.#fragmentBytes += payload.length;
        if (!fin) return;
        const parts = this.#fragments;
        const op = this.#fragmentOpcode;
        this.#fragments = null;
        this.#fragmentBytes = 0;
        this.#deliver(op, Buffer.concat(parts));
        return;
      }
      case OP.PING:
        this.emit('ping', payload);
        if (this.autoPong && !this.closeSent) this.#writeFrame(OP.PONG, payload);
        return;
      case OP.PONG:
        this.emit('pong', payload);
        return;
      case OP.CLOSE:
        this.#onCloseFrame(payload);
        return;
      default:
        throw new ProtocolError(1002, 'unexpected opcode');
    }
  }

  #deliver(opcode, data) {
    if (opcode === OP.TEXT) {
      let text;
      try {
        text = UTF8.decode(data);
      } catch {
        throw new ProtocolError(1007, 'invalid UTF-8 in a text message');
      }
      this.emit('message', text);
    } else {
      this.emit('binary', data);
    }
  }

  #onCloseFrame(payload) {
    let code = 1005;
    let reason = '';
    if (payload.length === 1) throw new ProtocolError(1002, 'close frame with a 1-byte payload');
    if (payload.length >= 2) {
      code = payload.readUInt16BE(0);
      if (!isValidCloseCode(code)) throw new ProtocolError(1002, `invalid close code ${code}`);
      try {
        reason = UTF8.decode(payload.subarray(2));
      } catch {
        throw new ProtocolError(1007, 'invalid UTF-8 in the close reason');
      }
    }
    this.closeReceived = true;
    this.closeCode = code;
    this.closeReason = reason;
    this.emit('closeFrame', code, reason);
    if (!this.closeSent) this.#sendClose(code === 1005 ? null : code, '');
    if (this.role === 'server') {
      this.socket.end();
      this.#armCloseTimer(1000);
    } else {
      // RFC 6455 §7.1.1: the server closes TCP first; give it a moment, then drop.
      this.#armCloseTimer(1000);
    }
  }

  #fail(code, reason) {
    if (this.failure || this.closed) return;
    this.failure = { code, reason };
    this.emit('protocolError', { code, reason });
    if (!this.closeSent) this.#sendClose(code, reason.slice(0, 120));
    this.socket.end();
    this.#armCloseTimer(500);
  }

  #onSocketClose() {
    if (this.closed) return;
    this.closed = true;
    clearTimeout(this.#closeTimer);
    const code = this.closeReceived ? this.closeCode : this.failure ? this.failure.code : 1006;
    this.emit('close', {
      code,
      reason: this.closeReceived ? this.closeReason : this.failure ? this.failure.reason : '',
      wasClean: this.closeReceived && this.closeSent && !this.failure,
      closeFrameReceived: this.closeReceived,
      failure: this.failure,
    });
  }
}

/** Answers an HTTP upgrade request. Returns a server-side connection, or null after rejecting it. */
export function acceptUpgrade(req, socket, head, { maxMessageBytes = DEFAULT_MAX_MESSAGE_BYTES, autoPong = true } = {}) {
  const key = req.headers['sec-websocket-key'];
  const upgrade = String(req.headers.upgrade ?? '').toLowerCase();
  const connection = String(req.headers.connection ?? '').toLowerCase().split(',').map((s) => s.trim());
  const keyOk = typeof key === 'string' && /^[A-Za-z0-9+/]{22}==$/.test(key);
  if (req.method !== 'GET' || upgrade !== 'websocket' || !connection.includes('upgrade') || !keyOk) {
    rejectUpgrade(socket, 400, 'Bad Request');
    return null;
  }
  if (req.headers['sec-websocket-version'] !== '13') {
    rejectUpgrade(socket, 426, 'Upgrade Required', ['Sec-WebSocket-Version: 13']);
    return null;
  }
  socket.write(
    ['HTTP/1.1 101 Switching Protocols', 'Upgrade: websocket', 'Connection: Upgrade',
      `Sec-WebSocket-Accept: ${computeAccept(key)}`, '', ''].join('\r\n'),
  );
  return new WebSocketConnection(socket, { role: 'server', head, maxMessageBytes, autoPong });
}

export function rejectUpgrade(socket, status, statusText, extraHeaders = []) {
  if (socket.destroyed) return;
  socket.end([`HTTP/1.1 ${status} ${statusText}`, 'Connection: close', 'Content-Length: 0', ...extraHeaders, '', ''].join('\r\n'));
}

function codedError(code, message, extra = {}) {
  return Object.assign(new Error(message), { code }, extra);
}

export function normalizePin(pin) {
  return String(pin).replace(/[^0-9a-f]/gi, '').toLowerCase();
}

/**
 * Opens a client connection. For wss the certificate is not validated against a CA (TV
 * certificates are self-signed); instead, when `pinSha256` is given, the SHA-256 of the leaf
 * certificate (DER) must match it before the upgrade request is written (trust on first use).
 * Resolves with a WebSocketConnection that has `peerFingerprint` (hex) for wss.
 */
export function connectWebSocket(url, options = {}) {
  const {
    timeoutMs = 5000,
    pinSha256 = null,
    maxMessageBytes = DEFAULT_MAX_MESSAGE_BYTES,
    autoPong = true,
    headers = {},
  } = options;
  return new Promise((resolve, reject) => {
    let u;
    try {
      u = new URL(url);
    } catch (err) {
      reject(err);
      return;
    }
    const secure = u.protocol === 'wss:';
    if (!secure && u.protocol !== 'ws:') {
      reject(codedError('BAD_URL', `unsupported scheme ${u.protocol}`));
      return;
    }
    const host = u.hostname.startsWith('[') ? u.hostname.slice(1, -1) : u.hostname;
    const port = Number(u.port || (secure ? 443 : 80));
    const key = randomBytes(16).toString('base64');
    let socket = null;
    let settled = false;
    let fingerprint = null;

    const finish = (err, conn) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      if (err) {
        socket?.destroy();
        reject(err);
      } else {
        resolve(conn);
      }
    };
    const timer = setTimeout(() => finish(codedError('TIMEOUT', 'WebSocket connect timeout')), timeoutMs);

    const sendRequest = () => {
      const lines = [
        `GET ${u.pathname}${u.search} HTTP/1.1`,
        `Host: ${u.host}`,
        'Upgrade: websocket',
        'Connection: Upgrade',
        `Sec-WebSocket-Key: ${key}`,
        'Sec-WebSocket-Version: 13',
      ];
      for (const [name, value] of Object.entries(headers)) lines.push(`${name}: ${value}`);
      socket.write(`${lines.join('\r\n')}\r\n\r\n`);
    };

    if (secure) {
      socket = tls.connect({ host, port, rejectUnauthorized: false, servername: net.isIP(host) ? undefined : host });
      socket.once('secureConnect', () => {
        const cert = socket.getPeerCertificate(true);
        fingerprint = cert && cert.raw ? sha256Hex(cert.raw) : '';
        if (pinSha256 && fingerprint !== normalizePin(pinSha256)) {
          finish(codedError('PIN_MISMATCH', 'TLS certificate pin mismatch', { fingerprint }));
          return;
        }
        sendRequest();
      });
    } else {
      socket = net.connect({ host, port }, sendRequest);
    }

    let head = Buffer.alloc(0);
    const onData = (chunk) => {
      head = Buffer.concat([head, chunk]);
      const end = head.indexOf('\r\n\r\n');
      if (end === -1) {
        if (head.length > 16384) finish(codedError('BAD_HANDSHAKE', 'handshake response head too large'));
        return;
      }
      socket.off('data', onData);
      const lines = head.subarray(0, end).toString('latin1').split('\r\n');
      const status = /^HTTP\/1\.1 (\d{3})/.exec(lines[0]);
      const responseHeaders = {};
      for (const line of lines.slice(1)) {
        const i = line.indexOf(':');
        if (i > 0) responseHeaders[line.slice(0, i).trim().toLowerCase()] = line.slice(i + 1).trim();
      }
      if (!status || status[1] !== '101') {
        finish(codedError('UPGRADE_REFUSED', `upgrade refused: ${lines[0]}`, { status: status ? Number(status[1]) : 0 }));
        return;
      }
      if (String(responseHeaders.upgrade ?? '').toLowerCase() !== 'websocket') {
        finish(codedError('BAD_HANDSHAKE', 'missing "Upgrade: websocket"'));
        return;
      }
      if (responseHeaders['sec-websocket-accept'] !== computeAccept(key)) {
        finish(codedError('BAD_ACCEPT', 'wrong Sec-WebSocket-Accept'));
        return;
      }
      const conn = new WebSocketConnection(socket, { role: 'client', head: head.subarray(end + 4), maxMessageBytes, autoPong });
      conn.peerFingerprint = fingerprint;
      finish(null, conn);
    };
    socket.on('data', onData);
    socket.once('error', (err) => finish(err));
    socket.once('close', () => finish(codedError('CLOSED', 'connection closed during the handshake')));
  });
}
