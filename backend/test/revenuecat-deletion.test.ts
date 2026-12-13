import { describe, expect, it } from 'vitest';

import { revenuecatDeletions, users } from '../src/db/schema';
import { loggerOptions } from '../src/lib/log';
import {
  RevenueCatCustomers,
  RevenueCatDeletions,
  retryDelaySeconds,
} from '../src/services/revenuecat-deletions';
import { FakeRevenueCat } from './revenuecat-fake';
import {
  bearer,
  confirmDeletion,
  login,
  REVENUECAT_API,
  startDeletion,
  type TestEnv,
  useTestEnv,
} from './helpers';

const PROJECT = REVENUECAT_API.REVENUECAT_PROJECT_ID;
const KEY = REVENUECAT_API.REVENUECAT_SECRET_API_KEY;
const customerUrl = (id: string) => `https://api.revenuecat.com/v2/projects/${PROJECT}/customers/${id}`;
const deleteMe = (t: TestEnv, accessToken: string) =>
  t.app.inject({ method: 'DELETE', url: '/v1/me', headers: bearer(accessToken) });
const queued = (t: TestEnv) => t.db.select().from(revenuecatDeletions);
const NOTHING = { deleted: 0, notFound: 0, failed: 0 };

/** A second worker on the same database (another replica, or the service once configured). */
const worker = (t: TestEnv) =>
  new RevenueCatDeletions({
    db: t.db,
    now: t.clock.now,
    log: t.app.log,
    client: new RevenueCatCustomers({ secretKey: KEY, projectId: PROJECT }, t.revenuecat.fetch),
  });

