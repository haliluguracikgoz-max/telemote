// Starts the Roku mock: ECP over HTTP, an SSDP responder for (unicast) M-SEARCH and an optional
// Wake-on-LAN listener. Used by server.mjs (CLI) and selftest.mjs (in-process).
import dgram from 'node:dgram';
import { MockRoku } from './ecp.mjs';
import { createHttpServer } from './httpServer.mjs';
import { firstExternalIPv4 } from './netutil.mjs';

const SSDP_MULTICAST_GROUP = '239.255.255.250';

function listenTcp(server, port, host) {
  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, () => {
      server.off('error', reject);
      resolve(server.address().port);
    });
  });
}

function bindUdp(socket, port, host) {
  return new Promise((resolve, reject) => {
    socket.once('error', reject);
    socket.bind(port, host, () => {
      socket.off('error', reject);
      resolve(socket.address().port);
    });
  });
}

/**
 * options: host, port (0 = ephemeral), ssdpPort (null/false = off, 0 = ephemeral), ssdpMulticast,
 * wolPort (null/false = off, 0 = ephemeral) and every MockRoku option (profile, mode, ...).
 */
export async function startMockRoku(options = {}) {
  const host = options.host ?? '127.0.0.1';
  const advertiseHost = options.advertiseHost ?? (host === '0.0.0.0' ? null : host);
  const roku = new MockRoku({ ...options, advertiseHost });

  const http = createHttpServer((request) => roku.handle(request), {
    badRequest: () => roku.empty(400, 'Bad Request'),
  });
  const sockets = new Set();
  http.on('connection', (socket) => {
    sockets.add(socket);
    socket.on('close', () => sockets.delete(socket));
  });
  const httpPort = await listenTcp(http, options.port ?? 8060, host);
  roku.httpPort = httpPort;

  let ssdp = null;
  let ssdpPort = null;
  if (options.ssdpPort !== null && options.ssdpPort !== undefined && options.ssdpPort !== false) {
    ssdp = dgram.createSocket({ type: 'udp4', reuseAddr: true });
    ssdp.on('message', (message, rinfo) => {
      const response = roku.ssdpResponse(message, rinfo.address);
      if (response) ssdp.send(response, rinfo.port, rinfo.address);
    });
    ssdp.on('error', (error) => console.error('[roku-mock] SSDP socket error:', error.message));
    try {
      ssdpPort = await bindUdp(ssdp, options.ssdpPort, options.ssdpHost ?? host);
      if (options.ssdpMulticast) {
        try {
          ssdp.addMembership(SSDP_MULTICAST_GROUP);
        } catch (error) {
          console.error(`[roku-mock] could not join ${SSDP_MULTICAST_GROUP}: ${error.message}`);
        }
      }
    } catch (error) {
      console.error(`[roku-mock] SSDP disabled: cannot bind UDP ${options.ssdpPort} (${error.message}). Try --ssdp-port 11900.`);
      ssdp.close();
      ssdp = null;
    }
  }

  let wol = null;
  let wolPort = null;
  if (options.wolPort !== null && options.wolPort !== undefined && options.wolPort !== false) {
    wol = dgram.createSocket({ type: 'udp4', reuseAddr: true });
    wol.on('message', (message, rinfo) => roku.wake(message, rinfo.address));
    wol.on('error', (error) => console.error('[roku-mock] Wake-on-LAN socket error:', error.message));
    try {
      wolPort = await bindUdp(wol, options.wolPort, options.wolHost ?? (host === '127.0.0.1' ? '127.0.0.1' : '0.0.0.0'));
    } catch (error) {
      console.error(`[roku-mock] Wake-on-LAN listener disabled: cannot bind UDP ${options.wolPort} (${error.message}).`);
      wol.close();
      wol = null;
    }
  }

  return {
    roku,
    host,
    httpPort,
    ssdpPort,
    wolPort,
    baseUrl: `http://${host === '0.0.0.0' ? firstExternalIPv4() : host}:${httpPort}`,
    async close() {
      clearTimeout(roku.deepTimer);
      for (const socket of sockets) socket.destroy();
      await new Promise((resolve) => http.close(() => resolve()));
      if (ssdp) await new Promise((resolve) => ssdp.close(() => resolve()));
      if (wol) await new Promise((resolve) => wol.close(() => resolve()));
    },
  };
}
