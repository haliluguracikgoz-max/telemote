// Byte-exact HTTP and UDP clients for tests: they send fixture requests exactly as written and
// return the raw status line, ordered headers and body, so responses can be compared with the
// fixtures byte for byte (Node's http client would add and normalise headers).
import dgram from 'node:dgram';
import net from 'node:net';

/** { method, target, headers: [[name, value]], body } -> request bytes (HTTP/1.1, CRLF). */
export function serializeRequest({ method, target, headers = [], body = Buffer.alloc(0) }) {
  const head = `${method} ${target} HTTP/1.1\r\n` + headers.map(([k, v]) => `${k}: ${v}\r\n`).join('') + '\r\n';
  return Buffer.concat([Buffer.from(head, 'latin1'), Buffer.isBuffer(body) ? body : Buffer.from(body, 'utf8')]);
}

function parseResponse(buf) {
  const end = buf.indexOf('\r\n\r\n');
  if (end === -1) return null;
  const lines = buf.subarray(0, end).toString('latin1').split('\r\n');
  const m = /^HTTP\/1\.[01] (\d{3}) ?(.*)$/.exec(lines[0]);
  if (!m) throw new Error(`malformed status line: ${JSON.stringify(lines[0])}`);
  const headers = lines.slice(1).map((line) => {
    const colon = line.indexOf(':');
    return [line.slice(0, colon), line.slice(colon + 1).replace(/^ /, '')];
  });
  const lengthHeader = headers.find(([k]) => k.toLowerCase() === 'content-length');
  const length = lengthHeader ? Number(lengthHeader[1]) : null;
  const bodyStart = end + 4;
  if (length !== null && buf.length < bodyStart + length) return null;
  return {
    status: Number(m[1]),
    reason: m[2],
    headers,
    body: buf.subarray(bodyStart, length === null ? buf.length : bodyStart + length),
    complete: length !== null,
  };
}

/**
 * Sends raw request bytes and resolves { status, reason, headers, body } or { closed: true } when
 * the server closes the connection without answering. Rejects on timeout or socket error.
 */
export function rawHttp({ host = '127.0.0.1', port, bytes, timeoutMs = 3000 }) {
  return new Promise((resolve, reject) => {
    const socket = net.connect({ host, port });
    let buffer = Buffer.alloc(0);
    let settled = false;
    const finish = (fn, value) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      socket.destroy();
      fn(value);
    };
    const timer = setTimeout(() => finish(reject, new Error(`timeout after ${timeoutMs} ms`)), timeoutMs);
    socket.on('connect', () => socket.write(bytes));
    socket.on('data', (chunk) => {
      buffer = Buffer.concat([buffer, chunk]);
      try {
        const parsed = parseResponse(buffer);
        if (parsed && parsed.complete) finish(resolve, parsed);
      } catch (error) {
        finish(reject, error);
      }
    });
    socket.on('end', () => {
      if (buffer.length === 0) return finish(resolve, { closed: true });
      try {
        const parsed = parseResponse(buffer);
        if (parsed) finish(resolve, parsed);
        else finish(reject, new Error('connection closed mid-response'));
      } catch (error) {
        finish(reject, error);
      }
    });
    socket.on('close', () => {
      if (!settled && buffer.length === 0) finish(resolve, { closed: true });
    });
    socket.on('error', (error) => {
      if (error.code === 'ECONNRESET' && buffer.length === 0) finish(resolve, { closed: true });
      else finish(reject, error);
    });
  });
}

/** Sends several requests on one connection in a single write and collects the answers in order. */
export function rawHttpPipelined({ host = '127.0.0.1', port, requests, timeoutMs = 3000 }) {
  return new Promise((resolve, reject) => {
    const socket = net.connect({ host, port });
    let buffer = Buffer.alloc(0);
    const responses = [];
    const timer = setTimeout(() => {
      socket.destroy();
      reject(new Error(`timeout after ${timeoutMs} ms (${responses.length}/${requests.length} answers)`));
    }, timeoutMs);
    socket.on('connect', () => socket.write(Buffer.concat(requests)));
    socket.on('data', (chunk) => {
      buffer = Buffer.concat([buffer, chunk]);
      for (;;) {
        const parsed = parseResponse(buffer);
        if (!parsed || !parsed.complete) break;
        responses.push(parsed);
        const consumed = buffer.indexOf('\r\n\r\n') + 4 + parsed.body.length;
        buffer = buffer.subarray(consumed);
      }
      if (responses.length === requests.length) {
        clearTimeout(timer);
        socket.destroy();
        resolve(responses);
      }
    });
    socket.on('error', (error) => {
      clearTimeout(timer);
      reject(error);
    });
  });
}

/** Sends one datagram and resolves the first answer (Buffer) or null after `waitMs`. */
export function udpExchange({ host = '127.0.0.1', port, datagram, waitMs = 500 }) {
  return new Promise((resolve, reject) => {
    const socket = dgram.createSocket('udp4');
    const timer = setTimeout(() => {
      socket.close();
      resolve(null);
    }, waitMs);
    socket.on('message', (message) => {
      clearTimeout(timer);
      socket.close();
      resolve(message);
    });
    socket.on('error', (error) => {
      clearTimeout(timer);
      socket.close();
      reject(error);
    });
    socket.send(datagram, port, host);
  });
}

/** Sends one datagram without waiting for an answer (Wake-on-LAN). */
export function udpSend({ host = '127.0.0.1', port, datagram }) {
  return new Promise((resolve, reject) => {
    const socket = dgram.createSocket('udp4');
    socket.send(datagram, port, host, (error) => {
      socket.close();
      if (error) reject(error);
      else resolve();
    });
  });
}
