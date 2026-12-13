import { asc } from 'drizzle-orm';
import { describe, expect, it } from 'vitest';

import { diagnosticReports } from '../src/db/schema';
import { loggerOptions } from '../src/lib/log';
import { runMaintenance } from '../src/services/maintenance';
import {
  DIAGNOSTIC_MAX_DEPTH,
  DIAGNOSTIC_REPORT_RETENTION_DAYS,
  sanitizeDiagnosticPayload,
} from '../src/services/telemetry';
import { bearer, login, useTestEnv, type TestEnv } from './helpers';

const IP = '203.0.113.10';
const CLIENT = { platform: 'ios', appVersion: '0.1.0', build: '3', osVersion: '26.1', environment: 'beta' };

/** A MetricKit diagnostic payload (MXDiagnosticPayload.jsonRepresentation()) with one crash. */
function crashPayload(extraMetaData: Record<string, unknown> = {}) {
  return {
    timeStampBegin: '2026-12-12 10:00:00 +0000',
    timeStampEnd: '2026-12-13 10:00:00 +0000',
    crashDiagnostics: [
      {
        version: '1.0.0',
        callStackTree: {
          callStackPerThread: true,
          callStacks: [
            {
              threadAttributed: true,
              callStackRootFrames: [
                {
                  binaryUUID: '70B89F27-1634-3580-A695-57CDB41D7743',
                  offsetIntoBinaryTextSegment: 123456,
                  sampleCount: 1,
                  binaryName: 'Telemote',
                  address: 4295000000,
                  subFrames: [
                    {
                      binaryUUID: 'A1B2C3D4-E5F6-4788-9ABC-DEF012345678',
                      offsetIntoBinaryTextSegment: 1000,
                      sampleCount: 1,
                      binaryName: 'SwiftUI',
                      address: 6000000000,
                    },
                  ],
                },
              ],
            },
          ],
        },
        diagnosticMetaData: {
          appBuildVersion: '3',
          appVersion: '0.1.0',
          bundleIdentifier: 'app.telemote',
          deviceType: 'iPhone17,1',
          osVersion: 'iPhone OS 26.1 (23B85)',
          platformArchitecture: 'arm64e',
          regionFormat: 'TR',
          exceptionType: 1,
          exceptionCode: 0,
          signal: 11,
          terminationReason: 'Namespace SIGNAL, Code 11 Segmentation fault: 11',
          virtualMemoryRegionInfo:
            '0 is not in any region. REGION TYPE START - END [ VSIZE] __TEXT 104904000-104ad0000 [ 1840K] r-x/r-x SM=COW',
          ...extraMetaData,
        },
      },
    ],
  };
}

function postDiagnostics(t: TestEnv, accessToken: string | null, payload: unknown) {
  return t.app.inject({
    method: 'POST',
    url: '/v1/diagnostics',
    payload: JSON.stringify(payload),
    headers: {
      'content-type': 'application/json',
      ...(accessToken === null ? {} : bearer(accessToken)),
    },
    remoteAddress: IP,
  });
}

const storedReports = (t: TestEnv) =>
  t.db.select().from(diagnosticReports).orderBy(asc(diagnosticReports.id));

