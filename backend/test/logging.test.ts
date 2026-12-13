import { describe, expect, it } from 'vitest';

import { loggerOptions, redact, safeError } from '../src/lib/log';
import { bearer, login, postWebhook, rcWebhook, refresh, REVIEW, startLogin, useTestEnv, verifyLogin } from './helpers';

const lines: string[] = [];
const stream = { write: (line: string) => void lines.push(line) };

describe('logs never contain email addresses, codes or tokens', () => {
  const env = useTestEnv({
    logger: { ...(loggerOptions('trace') as object), stream },
  });

  it('a full flow (start, wrong code, verify, refresh, reuse, webhook, logout, delete)', async () => {
    const t = env();
    lines.length = 0;
    const email = 'secret.person@example.com';

    await startLogin(t, email);
    const code = t.mailer.lastCode(email);
    const wrong = code === '000000' ? '000001' : '000000';
    await verifyLogin(t, email, wrong);
    const session = (await verifyLogin(t, email, code)).json();
    t.clock.advanceSeconds(61);
    const next = (await refresh(t, session.refreshToken)).json();
    t.clock.advanceSeconds(61);
    await refresh(t, session.refreshToken); // reuse -> revoked
    const again = await login(t, email);
    await postWebhook(t, rcWebhook({ app_user_id: again.user.id }));
    await login(t, REVIEW.email);
    t.mailer.fail = true;
    await startLogin(t, email); // send failure is logged
    t.mailer.fail = false;
    await t.app.inject({
      method: 'POST',
      url: '/v1/auth/logout',
      headers: bearer(again.accessToken),
      payload: { refreshToken: again.refreshToken },
    });
    const fresh = await login(t, email);
    await t.app.inject({ method: 'DELETE', url: '/v1/me', headers: bearer(fresh.accessToken) });
    await t.app.inject({ method: 'GET', url: `/v1/nope?email=${encodeURIComponent(email)}` });

    const output = lines.join('\n');
    expect(lines.length).toBeGreaterThan(20);
    const secrets = [
      email,
      REVIEW.email,
      code,
      REVIEW.code,
      session.accessToken,
      session.refreshToken,
      next.refreshToken,
      again.accessToken,
      again.refreshToken,
      fresh.accessToken,
    ];
    for (const value of secrets) expect(output).not.toContain(value);
    expect(output).not.toMatch(/@example\.com/);
    expect(output).not.toMatch(/authorization/i);
    expect(output).not.toContain('203.0.113.10');
    // The useful facts are there.
    expect(output).toContain('login code issued');
    expect(output).toContain('refresh token reuse detected');
    expect(output).toContain('login code email failed');
    expect(output).toContain('account deleted');
    expect(output).toContain(fresh.user.id);
    // Railway reads string severities.
    const levels = new Set(lines.map((line) => (JSON.parse(line) as { level: unknown }).level));
    expect([...levels].every((l) => ['debug', 'info', 'warn', 'error'].includes(String(l)))).toBe(true);
    expect(levels.has('warn')).toBe(true);
    expect(levels.has('error')).toBe(true);
  });
});

describe('redaction helpers', () => {
  it('redact removes emails, JWTs, long tokens and 6-digit codes', () => {
    const text =
      'mail a.b+c@example.co.uk code 123456 jwt eyJhbGciOi.eyJzdWIiOiIx.c2lnbmF0dXJl token ' +
      'abcdefghijklmnopqrstuvwxyz0123456789ABCD keep 12345 and 1234567';
    const out = redact(text);
    expect(out).not.toContain('a.b+c@example.co.uk');
    expect(out).not.toContain('123456 ');
    expect(out).not.toContain('eyJhbGciOi');
    expect(out).not.toContain('abcdefghijklmnopqrstuvwxyz0123456789ABCD');
    expect(out).toContain('12345 ');
    expect(out).toContain('1234567');
  });

  it('safeError drops drizzle query parameters and pg details', () => {
    const cause = Object.assign(new Error('duplicate key value violates unique constraint "users_email_unique"'), {
      code: '23505',
      constraint: 'users_email_unique',
      detail: 'Key (email)=(leak@example.com) already exists.',
    });
    const queryError = Object.assign(
      new Error('Failed query: insert into "users" ("email") values ($1)\nparams: leak@example.com'),
      { name: 'DrizzleQueryError', query: 'insert into "users" ("email") values ($1)', params: ['leak@example.com'], cause },
    );
    const out = safeError(queryError);
    const serialized = JSON.stringify(out);
    expect(serialized).not.toContain('leak@example.com');
    expect(out).toMatchObject({ type: 'DrizzleQueryError', code: '23505', constraint: 'users_email_unique' });
    expect(out.message).toContain('users_email_unique');
  });

  it('safeError redacts plain error messages', () => {
    const out = safeError(new Error('could not email someone@example.com with 654321'));
    expect(JSON.stringify(out)).not.toContain('someone@example.com');
    expect(JSON.stringify(out)).not.toContain('654321');
  });
});
