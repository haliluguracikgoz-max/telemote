import type { IncomingHttpHeaders } from 'node:http';

import { eq } from 'drizzle-orm';
import { Resend } from 'resend';
import { z } from 'zod';

import type { Clock } from '../context';
import type { Db } from '../db';
import { forwardedEmails } from '../db/schema';
import { includesSupportAddress } from '../email/addresses';
import {
  attachmentName,
  buildForwardContent,
  type ForwardAttachment,
  type ForwardContent,
  inlineContentId,
  loopReason,
  type LoopReason,
  MAX_FORWARD_ATTACHMENT_BYTES,
  MAX_FORWARD_ATTACHMENTS,
  ReceivedAttachmentSchema,
  type ReceivedEmail,
  ReceivedEmailSchema,
  type SkippedAttachment,
} from '../email/support-forward';
import { MINUTE_MS } from '../lib/time';

/**
 * Support mail (issue #18): Resend receives mail for our domain and posts `email.received` to
 * POST /v1/webhooks/resend; mail to support@, postmaster@ or abuse@ is forwarded to
 * SUPPORT_FORWARD_TO. The webhook carries metadata only and is never trusted: every email is
 * read from Resend by id. Exactly once: the `forwarded_emails` table plus a Resend idempotency
 * key per email. Logs carry Resend ids and outcomes only (docs/API.md).
 */

/** Error object of a Resend SDK call (`{ data, error }` results). */
export interface ResendApiError {
  name: string;
  message?: string;
  statusCode?: number | null;
}

export interface ResendResult {
  data: unknown;
  error: ResendApiError | null;
}

export interface ForwardPayload extends ForwardContent {
  from: string;
  to: string[];
}

interface RequestOptions {
  signal?: AbortSignal;
}

/** The part of the Resend SDK (resend 6.42) the forwarder uses; a fake in tests. */
export interface SupportMailClient {
  emails: {
    send(
      payload: ForwardPayload,
      options: RequestOptions & { idempotencyKey: string },
    ): Promise<ResendResult>;
    receiving: {
      get(id: string, options: { html_format: 'cid' }, requestOptions: RequestOptions): Promise<ResendResult>;
      attachments: {
        list(options: { emailId: string; limit: number }, requestOptions: RequestOptions): Promise<ResendResult>;
      };
    };
  };
  webhooks: {
    /** Svix signature over the raw body, 5-minute timestamp tolerance; returns the parsed JSON. */
    verify(options: {
      payload: string;
      headers: { id: string; timestamp: string; signature: string };
      webhookSecret: string;
    }): unknown;
  };
}

export function createSupportMailClient(apiKey: string): SupportMailClient {
  return new Resend(apiKey) as unknown as SupportMailClient;
}

/** Reads an attachment; null when it is larger than `maxBytes`. Errors never carry the URL. */
export type Downloader = (url: string, maxBytes: number) => Promise<Buffer | null>;

const API_TIMEOUT_MS = 15_000;
const SEND_TIMEOUT_MS = 60_000;
const DOWNLOAD_TIMEOUT_MS = 30_000;

/** Downloads from Resend's signed attachment URLs (valid for an hour). */
export const fetchDownloader: Downloader = async (url, maxBytes) => {
  if (!url.startsWith('https://')) throw new Error('attachment URL is not https');
  const response = await fetch(url, { signal: AbortSignal.timeout(DOWNLOAD_TIMEOUT_MS) });
  if (!response.ok || !response.body) {
    await response.body?.cancel();
    throw new Error(`attachment download answered ${response.status}`);
  }
  if (Number(response.headers.get('content-length') ?? 0) > maxBytes) {
    await response.body.cancel();
    return null;
  }
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    total += value.byteLength;
    if (total > maxBytes) {
      await reader.cancel();
      return null;
    }
    chunks.push(value);
  }
  return Buffer.concat(chunks);
};

/** Missing or wrong Svix signature (only checked when RESEND_WEBHOOK_SECRET is set). */
export class WebhookSignatureError extends Error {
  constructor(readonly reason: 'missing_headers' | 'invalid') {
    super(`resend webhook signature ${reason}`);
    this.name = 'WebhookSignatureError';
  }
}