describe('POST /v1/diagnostics', () => {
  const env = useTestEnv();

  it('stores a MetricKit payload as sent, with the app build and nothing that identifies the user', async () => {
    const t = env();
    const session = await login(t, 'crash@example.com');
    const res = await postDiagnostics(t, session.accessToken, {
      client: CLIENT,
      kind: 'metrickit_diagnostic',
      payload: crashPayload(),
    });
    expect(res.statusCode, res.body).toBe(204);
    expect(res.body).toBe('');

    expect(await storedReports(t)).toEqual([
      {
        id: expect.any(Number),
        kind: 'metrickit_diagnostic',
        receivedAt: new Date('2026-12-13T10:01:01Z'),
        platform: 'ios',
        appVersion: '0.1.0',
        build: '3',
        osVersion: '26.1',
        environment: 'beta',
        payload: crashPayload(),
      },
    ]);
    const stored = JSON.stringify(await storedReports(t));
    for (const secret of [session.user.id, 'crash@example.com', IP]) {
      expect(stored).not.toContain(secret);
    }
  });

  it('stores daily metrics too', async () => {
    const t = env();
    const session = await login(t);
    const metrics = {
      timeStampBegin: '2026-12-12 00:00:00 +0000',
      metaData: { appBuildVersion: '3', deviceType: 'iPhone17,1', osVersion: 'iPhone OS 26.1 (23B85)' },
      applicationLaunchMetrics: { histogrammedTimeToFirstDrawKey: { histogramNumBuckets: 1 } },
    };
    const res = await postDiagnostics(t, session.accessToken, {
      client: { platform: 'ios', appVersion: '0.1.0' },
      kind: 'metrickit_metric',
      payload: metrics,
    });
    expect(res.statusCode, res.body).toBe(204);
    expect(await storedReports(t)).toEqual([
      expect.objectContaining({ kind: 'metrickit_metric', build: null, osVersion: null, environment: null, payload: metrics }),
    ]);
  });

  it('masks email, IP and MAC addresses and tokens in keys and values', async () => {
    const t = env();
    const session = await login(t);
    const reason = {
      composedMessage:
        'Cannot connect to 192.168.1.20 (aa:bb:cc:dd:ee:ff, fe80::1c2d:3e4f:5a6b:7c8d) for user@example.com',
      arguments: [
        '10.0.0.7',
        'AA-BB-CC-DD-EE-FF',
        'aabb.ccdd.eeff',
        '::ffff:192.168.1.1',
        '2001:db8::8a2e:370:7334',
        'eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.abc-def_123',
      ],
      'owner@example.com': true,
    };
    const res = await postDiagnostics(t, session.accessToken, {
      client: CLIENT,
      kind: 'metrickit_diagnostic',
      payload: crashPayload({ objectiveCexceptionReason: reason }),
    });
    expect(res.statusCode, res.body).toBe(204);
    const [report] = await storedReports(t);
    expect(report?.payload).toEqual(
      crashPayload({
        objectiveCexceptionReason: {
          composedMessage: 'Cannot connect to [ip] ([mac], [ip]) for [email]',
          arguments: ['[ip]', '[mac]', '[mac]', '::ffff:[ip]', '[ip]', '[token]'],
          '[email]': true,
        },
      }),
    );
  });

  it.each([
    ['times', '2026-12-12 10:00:00 +0000', '10:00:00'],
    ['versions', '1.2.3.4.5', 'iPhone OS 26.1 (23B85)'],
    ['symbols', 'std::bad_alloc', 'Swift::Array'],
    ['binary UUIDs', '70B89F27-1634-3580-A695-57CDB41D7743', 'a1b2c3d4e5f6'],
    ['memory ranges', '104904000-104ad0000', '0x0000000102a3c000'],
  ])('keeps %s', (_label, first, second) => {
    const input = { first, second, list: [first, second] };
    expect(sanitizeDiagnosticPayload(input)).toEqual({ payload: input, masked: 0, truncated: 0 });
  });

  it('makes NUL characters and unpaired surrogates storable', async () => {
    const t = env();
    const session = await login(t);
    const res = await postDiagnostics(t, session.accessToken, {
      client: CLIENT,
      kind: 'metrickit_diagnostic',
      payload: { message: 'a\u0000b\ud800c', 'k\u0000ey': 1, emoji: 'ok 😀' },
    });
    expect(res.statusCode, res.body).toBe(204);
    const [report] = await storedReports(t);
    expect(report?.payload).toEqual({ message: 'ab�c', key: 1, emoji: 'ok 😀' });
  });

  it('replaces containers nested deeper than the limit with "[truncated]"', async () => {
    const t = env();
    const session = await login(t);
    // A frame chain like a stack overflow's: two levels per frame.
    const root: Record<string, unknown> = { binaryName: 'Telemote' };
    let frame = root;
    for (let i = 0; i < 700; i++) {
      const next: Record<string, unknown> = { binaryName: 'Telemote', offsetIntoBinaryTextSegment: i };
      frame.subFrames = [next];
      frame = next;
    }
    const res = await postDiagnostics(t, session.accessToken, {
      client: CLIENT,
      kind: 'metrickit_diagnostic',
      payload: { callStackRootFrames: [root] },
    });
    expect(res.statusCode, res.body).toBe(204);

    const [report] = await storedReports(t);
    let depth = 1;
    let node: unknown = report?.payload;
    while (typeof node === 'object' && node !== null) {
      node = Array.isArray(node) ? node[0] : (node as Record<string, unknown>).callStackRootFrames ?? (node as Record<string, unknown>).subFrames;
      depth += 1;
    }
    expect(node).toBe('[truncated]');
    // The deepest container kept is at the limit; the next one became the marker.
    expect(depth).toBe(DIAGNOSTIC_MAX_DEPTH + 1);
  });

  it.each([
    ['a body that is not an object', []],
    ['no client', { kind: 'metrickit_diagnostic', payload: crashPayload() }],
    ['an unknown platform', { client: { ...CLIENT, platform: 'macos' }, kind: 'metrickit_diagnostic', payload: crashPayload() }],
    ['no kind', { client: CLIENT, payload: crashPayload() }],
    ['an unknown kind', { client: CLIENT, kind: 'crash', payload: crashPayload() }],
    ['no payload', { client: CLIENT, kind: 'metrickit_diagnostic' }],
    ['a list as payload', { client: CLIENT, kind: 'metrickit_diagnostic', payload: [crashPayload()] }],
    ['text as payload', { client: CLIENT, kind: 'metrickit_diagnostic', payload: 'crash' }],
    ['an empty payload', { client: CLIENT, kind: 'metrickit_diagnostic', payload: {} }],
  ])('answers 400 for %s and stores nothing', async (_label, payload) => {
    const t = env();
    const session = await login(t);
    const res = await postDiagnostics(t, session.accessToken, payload);
    expect(res.statusCode).toBe(400);
    expect(res.json().error.code).toBe('invalid_request');
    expect(await storedReports(t)).toHaveLength(0);
  });

  it('requires a signed-in app, before reading the body', async () => {
    const t = env();
    const session = await login(t);
    const valid = { client: CLIENT, kind: 'metrickit_diagnostic', payload: crashPayload() };
    expect((await postDiagnostics(t, null, valid)).statusCode).toBe(401);
    const huge = { ...valid, payload: { blob: 'x'.repeat(1536 * 1024) } };
    expect((await postDiagnostics(t, null, huge)).statusCode).toBe(401);
    await t.app.inject({ method: 'POST', url: '/v1/auth/logout', headers: bearer(session.accessToken) });
    expect((await postDiagnostics(t, session.accessToken, valid)).statusCode).toBe(401);
    expect(await storedReports(t)).toHaveLength(0);
  });

  it('takes payloads up to 1 MiB and answers 413 above', async () => {
    const t = env();
    const session = await login(t);
    const big = { client: CLIENT, kind: 'metrickit_diagnostic', payload: { blob: 'x'.repeat(1000 * 1024) } };
    expect((await postDiagnostics(t, session.accessToken, big)).statusCode).toBe(204);
    const tooBig = { ...big, payload: { blob: 'x'.repeat(1025 * 1024) } };
    const res = await postDiagnostics(t, session.accessToken, tooBig);
    expect(res.statusCode).toBe(413);
    expect(res.json().error.code).toBe('invalid_request');
  });

  it('allows 20 payloads per IP an hour', async () => {
    const t = env();
    const session = await login(t);
    const valid = { client: CLIENT, kind: 'metrickit_metric', payload: { timeStampBegin: 'x' } };
    for (let i = 0; i < 20; i++) {
      expect((await postDiagnostics(t, session.accessToken, valid)).statusCode).toBe(204);
    }
    const limited = await postDiagnostics(t, session.accessToken, valid);
    expect(limited.statusCode).toBe(429);
    expect(limited.json().error.details.retryAfterSeconds).toBeGreaterThan(0);
  });

  it('are deleted by maintenance 90 days after they arrived', async () => {
    const t = env();
    const first = await login(t, 'first@example.com');
    const report = (name: string) => ({ client: CLIENT, kind: 'metrickit_metric', payload: { name } });
    await postDiagnostics(t, first.accessToken, report('old'));
    t.clock.advanceDays(DIAGNOSTIC_REPORT_RETENTION_DAYS - 1);
    const second = await login(t, 'second@example.com');
    await postDiagnostics(t, second.accessToken, report('new'));
    t.clock.advanceDays(2);

    expect((await runMaintenance(t.ctx)).diagnosticReports).toBe(1);
    expect((await storedReports(t)).map((r) => r.payload)).toEqual([{ name: 'new' }]);
  });
});

describe('diagnostics logs', () => {
  const lines: string[] = [];
  const stream = { write: (line: string) => void lines.push(line) };
  const env = useTestEnv({ logger: { ...(loggerOptions('trace') as object), stream } });

  it('carry the kind and counts only, never the user or the payload', async () => {
    const t = env();
    const session = await login(t, 'private.crash@example.com');
    lines.length = 0;
    await postDiagnostics(t, session.accessToken, {
      client: CLIENT,
      kind: 'metrickit_diagnostic',
      payload: crashPayload({ objectiveCexceptionReason: { composedMessage: 'no route to 192.168.1.20' } }),
    });

    const output = lines.join('\n');
    for (const secret of [session.user.id, 'private.crash@example.com', session.accessToken, IP, '192.168.1.20', 'Segmentation fault']) {
      expect(output).not.toContain(secret);
    }
    const records = lines.map((line) => JSON.parse(line) as Record<string, unknown>);
    expect(records.find((r) => r.msg === 'diagnostics stored')).toMatchObject({
      kind: 'metrickit_diagnostic',
      masked: 1,
      truncated: 0,
    });
  });
});
