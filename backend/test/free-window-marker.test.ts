/**
 * The free window is once per email address (ADR 0003): deleting an account keeps a marker (a keyed
 * hash of the address and the trial end) for 12 months, and an account created again for the
 * address inherits the earlier end. The App Review demo account is exempt.
 */
import { describe, expect, it } from 'vitest';

import { deletedAccountMarkers } from '../src/db/schema';
import { loggerOptions } from '../src/lib/log';
import { runMaintenance } from '../src/services/maintenance';
import { DELETED_ACCOUNT_MARKER_MONTHS, monthsLater } from '../src/services/users';
import {
  bearer,
  confirmDeletion,
  getMe,
  login,
  refresh,
  REVIEW,
  startDeletion,
  type TestEnv,
  useTestEnv,
} from './helpers';

type Session = Awaited<ReturnType<typeof login>>;

const HOUR = 3_600_000;
const DAY = 24 * HOUR;
const ms = (iso: string) => new Date(iso).getTime();
const deleteMe = async (t: TestEnv, accessToken: string) => {
  const res = await t.app.inject({ method: 'DELETE', url: '/v1/me', headers: bearer(accessToken) });
  expect(res.statusCode).toBe(204);
};
/** DELETE /v1/me later on: access tokens last 15 minutes, so refresh first, as the app does. */
const deleteMeLater = async (t: TestEnv, session: Session) => {
  const res = await refresh(t, session.refreshToken);
  expect(res.statusCode).toBe(200);
  await deleteMe(t, res.json<Session>().accessToken);
};
const markers = (t: TestEnv) => t.db.select().from(deletedAccountMarkers);
async function deleteOnWeb(t: TestEnv, email: string, code?: string) {
  expect((await startDeletion(t, email)).statusCode).toBe(202);
  const res = await confirmDeletion(t, email, code ?? t.mailer.lastDeletionCode(email));
  expect(res.statusCode).toBe(204);
}
async function onlyMarker(t: TestEnv) {
  const rows = await markers(t);
  expect(rows).toHaveLength(1);
  const [row] = rows;
  if (!row) throw new Error('no marker');
  return row;
}