/** The (authentic) body is not JSON. */
export class WebhookPayloadError extends Error {
  constructor() {
    super('resend webhook body is not JSON');
    this.name = 'WebhookPayloadError';
  }
}

/** `config`: the API key or the sender needs fixing; `permanent`: this email cannot be sent. */
export type ForwardFailure = 'transient' | 'config' | 'permanent';
export type ForwardStep = 'lookup_budget' | 'lookup' | 'attachments' | 'download' | 'send';

/** Forwarding failed; the webhook answers 503, so Resend retries (and lists it as failed). */
export class ForwardError extends Error {
  /** How often this step failed since the process started (set by SupportMail.handle). */
  count = 0;

  constructor(
    readonly emailId: string,
    readonly step: ForwardStep,
    readonly failure: ForwardFailure,
    /** Resend error name (never its message, which can quote addresses). */
    readonly resendError: string | null = null,
    readonly status: number | null = null,
  ) {
    super(`support forward failed at ${step} (${failure})`);
    this.name = 'ForwardError';
  }
}

const CONFIG_ERRORS: ReadonlySet<string> = new Set([
  'missing_api_key',
  'invalid_api_key',
  'restricted_api_key',
  'invalid_access',
  'invalid_from_address',
]);

function resendFailure(emailId: string, step: ForwardStep, error: ResendApiError): ForwardError {
  const status = typeof error.statusCode === 'number' ? error.statusCode : null;
  const name = typeof error.name === 'string' ? error.name.slice(0, 60) : 'unknown';
  let failure: ForwardFailure = 'permanent';
  if (
    name === 'concurrent_idempotent_requests' ||
    status === null ||
    status === 408 ||
    status === 429 ||
    status >= 500
  ) {
    failure = 'transient';
  } else if (CONFIG_ERRORS.has(name) || status === 401 || status === 403) {
    failure = 'config';
  }
  return new ForwardError(emailId, step, failure, name, status);
}

/** At most `limit` uses per minute (fixed window). */
class MinuteBudget {
  #windowStart = Number.NEGATIVE_INFINITY;
  #used = 0;

  constructor(
    private readonly limit: number,
    private readonly now: Clock,
  ) {}

  take(): boolean {
    const t = this.now().getTime();
    if (t - this.#windowStart >= MINUTE_MS) {
      this.#windowStart = t;
      this.#used = 0;
    }
    if (this.#used >= this.limit) return false;
    this.#used += 1;
    return true;
  }
}

/**
 * Without RESEND_WEBHOOK_SECRET anyone can post events, so the Resend lookups they cause are
 * capped (the API key's rate limit also serves the sign-in emails). Real support mail is far
 * below this; an event over the cap answers 503 and Resend retries it later.
 */
export const UNSIGNED_LOOKUPS_PER_MINUTE = 30;

/** Resend ids are UUIDs; anything with a dot or a slash could escape the API path. */
const RESEND_ID_RE = /^[A-Za-z0-9_-]{1,128}$/;
const values = z
  .array(z.unknown())
  .nullish()
  .transform((v) => v ?? []);
const EventTypeSchema = z.object({ type: z.string() });
const ReceivedEventSchema = z.object({
  data: z.object({
    email_id: z.string().regex(RESEND_ID_RE),
    to: values,
    cc: values,
    received_for: values,
  }),
});
const AttachmentListSchema = z.object({
  data: z.array(ReceivedAttachmentSchema),
  has_more: z.boolean().nullish(),
});
const SentSchema = z.object({ id: z.string().max(128) });

export type IgnoreReason =
  | 'invalid_payload'
  | 'event_type'
  | 'not_support_address'
  | 'not_found'
  | LoopReason;

export type SupportMailResult =
  | {
      outcome: 'forwarded';
      emailId: string;
      forwardId: string | null;
      attachments: number;
      skippedAttachments: number;
    }
  | { outcome: 'duplicate'; emailId: string }
  | { outcome: 'ignored'; reason: IgnoreReason; emailId: string | null };

export interface SupportMailOptions {
  client: SupportMailClient;
  db: Db;
  now: Clock;
  forwardTo: string;
  forwardFrom: string;
  webhookSecret: string | undefined;
  download?: Downloader;
}

const single = (value: string | string[] | undefined) =>
  typeof value === 'string' && value !== '' ? value : undefined;

const ignored = (reason: IgnoreReason, emailId: string | null = null): SupportMailResult => ({
  outcome: 'ignored',
  reason,
  emailId,
});

export class SupportMail {
  readonly #counts = new Map<string, number>();
  readonly #unsignedLookups: MinuteBudget;
  readonly #download: Downloader;

