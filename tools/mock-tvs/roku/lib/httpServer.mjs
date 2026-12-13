// Minimal HTTP/1.1 server on node:net. Node's http module adds Date, Connection and Keep-Alive
// headers; real Roku responses carry only the headers listed in the fixtures, so the mock writes
// responses byte for byte itself. Supports keep-alive and pipelined requests (answered in order).
import net from 'node:net';

const MAX_HEADER_BYTES = 16 * 1024;
const MAX_BODY_BYTES = 64 * 1024;

function findHeaderEnd(buf) {
  const crlf = buf.indexOf('\r\n\r\n');
  const lf = buf.indexOf('\n\n');
  if (crlf === -1 && lf === -1) return null;
  if (crlf !== -1 && (lf === -1 || crlf <= lf)) return { index: crlf, length: 4 };
  return { index: lf, length: 2 };
}

/** Parses one request from `buf`: null when incomplete, { error } when malformed. */
export function parseRequest(buf) {
  const end = findHeaderEnd(buf);
  if (!end) return buf.length > MAX_HEADER_BYTES ? { error: 'header section too large' } : null;
  if (end.index > MAX_HEADER_BYTES) return { error: 'header section too large' };
  const lines = buf.subarray(0, end.index).toString('latin1').split(/\r?\n/);
  const match = /^([A-Z]+) (\S+) HTTP\/(1\.[01])$/.exec(lines.shift() ?? '');
  if (!match) return { error: 'malformed request line' };
  const headers = [];
  for (const line of lines) {
    const colon = line.indexOf(':');
    if (colon <= 0) return { error: 'malformed header line' };
    headers.push([line.slice(0, colon).trim(), line.slice(colon + 1).trim()]);
  }
  const get = (name) => headers.find(([key]) => key.toLowerCase() === name)?.[1];
  if (get('transfer-encoding') !== undefined) return { error: 'chunked request bodies are not supported' };
  let bodyLength = 0;
  const contentLength = get('content-length');
  if (contentLength !== undefined) {
    if (!/^\d+$/.test(contentLength)) return { error: 'bad Content-Length' };
    bodyLength = Number(contentLength);
    if (bodyLength > MAX_BODY_BYTES) return { error: 'request body too large' };
  }
  const total = end.index + end.length + bodyLength;
  if (buf.length < total) return null;
  const version = match[3];
  const connection = (get('connection') ?? '').toLowerCase().split(',').map((s) => s.trim());
  return {
    consumed: total,
    request: {
      method: match[1],
      target: match[2],
      version,
      headers,
      get,
      body: buf.subarray(end.index + end.length, total),
      keepAlive: version === '1.1' ? !connection.includes('close') : connection.includes('keep-alive'),
    },
  };
}

/** Serialises { status, reason, headers: [[name, value]], body } to wire bytes. */
export function serializeResponse({ status, reason, headers, body }) {
  const head = `HTTP/1.1 ${status} ${reason}\r\n` + headers.map(([k, v]) => `${k}: ${v}\r\n`).join('') + '\r\n';
  return Buffer.concat([Buffer.from(head, 'latin1'), body ?? Buffer.alloc(0)]);
}

/**
 * `handler(request)` returns a response object, or { drop: true } to close the connection without
 * answering (used to simulate a TV whose network is asleep).
 */
export function createHttpServer(handler, { idleTimeoutMs = 30_000, badRequest } = {}) {
  return net.createServer((socket) => {
    let buffer = Buffer.alloc(0);
    let busy = false;
    let closed = false;
    socket.setNoDelay(true);
    socket.setTimeout(idleTimeoutMs, () => socket.destroy());
    socket.on('error', () => {});
    socket.on('close', () => {
      closed = true;
    });

    const pump = async () => {
      if (busy) return;
      busy = true;
      try {
        while (!closed) {
          const parsed = parseRequest(buffer);
          if (parsed === null) break;
          if (parsed.error) {
            if (badRequest) socket.write(serializeResponse(badRequest(parsed.error)));
            socket.end();
            closed = true;
            break;
          }
          buffer = buffer.subarray(parsed.consumed);
          const request = parsed.request;
          request.remoteAddress = socket.remoteAddress;
          request.localAddress = socket.localAddress;
          request.localPort = socket.localPort;
          let response;
          try {
            response = await handler(request);
          } catch (error) {
            response = { status: 500, reason: 'Internal Server Error', headers: [['Content-Length', '0']] };
            console.error('[roku-mock] handler error:', error);
          }
          if (closed) break;
          if (response.drop) {
            socket.destroy();
            closed = true;
            break;
          }
          socket.write(serializeResponse(response));
          if (!request.keepAlive) {
            socket.end();
            closed = true;
            break;
          }
        }
      } finally {
        busy = false;
      }
    };

    socket.on('data', (chunk) => {
      buffer = Buffer.concat([buffer, chunk]);
      if (buffer.length > MAX_HEADER_BYTES + MAX_BODY_BYTES + 1024) {
        socket.destroy();
        closed = true;
        return;
      }
      pump();
    });
  });
}
