import { asc } from 'drizzle-orm';
import { describe, expect, it } from 'vitest';

import { analyticsEvents } from '../src/db/schema';
import { loggerOptions } from '../src/lib/log';
import { isoSeconds } from '../src/lib/time';
import { runMaintenance } from '../src/services/maintenance';
import {
  ANALYTICS_EVENT_RETENTION_DAYS,
  keyNamesIdentifier,
  MAX_EVENTS_PER_REQUEST,
  valueLooksLikeIdentifier,
} from '../src/services/telemetry';
import { bearer, login, useTestEnv, type TestEnv } from './helpers';

const IP = '203.0.113.10';
const CLIENT = {
  platform: 'ios',
  appVersion: '0.1.0',
  build: '3',
  osVersion: '26.1',
  locale: 'tr-TR',
  environment: 'beta',
};
/** login() leaves the clock at 10:01:01Z. */
const AT = '2026-12-13T10:01:00Z';

const event = (overrides: Record<string, unknown> = {}) => ({
  name: 'remote_opened',
  at: AT,
  properties: { brand: 'samsung' },
  ...overrides,
});

function postEvents(t: TestEnv, accessToken: string | null, payload: unknown) {
  return t.app.inject({
    method: 'POST',
    url: '/v1/events',
    payload: JSON.stringify(payload),
    headers: {
      'content-type': 'application/json',
      ...(accessToken === null ? {} : bearer(accessToken)),
    },
    remoteAddress: IP,
  });
}

const storedEvents = (t: TestEnv) =>
  t.db.select().from(analyticsEvents).orderBy(asc(analyticsEvents.id));

