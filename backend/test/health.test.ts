import { describe, expect, it } from 'vitest';

import { buildApp } from '../src/app';
import { testConfig, useTestEnv } from './helpers';

const config = testConfig();

describe('GET /health', () => {
  const env = useTestEnv();

  it('returns 200 { status: ok } when Postgres answers (real migrated database)', async () => {
    const res = await env().app.inject({ method: 'GET', url: '/health' });
    expect(res.statusCode).toBe(200);
    expect(res.json()).toEqual({ status: 'ok', version: 'dev' });
    expect(res.headers['cache-control']).toBe('no-store');
  });

  it('returns 503 when the database query fails', async () => {
    const app = await buildApp({
      config,
      pool: {
        query: async () => {
          throw new Error('connection refused');
        },
      },
    });
    const res = await app.inject({ method: 'GET', url: '/health' });
    expect(res.statusCode).toBe(503);
    expect(res.json()).toMatchObject({ status: 'unavailable' });
  });

  it('returns 503 when the database does not answer within 3 s', async () => {
    const app = await buildApp({ config, pool: { query: () => new Promise(() => {}) } });
    const res = await app.inject({ method: 'GET', url: '/health' });
    expect(res.statusCode).toBe(503);
  });

  it('without DATABASE_URL: /health is 503 and /v1 routes answer 503 service_unavailable', async () => {
    const app = await buildApp({ config, pool: null });
    expect((await app.inject({ method: 'GET', url: '/health' })).statusCode).toBe(503);
    const res = await app.inject({
      method: 'POST',
      url: '/v1/auth/email/start',
      payload: { email: 'a@example.com' },
    });
    expect(res.statusCode).toBe(503);
    expect(res.json()).toEqual({
      error: { code: 'service_unavailable', message: 'Database is not available' },
    });
  });

  it('reports the deploy version when Railway provides it', async () => {
    const app = await buildApp({
      config: testConfig({ RAILWAY_GIT_COMMIT_SHA: 'abcdef1234567890' }),
      pool: { query: async () => ({}) },
    });
    const res = await app.inject({ method: 'GET', url: '/health' });
    expect(res.json()).toEqual({ status: 'ok', version: 'abcdef1' });
  });
});

describe('error shape', () => {
  const env = useTestEnv();

  it('answers unknown routes with 404 not_found in the API error shape', async () => {
    const res = await env().app.inject({ method: 'GET', url: '/v1/nope' });
    expect(res.statusCode).toBe(404);
    expect(res.json()).toEqual({ error: { code: 'not_found', message: 'Route not found' } });
  });

  it('answers malformed JSON with 400 invalid_request', async () => {
    const res = await env().app.inject({
      method: 'POST',
      url: '/v1/auth/email/start',
      headers: { 'content-type': 'application/json' },
      payload: '{"email": ',
    });
    expect(res.statusCode).toBe(400);
    expect(res.json().error.code).toBe('invalid_request');
  });

  it('rejects prototype-poisoning JSON', async () => {
    const res = await env().app.inject({
      method: 'POST',
      url: '/v1/auth/email/start',
      headers: { 'content-type': 'application/json' },
      payload: '{"email":"a@example.com","__proto__":{"admin":true}}',
    });
    expect(res.statusCode).toBe(400);
    expect(res.json().error.code).toBe('invalid_request');
  });

  it('rejects bodies over 64 KiB', async () => {
    const res = await env().app.inject({
      method: 'POST',
      url: '/v1/auth/email/start',
      payload: { email: 'a@example.com', pad: 'x'.repeat(70_000) },
    });
    expect(res.statusCode).toBe(413);
    expect(res.json().error.code).toBe('invalid_request');
  });

  it('rejects a non-JSON body with 415 invalid_request', async () => {
    const res = await env().app.inject({
      method: 'POST',
      url: '/v1/auth/email/start',
      headers: { 'content-type': 'text/plain' },
      payload: 'email=a@example.com',
    });
    expect(res.statusCode).toBe(415);
    expect(res.json().error.code).toBe('invalid_request');
  });

  it('accepts an empty body with a JSON content type (treated as no body)', async () => {
    const res = await env().app.inject({
      method: 'POST',
      url: '/v1/auth/email/start',
      headers: { 'content-type': 'application/json' },
      payload: '',
    });
    expect(res.statusCode).toBe(400);
    expect(res.json().error.code).toBe('invalid_email');
  });
});
