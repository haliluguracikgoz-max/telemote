/**
 * Deletes the RevenueCat customer of a deleted account (app user id = our user id) through the
 * RevenueCat REST API v2: DELETE /v2/projects/{project_id}/customers/{customer_id}, which needs a
 * secret key with `customer_information:customers:read_write` (backend/README.md, RevenueCat).
 *
 * - The account-deletion transaction queues a row in `revenuecat_deletions`, so the account is
 *   gone whatever RevenueCat does. Right after the commit one call is made in the background.
 * - Failed calls are retried by the worker (server.ts, every minute) after 1 min, 5 min, 30 min,
 *   2 h, then every 6 h; a 429 waits at least its Retry-After. Without REVENUECAT_SECRET_API_KEY
 *   and REVENUECAT_PROJECT_ID nothing is called and rows wait until both are set.
 * - 2xx (RevenueCat queues the deletion) and 404 (no such customer) remove the row.
 * - Logs carry outcomes, HTTP statuses and RevenueCat error types only: never ids or emails.
 */
import { and, eq, inArray, lte, sql } from 'drizzle-orm';
import type { FastifyBaseLogger } from 'fastify';

import type { Clock } from '../context';
import type { Db, Executor } from '../db';
import { revenuecatDeletions } from '../db/schema';
import { addSeconds } from '../lib/time';

export const REVENUECAT_API_BASE = 'https://api.revenuecat.com/v2';
export const REVENUECAT_TIMEOUT_MS = 10_000;
/** A claimed row is not picked again for this long (covers a call in flight or a crash). */
export const REVENUECAT_CLAIM_SECONDS = 5 * 60;
/** Delay after the n-th failed call; the last value repeats. */
export const REVENUECAT_RETRY_SECONDS = [60, 5 * 60, 30 * 60, 2 * 3600, 6 * 3600] as const;
/** Rows per worker pass, called one after the other (far below RevenueCat's 480 per minute). */
export const REVENUECAT_BATCH = 25;
const MAX_ERROR_BODY = 64 * 1024;

export type FetchLike = (url: string, init: RequestInit) => Promise<Response>;

export type DeletionFailure = 'transient' | 'auth' | 'rejected';

export type CustomerDeletionResult =
  | { ok: true; outcome: 'deleted' | 'not_found' }
  | {
      ok: false;
      failure: DeletionFailure;
      /** `http_<status>`, `timeout` or `network`. */
      error: string;
      status: number | null;
      /** RevenueCat's error `type` (e.g. `authorization_error`), when the body names one. */
      errorType: string | null;
      retryAfterSeconds: number | null;
    };

function retryAfterSeconds(header: string | null, body: Record<string, unknown> | null): number | null {
  if (header) {
    const seconds = Number(header);
    if (Number.isFinite(seconds) && seconds >= 0) return Math.ceil(seconds);
    const date = Date.parse(header);
    if (Number.isFinite(date)) return Math.max(0, Math.ceil((date - Date.now()) / 1000));
  }
  const backoffMs = body?.backoff_ms;
  return typeof backoffMs === 'number' && Number.isFinite(backoffMs) && backoffMs >= 0
    ? Math.ceil(backoffMs / 1000)
    : null;
}

async function readErrorBody(res: Response): Promise<Record<string, unknown> | null> {
  try {
    const text = await res.text();
    if (text.length === 0 || text.length > MAX_ERROR_BODY) return null;
    const parsed: unknown = JSON.parse(text);
    return typeof parsed === 'object' && parsed !== null && !Array.isArray(parsed)
      ? (parsed as Record<string, unknown>)
      : null;
  } catch {
    return null;
  }
}

/** The RevenueCat REST API v2 call. Its errors and results never contain the key or the id. */
export class RevenueCatCustomers {
  readonly #secretKey: string;
  readonly #projectId: string;
  readonly #fetch: FetchLike;

  constructor(api: { secretKey: string; projectId: string }, fetchImpl: FetchLike = fetch) {
    this.#secretKey = api.secretKey;
    this.#projectId = api.projectId;
    this.#fetch = fetchImpl;
  }