  constructor(private readonly opts: SupportMailOptions) {
    this.#unsignedLookups = new MinuteBudget(UNSIGNED_LOOKUPS_PER_MINUTE, opts.now);
    this.#download = opts.download ?? fetchDownloader;
  }

  /** False while RESEND_WEBHOOK_SECRET is not set. */
  get signaturesChecked(): boolean {
    return this.opts.webhookSecret !== undefined;
  }

  /**
   * Checks the Svix signature over the exact body (when a secret is configured) and returns the
   * parsed event. Throws WebhookSignatureError or WebhookPayloadError.
   */
  readWebhook(rawBody: string, headers: IncomingHttpHeaders): unknown {
    const secret = this.opts.webhookSecret;
    if (secret === undefined) {
      try {
        return JSON.parse(rawBody) as unknown;
      } catch {
        throw new WebhookPayloadError();
      }
    }
    const id = single(headers['svix-id']);
    const timestamp = single(headers['svix-timestamp']);
    const signature = single(headers['svix-signature']);
    if (!id || !timestamp || !signature) throw new WebhookSignatureError('missing_headers');
    try {
      return this.opts.client.webhooks.verify({
        payload: rawBody,
        headers: { id, timestamp, signature },
        webhookSecret: secret,
      });
    } catch (err) {
      // The signature matched but the body is not JSON.
      if (err instanceof SyntaxError) throw new WebhookPayloadError();
      throw new WebhookSignatureError('invalid');
    }
  }

  /**
   * Forwards the email of an `email.received` event, or tells why not. Throws ForwardError when
   * forwarding failed (the caller answers 503 so Resend retries). Every outcome is counted.
   */
  async handle(event: unknown): Promise<SupportMailResult & { count: number }> {
    try {
      const result = await this.#process(event);
      const key = result.outcome === 'ignored' ? `ignored:${result.reason}` : result.outcome;
      return { ...result, count: this.#bump(key) };
    } catch (err) {
      if (err instanceof ForwardError) err.count = this.#bump(`failed:${err.step}`);
      throw err;
    }
  }

  #bump(key: string): number {
    const next = (this.#counts.get(key) ?? 0) + 1;
    this.#counts.set(key, next);
    return next;
  }

  async #process(event: unknown): Promise<SupportMailResult> {
    const head = EventTypeSchema.safeParse(event);
    if (!head.success) return ignored('invalid_payload');
    if (head.data.type !== 'email.received') return ignored('event_type');
    const parsed = ReceivedEventSchema.safeParse(event);
    if (!parsed.success) return ignored('invalid_payload');
    const { email_id: emailId, to, cc, received_for: receivedFor } = parsed.data.data;

    // A cheap filter on the unverified payload; the decision below uses the email as Resend has it.
    if (!includesSupportAddress([...to, ...cc, ...receivedFor])) {
      return ignored('not_support_address', emailId);
    }
    if (await this.#alreadyForwarded(emailId)) return { outcome: 'duplicate', emailId };
    if (!this.signaturesChecked && !this.#unsignedLookups.take()) {
      throw new ForwardError(emailId, 'lookup_budget', 'transient');
    }

    const email = await this.#lookup(emailId);
    if (!email) return ignored('not_found', emailId);
    if (!includesSupportAddress([...email.to, ...email.cc, ...email.received_for])) {
      return ignored('not_support_address', emailId);
    }
    const loop = loopReason(email);
    if (loop) return ignored(loop, emailId);

    const { attachments, skipped, truncated } = await this.#attachments(emailId);
    const content = buildForwardContent(email, attachments, skipped, truncated);
    const forwardId = await this.#send(emailId, content);
    await this.opts.db
      .insert(forwardedEmails)
      .values({ emailId, forwardId, forwardedAt: this.opts.now() })
      .onConflictDoNothing();
    return {
      outcome: 'forwarded',
      emailId,
      forwardId,
      attachments: attachments.length,
      skippedAttachments: skipped.length,
    };
  }

  async #alreadyForwarded(emailId: string): Promise<boolean> {
    const rows = await this.opts.db
      .select({ emailId: forwardedEmails.emailId })
      .from(forwardedEmails)
      .where(eq(forwardedEmails.emailId, emailId))
      .limit(1);
    return rows.length > 0;
  }