describe('RevenueCat customer deletion', () => {
  const env = useTestEnv({ env: REVENUECAT_API });

  it('DELETE /v1/me deletes the RevenueCat customer through API v2 with the secret key', async () => {
    const t = env();
    expect(t.ctx.revenuecatDeletions.configured).toBe(true);
    const session = await login(t, 'payer@example.com');
    expect((await deleteMe(t, session.accessToken)).statusCode).toBe(204);
    await t.ctx.revenuecatDeletions.idle();
    expect(t.revenuecat.calls).toEqual([
      { method: 'DELETE', url: customerUrl(session.user.id), authorization: `Bearer ${KEY}` },
    ]);
    expect(await queued(t)).toEqual([]);
  });

  it('a deletion confirmed on the website deletes the customer too', async () => {
    const t = env();
    const session = await login(t, 'web@example.com');
    await startDeletion(t, 'web@example.com');
    const res = await confirmDeletion(t, 'web@example.com', t.mailer.lastDeletionCode('web@example.com'));
    expect(res.statusCode).toBe(204);
    await t.ctx.revenuecatDeletions.idle();
    expect(t.revenuecat.calls.map((c) => c.url)).toEqual([customerUrl(session.user.id)]);
    expect(await queued(t)).toEqual([]);
  });

  it('404 resource_missing (RevenueCat never saw the customer) completes the deletion', async () => {
    const t = env();
    const session = await login(t, 'never-paid@example.com');
    t.revenuecat.answers.push({
      status: 404,
      body: { object: 'error', type: 'resource_missing', message: 'Not found', retryable: false },
    });
    await deleteMe(t, session.accessToken);
    await t.ctx.revenuecatDeletions.idle();
    expect(t.revenuecat.calls).toHaveLength(1);
    expect(await queued(t)).toEqual([]);
  });

  it('a failed call keeps the account deleted and is retried with backoff', async () => {
    const t = env();
    const session = await login(t, 'retry@example.com');
    t.revenuecat.answers.push({ status: 503, body: { type: 'server_error', retryable: true } }, 'timeout');
    expect((await deleteMe(t, session.accessToken)).statusCode).toBe(204);
    await t.ctx.revenuecatDeletions.idle();
    expect(await t.db.select().from(users)).toHaveLength(0);
    let [row] = await queued(t);
    expect(row).toMatchObject({ appUserId: session.user.id, attempts: 1, lastError: 'http_503 server_error' });
    expect(row?.nextAttemptAt).toEqual(new Date(t.clock.now().getTime() + 60_000));

    // Not due yet: nothing is called.
    t.clock.advanceSeconds(59);
    expect(await t.ctx.revenuecatDeletions.processDue()).toEqual(NOTHING);
    expect(t.revenuecat.calls).toHaveLength(1);

    t.clock.advanceSeconds(1);
    expect(await t.ctx.revenuecatDeletions.processDue()).toEqual({ ...NOTHING, failed: 1 });
    [row] = await queued(t);
    expect(row).toMatchObject({ attempts: 2, lastError: 'timeout' });
    expect(row?.nextAttemptAt).toEqual(new Date(t.clock.now().getTime() + 300_000));

    t.clock.advanceSeconds(300);
    expect(await t.ctx.revenuecatDeletions.processDue()).toEqual({ ...NOTHING, deleted: 1 });
    expect(await queued(t)).toEqual([]);
    expect(t.revenuecat.calls).toHaveLength(3);
  });

  it('a network error is retried like any transient failure', async () => {
    const t = env();
    const session = await login(t, 'offline@example.com');
    t.revenuecat.answers.push('network');
    await deleteMe(t, session.accessToken);
    await t.ctx.revenuecatDeletions.idle();
    expect((await queued(t))[0]).toMatchObject({ attempts: 1, lastError: 'network' });
  });

  it('429 waits at least its Retry-After', async () => {
    const t = env();
    const session = await login(t, 'busy@example.com');
    t.revenuecat.answers.push({
      status: 429,
      headers: { 'retry-after': '900' },
      body: { type: 'rate_limit_error', retryable: true, backoff_ms: 900_000 },
    });
    await deleteMe(t, session.accessToken);
    await t.ctx.revenuecatDeletions.idle();
    const [row] = await queued(t);
    expect(row).toMatchObject({ lastError: 'http_429 rate_limit_error' });
    expect(row?.nextAttemptAt).toEqual(new Date(t.clock.now().getTime() + 900_000));
  });

  it('a wrong key, permission or project is retried and never taken as "already deleted"', async () => {
    const t = env();
    const session = await login(t, 'misconfigured@example.com');
    t.revenuecat.answers.push(
      { status: 401, body: { type: 'authentication_error' } },
      { status: 403, body: { type: 'authorization_error' } },
      // Even a 404 is not "customer gone" when RevenueCat says the key does not fit the project.
      { status: 404, body: { type: 'authorization_error' } },
      { status: 400, body: { type: 'parameter_error' } },
    );
    await deleteMe(t, session.accessToken);
    await t.ctx.revenuecatDeletions.idle();
    const errors = [(await queued(t))[0]?.lastError];
    for (let i = 0; i < 3; i++) {
      t.clock.advanceDays(1);
      expect(await t.ctx.revenuecatDeletions.processDue()).toEqual({ ...NOTHING, failed: 1 });
      errors.push((await queued(t))[0]?.lastError);
    }
    expect(errors).toEqual([
      'http_401 authentication_error',
      'http_403 authorization_error',
      'http_404 authorization_error',
      'http_400 parameter_error',
    ]);
    // Fixed (e.g. the owner sets the right key): the next pass completes it.
    t.clock.advanceDays(1);
    expect(await t.ctx.revenuecatDeletions.processDue()).toEqual({ ...NOTHING, deleted: 1 });
    expect(await queued(t)).toEqual([]);
  });

  it('backoff: 1 min, 5 min, 30 min, 2 h, then every 6 h', () => {
    expect([1, 2, 3, 4, 5, 6, 50].map(retryDelaySeconds)).toEqual([60, 300, 1800, 7200, 21600, 21600, 21600]);
  });

  it('two workers (two replicas) never call RevenueCat twice for one customer', async () => {
    const t = env();
    for (const email of ['a@example.com', 'b@example.com', 'c@example.com']) {
      const session = await login(t, email);
      t.revenuecat.answers.push({ status: 500 });
      await deleteMe(t, session.accessToken);
      await t.ctx.revenuecatDeletions.idle();
    }
    t.revenuecat.calls = [];
    t.clock.advanceDays(1);
    const [a, b] = await Promise.all([t.ctx.revenuecatDeletions.processDue(), worker(t).processDue()]);
    expect(a.deleted + b.deleted).toBe(3);
    expect(t.revenuecat.calls).toHaveLength(3);
    expect(new Set(t.revenuecat.calls.map((c) => c.url)).size).toBe(3);
    expect(await queued(t)).toEqual([]);
  });

  it('URL-encodes the app user id and the project id', async () => {
    const fake = new FakeRevenueCat();
    const client = new RevenueCatCustomers({ secretKey: KEY, projectId: 'proj 1' }, fake.fetch);
    expect(await client.deleteCustomer('a/b c?d')).toEqual({ ok: true, outcome: 'deleted' });
    expect(fake.calls[0]?.url).toBe('https://api.revenuecat.com/v2/projects/proj%201/customers/a%2Fb%20c%3Fd');
  });
});

