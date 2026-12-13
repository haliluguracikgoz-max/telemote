import { createHmac, randomBytes, randomUUID } from 'node:crypto';

import { Resend } from 'resend';

import type {
  Downloader,
  ForwardPayload,
  ResendApiError,
  ResendResult,
  SupportMailClient,
} from '../src/services/support-mail';

export interface FakeAttachment {
  id: string;
  filename: string | null;
  size: number;
  content_type: string;
  content_disposition: 'inline' | 'attachment' | null;
  content_id: string | null;
  content: Buffer;
}

const notFound: ResendApiError = { name: 'not_found', statusCode: 404, message: 'Email not found' };

const metadata = ({ content: _content, ...meta }: FakeAttachment) => meta;

/**
 * In-memory Resend for the support forwarder: received emails and their attachments, sends with
 * Resend's idempotency rules, and queued failures per call. Webhook signatures are checked by the
 * real SDK code, so tests sign requests independently (svixHeaders below).
 */
export class FakeResend implements SupportMailClient {
  /** GET /emails/receiving/{id} bodies (attachments are added from `attachmentsOf`). */
  readonly received = new Map<string, Record<string, unknown>>();
  readonly attachmentsOf = new Map<string, FakeAttachment[]>();
  /** Emails actually sent; an idempotent replay is not sent again. */
  readonly sent: { payload: ForwardPayload; idempotencyKey: string; id: string }[] = [];
  readonly calls = { get: 0, list: 0, send: 0, download: 0 };
  /** Results of the next calls: each queued entry fails one call. */
  readonly failures = {
    get: [] as ResendApiError[],
    list: [] as ResendApiError[],
    send: [] as ResendApiError[],
    download: [] as Error[],
  };
  readonly #keys = new Map<string, { body: string; id: string }>();

  readonly webhooks: SupportMailClient['webhooks'] = new Resend('test-key-never-used').webhooks;

  readonly emails: SupportMailClient['emails'] = {
    send: async (payload, options): Promise<ResendResult> => {
      this.calls.send += 1;
      const failure = this.failures.send.shift();
      if (failure) return { data: null, error: failure };
      const body = JSON.stringify(payload);
      const seen = this.#keys.get(options.idempotencyKey);
      if (seen) {
        if (seen.body === body) return { data: { id: seen.id }, error: null };
        return {
          data: null,
          error: { name: 'invalid_idempotent_request', statusCode: 409, message: 'different payload' },
        };
      }
      const id = randomUUID();
      this.#keys.set(options.idempotencyKey, { body, id });
      this.sent.push({ payload, idempotencyKey: options.idempotencyKey, id });
      return { data: { id }, error: null };
    },
    receiving: {
      get: async (id): Promise<ResendResult> => {
        this.calls.get += 1;
        const failure = this.failures.get.shift();
        if (failure) return { data: null, error: failure };
        const email = this.received.get(id);
        if (!email) return { data: null, error: notFound };
        const attachments = (this.attachmentsOf.get(id) ?? []).map(metadata);
        return { data: { object: 'email', ...email, attachments }, error: null };
      },
      attachments: {
        list: async ({ emailId, limit }): Promise<ResendResult> => {
          this.calls.list += 1;
          const failure = this.failures.list.shift();
          if (failure) return { data: null, error: failure };
          if (!this.received.has(emailId)) return { data: null, error: notFound };
          const all = this.attachmentsOf.get(emailId) ?? [];
          const data = all.slice(0, limit).map((a) => ({
            ...metadata(a),
            download_url: `https://files.example/${emailId}/${a.id}?signature=s3cr3t`,
            expires_at: '2026-12-13T11:00:00Z',
          }));
          return { data: { object: 'list', has_more: all.length > limit, data }, error: null };
        },
      },
    },
  };

  readonly download: Downloader = async (url, maxBytes) => {
    this.calls.download += 1;
    const failure = this.failures.download.shift();
    if (failure) throw failure;
    const match = /^https:\/\/files\.example\/([^/]+)\/([^/?]+)/.exec(url);
    const attachment = this.attachmentsOf.get(match?.[1] ?? '')?.find((a) => a.id === match?.[2]);
    if (!attachment) throw new Error('unknown download URL');
    return attachment.content.length > maxBytes ? null : attachment.content;
  };
}

/** A fresh signing secret per run (a literal one would trip secret scanners). */
export const newWebhookSecret = () => `whsec_${randomBytes(24).toString('base64')}`;

/**
 * Svix headers for `body`, computed here rather than with the SDK: HMAC-SHA256 keyed with the
 * base64 part of the secret, over `${id}.${timestamp}.${body}`, sent as `v1,<base64>`.
 */
export function svixHeaders(
  secret: string,
  body: string,
  opts: { id?: string; timestamp?: number } = {},
): Record<string, string> {
  const id = opts.id ?? `msg_${randomUUID().replaceAll('-', '')}`;
  const timestamp = String(opts.timestamp ?? Math.floor(Date.now() / 1000));
  const key = Buffer.from(secret.slice('whsec_'.length), 'base64');
  const signature = createHmac('sha256', key).update(`${id}.${timestamp}.${body}`).digest('base64');
  return { 'svix-id': id, 'svix-timestamp': timestamp, 'svix-signature': `v1,${signature}` };
}