describe('POST /v1/events', () => {
  const env = useTestEnv();

  it('stores valid events with the app build and nothing that identifies the user', async () => {
    const t = env();
    const session = await login(t, 'events@example.com');
    const res = await postEvents(t, session.accessToken, {
      client: CLIENT,
      events: [
        event(),
        event({
          name: 'pairing_succeeded',
          at: '2026-12-13T10:00:30.250Z',
          properties: { brand: 'lg', duration_ms: 2350, success: true, firmware: 'T-KTM2DEUC-1450.5' },
        }),
      ],
    });
    expect(res.statusCode, res.body).toBe(202);
    expect(res.json()).toEqual({ accepted: 2, rejected: 0 });

    const rows = await storedEvents(t);
    expect(rows).toEqual([
      {
        id: expect.any(Number),
        name: 'remote_opened',
        occurredAt: new Date(AT),
        receivedAt: new Date('2026-12-13T10:01:01Z'),
        platform: 'ios',
        appVersion: '0.1.0',
        build: '3',
        osVersion: '26.1',
        locale: 'tr',
        environment: 'beta',
        properties: { brand: 'samsung' },
      },
      expect.objectContaining({
        name: 'pairing_succeeded',
        occurredAt: new Date('2026-12-13T10:00:30.250Z'),
        properties: { brand: 'lg', duration_ms: 2350, success: true, firmware: 'T-KTM2DEUC-1450.5' },
      }),
    ]);
    const stored = JSON.stringify(rows);
    for (const secret of [session.user.id, 'events@example.com', IP]) {
      expect(stored).not.toContain(secret);
    }
  });

  it('needs only the platform and app version from the client', async () => {
    const t = env();
    const session = await login(t);
    const res = await postEvents(t, session.accessToken, {
      client: { platform: 'android', appVersion: '1', locale: 'de-DE', build: null },
      events: [event({ properties: undefined }), event({ properties: null })],
    });
    expect(res.json()).toEqual({ accepted: 2, rejected: 0 });
    for (const row of await storedEvents(t)) {
      expect(row).toMatchObject({
        platform: 'android',
        appVersion: '1',
        build: null,
        osVersion: null,
        locale: null,
        environment: null,
        properties: {},
      });
    }
  });

  it('reads times with fractional seconds or an offset', async () => {
    const t = env();
    const session = await login(t);
    await postEvents(t, session.accessToken, {
      client: CLIENT,
      events: [event({ at: '2026-12-13T13:00:30+03:00' }), event({ at: '2026-12-13T10:00:30.123456Z' })],
    });
    expect((await storedEvents(t)).map((r) => r.occurredAt.toISOString())).toEqual([
      '2026-12-13T10:00:30.000Z',
      '2026-12-13T10:00:30.123Z',
    ]);
  });

  it.each([
    ['a body that is not an object', []],
    ['no client', { events: [event()] }],
    ['no events', { client: CLIENT }],
    ['events that are not a list', { client: CLIENT, events: event() }],
    ['an empty list', { client: CLIENT, events: [] }],
    ['more than 100 events', { client: CLIENT, events: Array.from({ length: 101 }, () => event()) }],
    ['an unknown platform', { client: { ...CLIENT, platform: 'web' }, events: [event()] }],
    ['a malformed app version', { client: { ...CLIENT, appVersion: 'v1.0' }, events: [event()] }],
    ['a malformed build', { client: { ...CLIENT, build: '3 (beta)' }, events: [event()] }],
    ['a malformed OS version', { client: { ...CLIENT, osVersion: 'iOS 26.1' }, events: [event()] }],
    ['an unknown environment', { client: { ...CLIENT, environment: 'staging' }, events: [event()] }],
  ])('answers 400 for %s and stores nothing', async (_label, payload) => {
    const t = env();
    const session = await login(t);
    const res = await postEvents(t, session.accessToken, payload);
    expect(res.statusCode).toBe(400);
    expect(res.json().error.code).toBe('invalid_request');
    expect(await storedEvents(t)).toHaveLength(0);
  });

  it('refuses invalid events one by one and stores the others', async () => {
    const t = env();
    const session = await login(t);
    const props = (properties: unknown) => event({ properties });
    const refused = [
      // name
      'remote_opened',
      null,
      ['remote_opened'],
      event({ name: undefined }),
      event({ name: 5 }),
      event({ name: 'RemoteOpened' }),
      event({ name: '1st_launch' }),
      event({ name: `a${'b'.repeat(64)}` }),
      // time
      event({ at: undefined }),
      event({ at: 1797156030 }),
      event({ at: '2026-12-13' }),
      event({ at: '13/12/2026 10:00' }),
      event({ at: '2026-12-13T10:00:00' }),
      event({ at: '2026-11-13T10:01:00Z' }), // 30 days and 1 s before the server clock
      event({ at: '2026-12-14T10:01:02Z' }), // a day and 1 s after it
      // properties
      props(['samsung']),
      props('samsung'),
      props(Object.fromEntries(Array.from({ length: 21 }, (_, i) => [`p${i}`, i]))),
      props({ Brand: 'samsung' }),
      props({ [`k${'x'.repeat(40)}`]: 1 }),
      props({ brand: { name: 'samsung' } }),
      props({ brands: ['samsung'] }),
      props({ brand: null }),
      props({ room: 'Living Room' }),
      props({ result: 'http://x' }),
      props({ brand: 's'.repeat(65) }),
      props({ brand: '' }),
      // identifiers
      props({ ip: 'x' }),
      props({ tv_ip: 'x' }),
      props({ mac_address: 'x' }),
      props({ wifi_ssid: 'x' }),
      props({ device_name: 'x' }),
      props({ tv_id: 'x' }),
      props({ user_id: 'x' }),
      props({ email: 'x' }),
      props({ target: '192.168.1.20' }),
      props({ target: 'aa-bb-cc-dd-ee-ff' }),
      props({ target: 'aabb.ccdd.eeff' }),
      props({ target: 'AABBCCDDEEFF' }),
      props({ target: '3F2504E0-4F89-11D3-9A0C-0305E82C3301' }),
      props({ target: '123456789012' }),
    ];
    const res = await postEvents(t, session.accessToken, {
      client: CLIENT,
      events: [...refused, event({ name: 'kept' })],
    });
    expect(res.statusCode).toBe(202);
    expect(res.json()).toEqual({ accepted: 1, rejected: refused.length });
    expect((await storedEvents(t)).map((r) => r.name)).toEqual(['kept']);
  });

  it.each(['brand', 'screen', 'duration_ms', 'app_name', 'model_year', 'error_kind', 'skip_count', 'zip_code_free'])(
    'accepts the property key %s',
    (key) => expect(keyNamesIdentifier(key)).toBe(false),
  );

  it.each(['ip', 'tv_ip', 'mac', 'wifi_ssid', 'email_address', 'device_name', 'tv_id', 'user_id', 'network_name', 'serial_number', 'latitude'])(
    'refuses the property key %s',
    (key) => expect(keyNamesIdentifier(key)).toBe(true),
  );

  it.each(['samsung', '1.2.3', '2026', 'FRA', 'tr-TR', 'deadbeef', '12345678901', 'T-KTM2DEUC-1450.5'])(
    'accepts the property value %s',
    (value) => expect(valueLooksLikeIdentifier(value)).toBe(false),
  );

  it.each(['10.0.0.7', '1.2.3.4', 'aa-bb-cc-dd-ee-ff', 'aabb.ccdd.eeff', 'aabbccddeeff', '3f2504e0-4f89-11d3-9a0c-0305e82c3301', '123456789012'])(
    'refuses the property value %s',
    (value) => expect(valueLooksLikeIdentifier(value)).toBe(true),
  );

  it('requires a signed-in app, before reading the body', async () => {
    const t = env();
    const session = await login(t);
    const valid = { client: CLIENT, events: [event()] };
    expect((await postEvents(t, null, valid)).statusCode).toBe(401);
    expect((await postEvents(t, 'not-a-token-but-long-enough', valid)).statusCode).toBe(401);
    // A body over the limit answers 401, not 413: the server never read it.
    const huge = { client: CLIENT, events: [event({ name: 'x'.repeat(300 * 1024) })] };
    const res = await postEvents(t, null, huge);
    expect(res.statusCode).toBe(401);
    expect(res.json().error.code).toBe('unauthorized');

    await t.app.inject({ method: 'POST', url: '/v1/auth/logout', headers: bearer(session.accessToken) });
    expect((await postEvents(t, session.accessToken, valid)).statusCode).toBe(401);
    expect(await storedEvents(t)).toHaveLength(0);
  });

  it('takes 100 events with 20 properties each, and answers 413 above 256 KiB', async () => {
    const t = env();
    const session = await login(t);
    const properties = Object.fromEntries(
      Array.from({ length: 20 }, (_, i) => [`p${String(i).padStart(2, '0')}_${'k'.repeat(36)}`, 'v'.repeat(64)]),
    );
    const full = Array.from({ length: MAX_EVENTS_PER_REQUEST }, (_, i) =>
      event({ name: `e${String(i).padStart(3, '0')}_${'n'.repeat(59)}`, properties }),
    );
    const body = { client: CLIENT, events: full };
    expect(JSON.stringify(body).length).toBeGreaterThan(200 * 1024);
    const res = await postEvents(t, session.accessToken, body);
    expect(res.statusCode, res.body).toBe(202);
    expect(res.json()).toEqual({ accepted: 100, rejected: 0 });

    const tooBig = await postEvents(t, session.accessToken, {
      client: CLIENT,
      events: [event({ name: 'x'.repeat(260 * 1024) })],
    });
    expect(tooBig.statusCode).toBe(413);
    expect(tooBig.json().error.code).toBe('invalid_request');
  });

  it('allows 30 batches per IP in 10 minutes', async () => {
    const t = env();
    const session = await login(t);
    const batch = { client: CLIENT, events: [event()] };
    for (let i = 0; i < 30; i++) {
      expect((await postEvents(t, session.accessToken, batch)).statusCode).toBe(202);
    }
    const limited = await postEvents(t, session.accessToken, batch);
    expect(limited.statusCode).toBe(429);
    expect(limited.json().error.code).toBe('rate_limited');
    expect(limited.json().error.details.retryAfterSeconds).toBeGreaterThan(0);
    expect(await storedEvents(t)).toHaveLength(30);
  });

  it('are deleted by maintenance a year after they arrived', async () => {
    const t = env();
    const first = await login(t, 'first@example.com');
    await postEvents(t, first.accessToken, { client: CLIENT, events: [event({ name: 'old' })] });
    t.clock.advanceDays(ANALYTICS_EVENT_RETENTION_DAYS - 1);
    const second = await login(t, 'second@example.com');
    const at = isoSeconds(t.clock.now());
    await postEvents(t, second.accessToken, { client: CLIENT, events: [event({ name: 'new', at })] });
    t.clock.advanceDays(2);

    expect((await runMaintenance(t.ctx)).analyticsEvents).toBe(1);
    expect((await storedEvents(t)).map((r) => r.name)).toEqual(['new']);
  });
});

describe('analytics event logs', () => {
  const lines: string[] = [];
  const stream = { write: (line: string) => void lines.push(line) };
  const env = useTestEnv({ logger: { ...(loggerOptions('trace') as object), stream } });

  it('count refused events by reason, without the user or any content', async () => {
    const t = env();
    const session = await login(t, 'private.events@example.com');
    lines.length = 0;
    await postEvents(t, session.accessToken, {
      client: CLIENT,
      events: [
        event(),
        event({ properties: { target: '192.168.1.20' } }),
        event({ properties: { device_name: 'LivingRoom' } }),
        event({ at: '2020-01-01T00:00:00Z' }),
      ],
    });

    const output = lines.join('\n');
    for (const secret of [session.user.id, 'private.events@example.com', session.accessToken, IP, '192.168.1.20', 'LivingRoom', 'samsung']) {
      expect(output).not.toContain(secret);
    }
    const records = lines.map((line) => JSON.parse(line) as Record<string, unknown>);
    expect(records.find((r) => r.msg === 'analytics events rejected')).toMatchObject({
      accepted: 1,
      rejected: 3,
      reasons: { identifier: 2, time: 1 },
    });
  });
});