describe('RevenueCat customer deletion without the API settings', () => {
  const env = useTestEnv();

  it('deletes the account, queues the RevenueCat deletion and calls nothing until configured', async () => {
    const t = env();
    expect(t.ctx.revenuecatDeletions.configured).toBe(false);
    const session = await login(t, 'later@example.com');
    expect((await deleteMe(t, session.accessToken)).statusCode).toBe(204);
    await t.ctx.revenuecatDeletions.idle();
    expect(t.revenuecat.calls).toEqual([]);
    expect(await queued(t)).toMatchObject([{ appUserId: session.user.id, attempts: 0 }]);
    t.clock.advanceDays(1);
    expect(await t.ctx.revenuecatDeletions.processDue()).toEqual(NOTHING);

    // Once the settings exist (after the owner sets them), the queued deletion goes through.
    expect(await worker(t).processDue()).toEqual({ ...NOTHING, deleted: 1 });
    expect(t.revenuecat.calls.map((c) => c.url)).toEqual([customerUrl(session.user.id)]);
    expect(await queued(t)).toEqual([]);
  });
});

describe('RevenueCat deletion logs', () => {
  const lines: string[] = [];
  const stream = { write: (line: string) => void lines.push(line) };
  const env = useTestEnv({ env: REVENUECAT_API, logger: { ...(loggerOptions('trace') as object), stream } });

  it('say what happened without ids, emails or the key', async () => {
    const t = env();
    const session = await login(t, 'logged@example.com');
    lines.length = 0;
    t.revenuecat.answers.push({ status: 403, body: { type: 'authorization_error', message: 'nope' } });
    await deleteMe(t, session.accessToken);
    await t.ctx.revenuecatDeletions.idle();
    t.clock.advanceDays(1);
    await t.ctx.revenuecatDeletions.processDue();

    const revenuecatLines = lines.filter((l) => l.includes('revenuecat'));
    expect(revenuecatLines).toHaveLength(2);
    const [failed, deleted] = revenuecatLines.map((l) => JSON.parse(l) as Record<string, unknown>);
    expect(failed).toMatchObject({
      level: 'error',
      msg: 'revenuecat customer deletion failed',
      failure: 'auth',
      status: 403,
      errorType: 'authorization_error',
      attempts: 1,
      retryInSeconds: 60,
    });
    expect(deleted).toMatchObject({ level: 'info', msg: 'revenuecat customer deleted', outcome: 'deleted', attempts: 2 });
    const output = revenuecatLines.join('\n');
    for (const value of [session.user.id, 'logged@example.com', KEY, PROJECT]) expect(output).not.toContain(value);
    expect(lines.join('\n')).not.toContain(KEY);
  });
});