  async deleteCustomer(appUserId: string): Promise<CustomerDeletionResult> {
    const url =
      `${REVENUECAT_API_BASE}/projects/${encodeURIComponent(this.#projectId)}` +
      `/customers/${encodeURIComponent(appUserId)}`;
    let res: Response;
    try {
      res = await this.#fetch(url, {
        method: 'DELETE',
        headers: { authorization: `Bearer ${this.#secretKey}`, accept: 'application/json' },
        redirect: 'error',
        signal: AbortSignal.timeout(REVENUECAT_TIMEOUT_MS),
      });
    } catch (err) {
      const timeout = err instanceof Error && (err.name === 'TimeoutError' || err.name === 'AbortError');
      return {
        ok: false,
        failure: 'transient',
        error: timeout ? 'timeout' : 'network',
        status: null,
        errorType: null,
        retryAfterSeconds: null,
      };
    }
    const body = res.ok ? null : await readErrorBody(res);
    if (res.ok) {
      await res.body?.cancel().catch(() => undefined);
      return { ok: true, outcome: 'deleted' };
    }
    const type = body?.type;
    const errorType = typeof type === 'string' && /^[a-z_]{1,64}$/.test(type) ? type : null;
    // 404 means the customer does not exist, unless the body names another problem (a key used
    // with the wrong project is an authorization_error: never mistake it for "already gone").
    if (res.status === 404 && (errorType === null || errorType === 'resource_missing')) {
      return { ok: true, outcome: 'not_found' };
    }
    const status = res.status;
    const failure: DeletionFailure =
      status === 401 || status === 403 || errorType === 'authentication_error' || errorType === 'authorization_error'
        ? 'auth'
        : status === 408 || status === 423 || status === 429 || status >= 500
          ? 'transient'
          : 'rejected';
    return {
      ok: false,
      failure,
      error: `http_${status}`,
      status,
      errorType,
      retryAfterSeconds: retryAfterSeconds(res.headers.get('retry-after'), body),
    };
  }
}

export function retryDelaySeconds(attempts: number): number {
  const index = Math.min(Math.max(attempts, 1), REVENUECAT_RETRY_SECONDS.length) - 1;
  return REVENUECAT_RETRY_SECONDS[index] ?? 6 * 3600;
}

/** Queues the RevenueCat deletion inside the account-deletion transaction. */
export async function queueRevenueCatDeletion(tx: Executor, appUserId: string, now: Date): Promise<void> {
  await tx
    .insert(revenuecatDeletions)
    .values({
      appUserId,
      createdAt: now,
      attempts: 0,
      // Held for the call made right after the commit; the worker takes over if that one fails.
      nextAttemptAt: addSeconds(now, REVENUECAT_CLAIM_SECONDS),
    })
    .onConflictDoNothing();
}

export interface DeletionPass {
  deleted: number;
  notFound: number;
  failed: number;
}

type Claimed = { appUserId: string; attempts: number };

export class RevenueCatDeletions {
  readonly #db: Db;
  readonly #now: Clock;
  readonly #log: FastifyBaseLogger;
  readonly #client: RevenueCatCustomers | null;
  readonly #inFlight = new Set<Promise<unknown>>();
  #pass: Promise<DeletionPass> | null = null;

  constructor(opts: { db: Db; now: Clock; log: FastifyBaseLogger; client: RevenueCatCustomers | null }) {
    this.#db = opts.db;
    this.#now = opts.now;
    this.#log = opts.log;
    this.#client = opts.client;
  }

  /** False until REVENUECAT_SECRET_API_KEY and REVENUECAT_PROJECT_ID are both set. */
  get configured(): boolean {
    return this.#client !== null;
  }