describe('free window once per email address (ADR 0003)', () => {
  const env = useTestEnv();

  it('DELETE /v1/me keeps a marker: a keyed hash and the trial end only, for 12 months', async () => {
    const t = env();
    const first = await login(t, 'marked@example.com');
    const deletedAt = t.clock.now();
    await deleteMe(t, first.accessToken);
    const row = await onlyMarker(t);
    expect(Object.keys(row).sort()).toEqual(['emailHash', 'expiresAt', 'trialEndsAt']);
    expect(row.emailHash).toBe(t.ctx.secrets.deletedAccountHash('marked@example.com'));
    // Its own purpose prefix: never the login-code hash of the same address.
    expect(row.emailHash).not.toBe(t.ctx.secrets.emailHash('marked@example.com'));
    expect(row.emailHash).toMatch(/^[0-9a-f]{64}$/);
    expect(row.trialEndsAt.getTime()).toBe(ms(first.user.trialEndsAt));
    expect(row.expiresAt).toEqual(monthsLater(deletedAt, DELETED_ACCOUNT_MARKER_MONTHS));
    expect(row.expiresAt.toISOString()).toBe('2027-12-13T10:01:01.000Z');
  });

  it('a deletion confirmed on the website keeps the same marker', async () => {
    const t = env();
    const first = await login(t, 'web@example.com');
    await deleteOnWeb(t, 'web@example.com');
    const row = await onlyMarker(t);
    expect(row.emailHash).toBe(t.ctx.secrets.deletedAccountHash('web@example.com'));
    expect(row.trialEndsAt.getTime()).toBe(ms(first.user.trialEndsAt));
  });

  it('deleted inside the first 24 h: the new account keeps only the remaining time', async () => {
    const t = env();
    const first = await login(t, 'early@example.com');
    t.clock.advanceSeconds(6 * 3600);
    await deleteMeLater(t, first);
    t.clock.advanceSeconds(3600);
    const second = await login(t, 'Early@Example.com');
    expect(second.isNewUser).toBe(true);
    expect(second.user.id).not.toBe(first.user.id);
    expect(second.user.trialEndsAt).toBe(first.user.trialEndsAt);
    // Signed up again 7 h (and the 61 s of the first sign-in) after the start: 17 h left, not 24.
    expect(ms(second.user.trialEndsAt) - ms(second.serverTime)).toBe(17 * HOUR - 61_000);
    // The marker is used up: the user row carries the date now.
    expect(await markers(t)).toEqual([]);
  });

  it('deleted after the free day: the new account starts with its window already over', async () => {
    const t = env();
    const first = await login(t, 'late@example.com');
    t.clock.advanceDays(3);
    await deleteMeLater(t, first);
    t.clock.advanceDays(1);
    const second = await login(t, 'late@example.com');
    expect(second.isNewUser).toBe(true);
    expect(second.user.trialEndsAt).toBe(first.user.trialEndsAt);
    expect(ms(second.user.trialEndsAt)).toBeLessThan(ms(second.user.firstLoginAt));
    expect(ms(second.user.trialEndsAt)).toBeLessThanOrEqual(ms(second.serverTime));
    const me = (await getMe(t, second.accessToken)).json();
    expect(me.user.trialEndsAt).toBe(first.user.trialEndsAt);
    expect(await markers(t)).toEqual([]);
  });

  it('min rule: a window from FREE_WINDOW_HOURS that ends earlier than the marker wins', async () => {
    const t = env();
    const first = await login(t, 'min@example.com');
    await deleteMe(t, first.accessToken);
    (t.ctx.config as { FREE_WINDOW_HOURS: number }).FREE_WINDOW_HOURS = 2;
    const second = await login(t, 'min@example.com');
    expect(ms(second.user.trialEndsAt)).toBe(ms(second.serverTime) + 2 * HOUR);
    expect(ms(second.user.trialEndsAt)).toBeLessThan(ms(first.user.trialEndsAt));
    expect(await markers(t)).toEqual([]);
  });

  it('min rule: a marker that ends later than a new window changes nothing', async () => {
    const t = env();
    const now = t.clock.now().getTime();
    await t.db.insert(deletedAccountMarkers).values({
      emailHash: t.ctx.secrets.deletedAccountHash('long@example.com'),
      trialEndsAt: new Date(now + 10 * DAY),
      expiresAt: new Date(now + 300 * DAY),
    });
    const session = await login(t, 'long@example.com');
    expect(ms(session.user.trialEndsAt)).toBe(now + DAY);
    expect(await markers(t)).toEqual([]);
  });

  it('a marker applies until 12 months after the deletion', async () => {
    const t = env();
    const first = await login(t, 'year@example.com');
    await deleteMe(t, first.accessToken);
    const row = await onlyMarker(t);
    t.clock.advanceSeconds((row.expiresAt.getTime() - t.clock.now().getTime()) / 1000 - 1);
    const second = await login(t, 'year@example.com');
    expect(second.user.trialEndsAt).toBe(first.user.trialEndsAt);
  });

  it('an expired marker is ignored at sign-up and removed', async () => {
    const t = env();
    const first = await login(t, 'expired@example.com');
    await deleteMe(t, first.accessToken);
    const row = await onlyMarker(t);
    t.clock.advanceSeconds((row.expiresAt.getTime() - t.clock.now().getTime()) / 1000);
    const second = await login(t, 'expired@example.com');
    expect(second.isNewUser).toBe(true);
    expect(ms(second.user.trialEndsAt)).toBe(ms(second.serverTime) + DAY);
    expect(await markers(t)).toEqual([]);
  });

  it('maintenance purges expired markers only', async () => {
    const t = env();
    const now = t.clock.now().getTime();
    await t.db.insert(deletedAccountMarkers).values(
      [now - 1000, now, now + 1000].map((expiresAt, i) => ({
        emailHash: String(i).repeat(64),
        trialEndsAt: new Date(now - DAY),
        expiresAt: new Date(expiresAt),
      })),
    );
    expect((await runMaintenance(t.ctx)).deletedAccountMarkers).toBe(2);
    expect((await markers(t)).map((m) => m.emailHash)).toEqual(['2'.repeat(64)]);
  });

  it('the App Review demo account never gets a marker, on either deletion path', async () => {
    const t = env();
    const first = await login(t, REVIEW.email);
    await deleteMe(t, first.accessToken);
    expect(await markers(t)).toEqual([]);
    t.clock.advanceDays(2);
    const second = await login(t, REVIEW.email);
    expect(second.isNewUser).toBe(true);
    expect(ms(second.user.trialEndsAt)).toBe(ms(second.serverTime) + DAY);
    await deleteOnWeb(t, REVIEW.email, REVIEW.code);
    expect(await markers(t)).toEqual([]);
  });

  it('a marker still in force keeps the earlier end; an expired one is replaced', async () => {
    const t = env();
    const now = t.clock.now().getTime();
    const hash = (email: string) => t.ctx.secrets.deletedAccountHash(email);
    const kept = await login(t, 'kept@example.com');
    const replaced = await login(t, 'replaced@example.com');
    await t.db.insert(deletedAccountMarkers).values([
      { emailHash: hash('kept@example.com'), trialEndsAt: new Date(now - 5 * DAY), expiresAt: new Date(now + DAY) },
      { emailHash: hash('replaced@example.com'), trialEndsAt: new Date(now - 5 * DAY), expiresAt: new Date(now - 1000) },
    ]);
    const deletedAt = t.clock.now();
    await deleteMe(t, kept.accessToken);
    await deleteMe(t, replaced.accessToken);
    const rows = new Map((await markers(t)).map((m) => [m.emailHash, m]));
    expect(rows.get(hash('kept@example.com'))?.trialEndsAt.getTime()).toBe(now - 5 * DAY);
    expect(rows.get(hash('replaced@example.com'))?.trialEndsAt.getTime()).toBe(ms(replaced.user.trialEndsAt));
    for (const row of rows.values()) expect(row.expiresAt).toEqual(monthsLater(deletedAt, 12));
  });

  it('the inherited end survives every further deletion', async () => {
    const t = env();
    const first = await login(t, 'chain@example.com');
    let session = first;
    for (let i = 0; i < 3; i++) {
      t.clock.advanceSeconds(3600);
      if (i % 2 === 0) await deleteMeLater(t, session);
      else await deleteOnWeb(t, 'chain@example.com');
      session = await login(t, 'chain@example.com');
      expect(session.isNewUser).toBe(true);
      expect(session.user.trialEndsAt).toBe(first.user.trialEndsAt);
    }
  });
});

describe('free window marker logs', () => {
  const lines: string[] = [];
  const stream = { write: (line: string) => void lines.push(line) };
  const env = useTestEnv({ logger: { ...(loggerOptions('trace') as object), stream } });

  it('say that a marker was kept and used, without the address or the hash', async () => {
    const t = env();
    const email = 'private.marker@example.com';
    const first = await login(t, email);
    lines.length = 0;
    await deleteMe(t, first.accessToken);
    await login(t, email);
    await runMaintenance(t.ctx);

    const output = lines.join('\n');
    expect(output).not.toContain(email);
    expect(output).not.toContain(t.ctx.secrets.deletedAccountHash(email));
    const records = lines.map((line) => JSON.parse(line) as Record<string, unknown>);
    expect(records.find((r) => r.msg === 'account deleted')).toMatchObject({ freeWindowMarker: true });
    expect(records.find((r) => r.msg === 'user created')).toMatchObject({ freeWindowMarker: true });
    expect(records.find((r) => r.msg === 'maintenance done')).toMatchObject({ deletedAccountMarkers: 0 });
  });
});