  /** A Resend call with a timeout; a thrown error (timeout, abort) counts as transient. */
  async #call(
    emailId: string,
    step: ForwardStep,
    timeoutMs: number,
    run: (signal: AbortSignal) => Promise<ResendResult>,
  ): Promise<ResendResult> {
    try {
      return await run(AbortSignal.timeout(timeoutMs));
    } catch (err) {
      throw new ForwardError(emailId, step, 'transient', err instanceof Error ? err.name : 'error');
    }
  }

  async #lookup(emailId: string): Promise<ReceivedEmail | null> {
    const { data, error } = await this.#call(emailId, 'lookup', API_TIMEOUT_MS, (signal) =>
      this.opts.client.emails.receiving.get(emailId, { html_format: 'cid' }, { signal }),
    );
    if (error) {
      if (error.statusCode === 404 || error.name === 'not_found') return null;
      throw resendFailure(emailId, 'lookup', error);
    }
    const email = ReceivedEmailSchema.safeParse(data);
    if (!email.success || email.data.id !== emailId) {
      throw new ForwardError(emailId, 'lookup', 'permanent', 'unexpected_response');
    }
    return email.data;
  }

  async #attachments(emailId: string): Promise<{
    attachments: ForwardAttachment[];
    skipped: SkippedAttachment[];
    truncated: boolean;
  }> {
    const { data, error } = await this.#call(emailId, 'attachments', API_TIMEOUT_MS, (signal) =>
      this.opts.client.emails.receiving.attachments.list(
        { emailId, limit: MAX_FORWARD_ATTACHMENTS },
        { signal },
      ),
    );
    if (error) throw resendFailure(emailId, 'attachments', error);
    const list = AttachmentListSchema.safeParse(data);
    if (!list.success) throw new ForwardError(emailId, 'attachments', 'permanent', 'unexpected_response');

    const attachments: ForwardAttachment[] = [];
    const skipped: SkippedAttachment[] = [];
    let budget = MAX_FORWARD_ATTACHMENT_BYTES;
    for (const [index, item] of list.data.data.slice(0, MAX_FORWARD_ATTACHMENTS).entries()) {
      const filename = attachmentName(item, index);
      let content: Buffer | null = null;
      if (item.size <= budget) {
        try {
          content = await this.#download(item.download_url, budget);
        } catch (err) {
          throw new ForwardError(emailId, 'download', 'transient', err instanceof Error ? err.name : 'error');
        }
      }
      if (content === null) {
        skipped.push({ filename, size: item.size });
        continue;
      }
      budget -= content.length;
      const attachment: ForwardAttachment = { filename, content };
      if (item.content_type) attachment.contentType = item.content_type;
      const contentId = inlineContentId(item);
      if (contentId) attachment.contentId = contentId;
      attachments.push(attachment);
    }
    return { attachments, skipped, truncated: list.data.has_more === true };
  }

  async #send(emailId: string, content: ForwardContent): Promise<string | null> {
    const payload: ForwardPayload = { ...content, from: this.opts.forwardFrom, to: [this.opts.forwardTo] };
    const { data, error } = await this.#call(emailId, 'send', SEND_TIMEOUT_MS, (signal) =>
      this.opts.client.emails.send(payload, { idempotencyKey: `support-forward/${emailId}`, signal }),
    );
    if (error) throw resendFailure(emailId, 'send', error);
    const sent = SentSchema.safeParse(data);
    return sent.success ? sent.data.id : null;
  }
}