  /**
   * Starts the first call for a row just queued by an account deletion, without waiting for it
   * (the deletion answer must not depend on RevenueCat). Never throws.
   */
  attemptSoon(appUserId: string): void {
    if (!this.#client) return;
    this.#track(
      this.#attemptQueued(appUserId).catch((err: unknown) => {
        this.#log.error({ err }, 'revenuecat customer deletion failed unexpectedly');
      }),
    );
  }

  /**
   * Worker pass: claims due rows (safe on several replicas: FOR UPDATE SKIP LOCKED plus the claim
   * window) and calls RevenueCat for each. A pass that is still running is joined, not repeated.
   */
  processDue(limit = REVENUECAT_BATCH): Promise<DeletionPass> {
    if (!this.#client) return Promise.resolve({ deleted: 0, notFound: 0, failed: 0 });
    this.#pass ??= this.#track(this.#runPass(limit)).finally(() => {
      this.#pass = null;
    });
    return this.#pass;
  }

  /** Resolves when no call started by this process is running (shutdown, tests). */
  async idle(): Promise<void> {
    while (this.#inFlight.size > 0) await Promise.allSettled([...this.#inFlight]);
  }

  #track<T>(promise: Promise<T>): Promise<T> {
    this.#inFlight.add(promise);
    void promise.finally(() => this.#inFlight.delete(promise)).catch(() => undefined);
    return promise;
  }

  async #attemptQueued(appUserId: string): Promise<void> {
    const now = this.#now();
    const [row] = await this.#db
      .update(revenuecatDeletions)
      .set({
        attempts: sql`${revenuecatDeletions.attempts} + 1`,
        nextAttemptAt: addSeconds(now, REVENUECAT_CLAIM_SECONDS),
      })
      .where(and(eq(revenuecatDeletions.appUserId, appUserId), eq(revenuecatDeletions.attempts, 0)))
      .returning({ appUserId: revenuecatDeletions.appUserId, attempts: revenuecatDeletions.attempts });
    if (row) await this.#call(row);
  }

  async #runPass(limit: number): Promise<DeletionPass> {
    const result: DeletionPass = { deleted: 0, notFound: 0, failed: 0 };
    const now = this.#now();
    const due = this.#db
      .select({ appUserId: revenuecatDeletions.appUserId })
      .from(revenuecatDeletions)
      .where(lte(revenuecatDeletions.nextAttemptAt, now))
      .orderBy(revenuecatDeletions.nextAttemptAt)
      .limit(limit)
      .for('update', { skipLocked: true });
    const claimed = await this.#db
      .update(revenuecatDeletions)
      .set({
        attempts: sql`${revenuecatDeletions.attempts} + 1`,
        nextAttemptAt: addSeconds(now, REVENUECAT_CLAIM_SECONDS),
      })
      .where(and(inArray(revenuecatDeletions.appUserId, due), lte(revenuecatDeletions.nextAttemptAt, now)))
      .returning({ appUserId: revenuecatDeletions.appUserId, attempts: revenuecatDeletions.attempts });
    for (const row of claimed) {
      const outcome = await this.#call(row);
      if (outcome === 'deleted') result.deleted++;
      else if (outcome === 'not_found') result.notFound++;
      else result.failed++;
    }
    return result;
  }

  async #call(row: Claimed): Promise<'deleted' | 'not_found' | 'failed'> {
    const client = this.#client;
    if (!client) return 'failed';
    const result = await client.deleteCustomer(row.appUserId);
    if (result.ok) {
      await this.#db.delete(revenuecatDeletions).where(eq(revenuecatDeletions.appUserId, row.appUserId));
      this.#log.info({ outcome: result.outcome, attempts: row.attempts }, 'revenuecat customer deleted');
      return result.outcome;
    }
    const retryIn = Math.max(
      retryDelaySeconds(row.attempts),
      Math.min(result.retryAfterSeconds ?? 0, REVENUECAT_RETRY_SECONDS.at(-1) ?? 6 * 3600),
    );
    const lastError = result.errorType ? `${result.error} ${result.errorType}` : result.error;
    await this.#db
      .update(revenuecatDeletions)
      .set({ nextAttemptAt: addSeconds(this.#now(), retryIn), lastError })
      .where(eq(revenuecatDeletions.appUserId, row.appUserId));
    const record = {
      outcome: 'failed',
      failure: result.failure,
      error: result.error,
      status: result.status,
      errorType: result.errorType,
      attempts: row.attempts,
      retryInSeconds: retryIn,
    };
    // Transient failures heal themselves; auth and rejected calls need someone to look.
    if (result.failure === 'transient') this.#log.warn(record, 'revenuecat customer deletion failed');
    else this.#log.error(record, 'revenuecat customer deletion failed');
    return 'failed';
  }
}
